package com.simpleeconomy.ui;

import com.simpleeconomy.core.Money;
import com.simpleeconomy.games.EndReason;
import com.simpleeconomy.games.PotSplit;
import com.simpleeconomy.games.RaceCourse;
import com.simpleeconomy.games.RaceTarget;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Consumer;

public final class RaceView implements MenuView {
    public enum Phase { IDLE, JOINING, CLOSING, LOCKING, RUNNING, SETTLING, DONE, HALTED }

    /** The pig is 1..4; the payout is 0 before DONE. */
    public record Backer(UUID id, String name, int pig, long stake, long payout) {
        public Backer {
            if (pig < 1 || pig > RaceCourse.PIGS) {
                throw new IllegalArgumentException("pig must be 1..4: " + pig);
            }
        }
    }

    /** Without a winner the race did not run or was not saved. */
    public record Finish(OptionalInt winner, EndReason reason) {
    }

    public record Model(Phase phase, RaceTarget target, int ticks, int of, List<Integer> positions,
                        List<Backer> backers, int feeBps, long minStake, long maxStake, boolean pending,
                        Optional<Finish> finish) {
        public Model {
            positions = List.copyOf(positions);
            backers = List.copyOf(backers);
            if (finish.isPresent() != (phase == Phase.DONE)) {
                throw new IllegalArgumentException("a finish belongs to DONE only");
            }
            boolean moved = phase == Phase.RUNNING || phase == Phase.SETTLING || phase == Phase.DONE;
            if (moved && positions.size() != RaceCourse.PIGS) {
                throw new IllegalArgumentException("a race needs four positions");
            }
            if (phase != Phase.DONE && positions.stream().anyMatch(position -> position >= RaceCourse.TRACK)) {
                throw new IllegalArgumentException("only DONE may show a pig at the finish");
            }
            if (phase != Phase.DONE && backers.stream().anyMatch(backer -> backer.payout() != 0)) {
                throw new IllegalArgumentException("only DONE may show a payout");
            }
        }
    }

    public interface Host {
        /** Gives the join screen of the next round when the finished race has the dismissed id. */
        Model race(Optional<UUID> dismissed);

        long tick();

        void enter(ServerPlayer player, RaceTarget target, int pig, long amount);

        void leave(ServerPlayer player, UUID round);

        void back(ServerPlayer player);
    }

    private static final int INFO = 36;
    private static final int YOU = 40;
    private static final int CLOCK = 44;
    private static final int BACK = 45;
    private static final int RULES = 46;
    private static final int PRESETS = 47;
    private static final int OTHER = 51;
    private static final int LEAVE = 52;
    private static final int ENTER = 53;
    private static final int LANE = 9;
    private static final int GUARD_TICKS = 10;
    private static final int SHOWN_BACKERS = 3;
    private static final int TICKS_PER_SECOND = 20;
    private static final int[] PRESET_COINS = {10, 50, 100, 250};
    private static final Comparator<Backer> LARGEST_FIRST = Comparator.comparingLong(Backer::stake).reversed();

    private final GameTags.Cache icons = new GameTags.Cache();
    private final UUID viewer;
    private final String viewerName;
    private final Host host;
    private final Money money;
    private int pick;
    private boolean wasIn;
    private long amount;
    private Optional<UUID> dismissed = Optional.empty();
    private Controls controls;
    private long guardedUntil = Long.MIN_VALUE;

    public RaceView(UUID viewer, String viewerName, Host host, Money money) {
        this.viewer = Objects.requireNonNull(viewer);
        this.viewerName = Objects.requireNonNull(viewerName);
        this.host = Objects.requireNonNull(host);
        this.money = Objects.requireNonNull(money);
    }

    @Override
    public Component title() {
        return Component.literal("Pig race");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    public void draw(MenuCanvas canvas) {
        Model race = host.race(dismissed);
        Optional<Backer> own = own(race);
        if (race.phase() == Phase.DONE || wasIn && own.isEmpty()) {
            pick = 0;
        }
        wasIn = own.isPresent();
        own.ifPresent(backer -> pick = backer.pig());
        Limits limits = limits(race, own);
        if (amount == 0) {
            amount = presets().stream().filter(limits::allow).findFirst().orElse(race.minStake());
        }
        guard(new Controls(race.target(), leaveUse(race, own), enterUse(race, own, limits)));

        canvas.set(INFO, info(race, own));
        canvas.set(BACK, GameTags.with(Icons.button(Items.ARROW, HubSupport.text("Back", ChatFormatting.YELLOW),
                List.of()), GameTags.act("back")), click -> {
            Feedback.click(click.player());
            host.back(click.player());
        });
        if (race.phase() != Phase.HALTED) {
            for (Pig pig : Pig.values()) {
                lane(canvas, race, own, pig);
            }
            canvas.set(YOU, you(race, own));
            canvas.set(CLOCK, clock(race));
            canvas.set(RULES, rules(race));
            if (joinable(race)) {
                amounts(canvas, race, limits);
                leave(canvas, race, own);
            }
            enter(canvas, race, own, limits);
        }
        canvas.fill(Icons.filler());
    }

    // --- choices

    private void guard(Controls next) {
        boolean firstPick = controls != null && controls.enter == Use.PICK_FIRST
                && next.equals(new Controls(controls.target, controls.leave, Use.PUT));
        if (controls != null && !controls.equals(next) && !firstPick) {
            guardedUntil = host.tick() + GUARD_TICKS;
        }
        controls = next;
    }

    private Consumer<MenuClick> guarded(Consumer<ServerPlayer> action) {
        return click -> {
            if (host.tick() >= guardedUntil) {
                act(action).accept(click);
            }
        };
    }

    private static Consumer<MenuClick> act(Consumer<ServerPlayer> action) {
        return click -> {
            Feedback.click(click.player());
            action.accept(click.player());
            ServerMenu.redraw(click.player());
        };
    }

    private static Use leaveUse(Model race, Optional<Backer> own) {
        if (!joinable(race)) {
            return Use.NONE;
        }
        return race.pending() ? Use.BUSY : own.isPresent() ? Use.LEAVE : Use.NONE;
    }

    private Use enterUse(Model race, Optional<Backer> own, Limits limits) {
        if (race.phase() == Phase.DONE) {
            return Use.NEW;
        }
        if (!joinable(race)) {
            return Use.NONE;
        }
        if (race.pending()) {
            return Use.BUSY;
        }
        if (pick == 0) {
            return Use.PICK_FIRST;
        }
        if (!limits.allow(amount)) {
            return Use.OUTSIDE;
        }
        return own.isPresent() ? Use.ADD : Use.PUT;
    }

    private static boolean joinable(Model race) {
        return race.phase() == Phase.IDLE || race.phase() == Phase.JOINING;
    }

    private Optional<Backer> own(Model race) {
        return race.backers().stream().filter(backer -> backer.id().equals(viewer)).findFirst();
    }

    private static Limits limits(Model race, Optional<Backer> own) {
        return own.map(backer -> new Limits(1, race.maxStake() - backer.stake()))
                .orElseGet(() -> new Limits(race.minStake(), race.maxStake()));
    }

    private List<Long> presets() {
        List<Long> presets = new ArrayList<>();
        for (int coins : PRESET_COINS) {
            presets.add(money.ofWhole(coins));
        }
        return presets;
    }

    private void askAmount(ServerPlayer player, RaceTarget asked, Limits limits) {
        AnvilInputMenu.open(player, Component.literal("Stake amount"), money.formatPlain(amount), text -> {
            OptionalLong typed = money.parse(text);
            if (typed.isEmpty()) {
                return Optional.of(Component.literal("Not a valid amount"));
            }
            return limits.allow(typed.getAsLong()) ? Optional.empty()
                    : Optional.of(Component.literal("Outside the allowed stake range"));
        }, text -> reopen(player, asked, money.parse(text).orElseThrow()), () -> reopen(player, asked, amount));
    }

    void reopen(ServerPlayer player, RaceTarget asked, long chosen) {
        amount = chosen;
        Model now = host.race(dismissed);
        if (now.phase() == Phase.HALTED) {
            Feedback.info(player, Component.literal("Pig race is closed until the next restart."));
        } else if (!now.target().equals(asked)) {
            Feedback.info(player, Component.literal("Another race has opened. Check it and press again."));
        } else if (!joinable(now)) {
            Feedback.info(player, Component.literal("The race has already started. No coins were taken."));
        }
        ServerMenu.open(player, this);
    }

    // --- lanes

    private void lane(MenuCanvas canvas, Model race, Optional<Backer> own, Pig pig) {
        int number = pig.number();
        List<Backer> backers = race.backers().stream().filter(backer -> backer.pig() == number).toList();
        boolean open = joinable(race) && !race.pending() && own.isEmpty();
        boolean mine = own.isPresent() && pick == number;
        OptionalLong would = mine && race.phase() != Phase.DONE ? would(race, own, number, 0)
                : joinable(race) && own.isEmpty() ? would(race, own, number, amount) : OptionalLong.empty();
        int rank = rank(race, number);
        boolean glint = race.phase() == Phase.DONE ? rank == 1 : mine || joinable(race) && pick == number;
        Lane lane = new Lane(pig, backers, open, mine, pick == number, would, rank, glint,
                race.finish().map(Finish::reason));

        List<Component> lore = laneLore(lane);
        int position = race.positions().isEmpty() ? 0 : race.positions().get(number - 1);
        int at = position * (LANE - 1) / RaceCourse.TRACK;
        boolean started = !race.positions().isEmpty();
        int first = (number - 1) * LANE;
        for (int column = 0; column < LANE; column++) {
            int part = column == at ? 0 : column == LANE - 1 ? 3 : started && column > at ? 2 : 1;
            ItemStack icon = icons.icon(first + part, lane, () -> laneIcon(lane, part, lore));
            if (open) {
                canvas.set(first + column, icon, act(player -> pick = number));
            } else {
                canvas.set(first + column, icon);
            }
        }
    }

    private ItemStack laneIcon(Lane lane, int part, List<Component> lore) {
        Component name = HubSupport.text(lane.pig.label, lane.pig.color);
        CompoundTag tag = lane.open ? GameTags.act("pick:" + lane.pig.number()) : new CompoundTag();
        if (part != 0) {
            Item item = part == 1 ? lane.pig.pane : part == 2 ? Items.DIRT_PATH
                    : lane.pig.number() % 2 == 1 ? Items.WHITE_CONCRETE : Items.BLACK_CONCRETE;
            ItemStack icon = Icons.button(item, name, lore);
            return lane.open ? GameTags.with(icon, tag) : icon;
        }
        tag.putInt("pig", lane.pig.number());
        tag.putLong("total", total(lane.backers));
        tag.putInt("count", lane.backers.size());
        ListTag top = new ListTag();
        lane.backers.stream().sorted(LARGEST_FIRST).limit(SHOWN_BACKERS).forEach(backer -> {
            CompoundTag entry = new CompoundTag();
            entry.putString("id", backer.id().toString());
            entry.putString("name", backer.name());
            entry.putLong("stake", backer.stake());
            if (lane.end.isPresent()) {
                entry.putLong("payout", paid(lane.end.get(), backer));
            }
            top.add(entry);
        });
        tag.put("top", top);
        lane.would.ifPresent(coins -> tag.putLong("would", coins));
        if (lane.rank > 0) {
            tag.putInt("rank", lane.rank);
        }
        ItemStack head = GameTags.with(GameTags.pigHead(name, lore), tag);
        return lane.glint ? GameTags.glint(head) : head;
    }

    private List<Component> laneLore(Lane lane) {
        List<Component> lore = new ArrayList<>();
        if (lane.rank > 0) {
            lore.add(HubSupport.text(place(lane.rank), lane.rank == 1 ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        }
        if (lane.mine) {
            lore.add(HubSupport.text("Your pig", ChatFormatting.AQUA));
        } else if (lane.open) {
            lore.add(lane.picked ? HubSupport.text("Your pick", ChatFormatting.AQUA)
                    : HubSupport.text("Click to pick", ChatFormatting.YELLOW));
        }
        lane.would.ifPresent(coins -> lore.add(
                HubSupport.text("You would get " + money.format(coins), ChatFormatting.GOLD)));
        lane.backers.stream().sorted(LARGEST_FIRST).limit(SHOWN_BACKERS)
                .forEach(backer -> lore.add(HubSupport.text(backerLine(lane, backer), ChatFormatting.GRAY)));
        if (lane.backers.size() > SHOWN_BACKERS) {
            lore.add(HubSupport.text("+" + (lane.backers.size() - SHOWN_BACKERS) + " more", ChatFormatting.GRAY));
        }
        lore.add(HubSupport.text(lane.backers.isEmpty() ? "Nobody backs this pig"
                : "Total: " + money.format(total(lane.backers)), ChatFormatting.GRAY));
        return lore;
    }

    private String backerLine(Lane lane, Backer backer) {
        if (lane.end.isEmpty() || lane.end.get() != EndReason.FINISHED) {
            return backer.name() + ": " + money.format(backer.stake());
        }
        return lane.rank == 1 ? backer.name() + " gets " + money.format(backer.payout())
                : backer.name() + " lost " + money.format(backer.stake());
    }

    private static int rank(Model race, int number) {
        if (race.finish().isEmpty() || race.finish().get().winner().isEmpty()) {
            return 0;
        }
        int own = race.positions().get(number - 1);
        return 1 + (int) race.positions().stream().filter(position -> position > own).count();
    }

    private static String place(int rank) {
        return switch (rank) {
            case 1 -> "1st place";
            case 2 -> "2nd place";
            case 3 -> "3rd place";
            default -> "4th place";
        };
    }

    // --- rows 5 and 6

    private ItemStack info(Model race, Optional<Backer> own) {
        CompoundTag tag = GameTags.info("race", money);
        tag.putString("phase", race.phase().name());
        if (race.target() instanceof RaceTarget.Expected expected) {
            tag.putString("round", expected.round().toString());
        }
        long pot = total(race.backers());
        tag.putLong("pot", pot);
        own.ifPresent(backer -> {
            tag.putInt("you", backer.pig());
            tag.putLong("stake", backer.stake());
            if (race.finish().isPresent()) {
                tag.putLong("won", paid(race.finish().get().reason(), backer));
                tag.putString("result", result(race.finish().get(), backer));
            } else {
                would(race, own, backer.pig(), 0).ifPresent(coins -> tag.putLong("would", coins));
            }
        });
        if (race.phase() == Phase.HALTED) {
            List<Component> lore = new ArrayList<>();
            lore.add(HubSupport.text("Closed until the next restart", ChatFormatting.GRAY));
            if (!race.backers().isEmpty()) {
                lore.add(HubSupport.text("Pending stakes are held for recovery", ChatFormatting.GRAY));
            }
            if (own.isPresent()) {
                lore.add(HubSupport.text("Your coins are safe.", ChatFormatting.GREEN));
                lore.add(HubSupport.text("You get them back when the server restarts.", ChatFormatting.GREEN));
            }
            return GameTags.with(Icons.button(Items.BARRIER,
                    HubSupport.text("Race unavailable", ChatFormatting.RED), lore), tag);
        }
        return GameTags.with(Icons.button(Items.GOLD_INGOT,
                HubSupport.text(money.format(pot) + " in the pot", ChatFormatting.GOLD),
                List.of(HubSupport.text("Backers of the winner share it.", ChatFormatting.GRAY))), tag);
    }

    private static String result(Finish finish, Backer own) {
        if (finish.reason() != EndReason.FINISHED) {
            return "back";
        }
        return finish.winner().getAsInt() == own.pig() ? "won" : "lost";
    }

    private static long paid(EndReason reason, Backer backer) {
        return reason == EndReason.FINISHED ? backer.payout() : backer.stake();
    }

    private ItemStack you(Model race, Optional<Backer> own) {
        String name;
        List<String> lore = new ArrayList<>();
        if (own.isPresent()) {
            Backer mine = own.get();
            String pig = Pig.of(mine.pig()).label;
            String stake = money.format(mine.stake());
            long side = race.backers().stream().filter(backer -> backer.pig() == mine.pig())
                    .mapToLong(Backer::stake).sum();
            String share = "You put in " + stake + " of the " + money.format(side) + " on " + pig + ".";
            OptionalLong would = would(race, own, mine.pig(), 0);
            if (race.finish().isPresent()) {
                name = switch (result(race.finish().get(), mine)) {
                    case "won" -> "You got " + money.format(mine.payout());
                    case "lost" -> "You lost " + stake;
                    default -> "You get your " + stake + " back";
                };
                lore.add(share);
            } else if (joinable(race)) {
                name = pig;
                lore.add("Your stake: " + stake);
                would.ifPresent(coins -> lore.add("You would get " + money.format(coins)));
            } else {
                name = would.isPresent() ? "If " + pig + " wins, you get " + money.format(would.getAsLong())
                        : "Your pig is " + pig;
                lore.add(share);
            }
        } else if (joinable(race)) {
            name = pick == 0 ? "Pick your pig" : Pig.of(pick).label;
            lore.add("Stake: " + money.format(amount));
            if (pick != 0) {
                would(race, own, pick, amount).ifPresent(coins -> lore.add("You would get " + money.format(coins)));
            }
        } else {
            name = race.phase() == Phase.DONE ? "You watched this race" : "You are watching";
        }
        return icons.icon(YOU, List.of(name, lore), () -> Icons.head(viewer, viewerName,
                HubSupport.text(name, ChatFormatting.GOLD), gray(lore)));
    }

    private ItemStack clock(Model race) {
        int seconds = seconds(race.ticks());
        boolean counting = race.phase() == Phase.JOINING || race.phase() == Phase.RUNNING;
        long players = race.backers().size();
        String joined = players == 1 ? "1 player is in" : players + " players are in";
        String name = switch (race.phase()) {
            case IDLE -> "Back a pig to start a race";
            case JOINING -> "Race starts in " + seconds + (seconds == 1 ? " second" : " seconds");
            case CLOSING, LOCKING -> "The race is starting...";
            case RUNNING -> seconds + (seconds == 1 ? " second to go" : " seconds to go");
            case SETTLING -> "Photo finish...";
            case DONE -> "The race is over";
            case HALTED -> throw new IllegalStateException("a halted race has no clock");
        };
        List<String> lore = switch (race.phase()) {
            case IDLE -> List.of("The first stake starts the clock.");
            case JOINING, CLOSING, LOCKING -> List.of(joined);
            case DONE -> ending(race.finish().orElseThrow());
            default -> List.of("You can close this.", "The result also comes in chat.");
        };
        ItemStack icon = Icons.button(Items.ORANGE_CONCRETE, HubSupport.text(name, ChatFormatting.YELLOW), gray(lore));
        icon.setCount(counting ? Math.clamp(seconds, 1, icon.getMaxStackSize()) : 1);
        CompoundTag tag = new CompoundTag();
        tag.putInt("ticks", race.ticks());
        tag.putInt("of", race.of());
        if (!race.positions().isEmpty()) {
            tag.putIntArray("pos", race.positions().stream().mapToInt(Integer::intValue).toArray());
        }
        return GameTags.with(icon, tag);
    }

    private static List<String> ending(Finish finish) {
        String back = "Everybody gets their coins back.";
        return switch (finish.reason()) {
            case FINISHED -> List.of(Pig.of(finish.winner().getAsInt()).label + " wins!");
            case NOBODY_BACKED_WINNER ->
                    List.of("Nobody backed " + Pig.of(finish.winner().getAsInt()).label + ".", back);
            case TOO_FEW_PIGS -> List.of("Only one pig was backed.", back);
            default -> List.of("The race could not be finished.", back);
        };
    }

    private ItemStack rules(Model race) {
        List<String> lore = new ArrayList<>(List.of("Every pig has the same chance.",
                "Backers of the winner share the pot by stake.",
                "Only one pig backed, or nobody backed the winner?", "Everybody gets their coins back."));
        if (race.feeBps() > 0) {
            lore.add("Fee: " + BigDecimal.valueOf(race.feeBps(), 2).stripTrailingZeros().toPlainString()
                    + "% of the pot, never more than the losing stakes.");
        }
        return Icons.button(Items.BOOK, HubSupport.text("Rules", ChatFormatting.AQUA), gray(lore));
    }

    private void amounts(MenuCanvas canvas, Model race, Limits limits) {
        List<Long> presets = presets();
        for (int index = 0; index < presets.size(); index++) {
            long preset = presets.get(index);
            if (limits.allow(preset)) {
                boolean chosen = preset == amount;
                button(canvas, PRESETS + index, Icons.button(chosen ? Items.GOLD_BLOCK : Items.GOLD_NUGGET,
                        HubSupport.text(money.format(preset), chosen ? ChatFormatting.GREEN : ChatFormatting.GOLD),
                        gray(chosen ? List.of("Your choice") : List.of("Click to choose"))),
                        "stake:" + preset, race.pending(), act(player -> amount = preset));
            }
        }
        boolean typed = !presets.contains(amount) || !limits.allow(amount);
        List<String> lore = new ArrayList<>();
        if (typed) {
            lore.add("Now: " + money.format(amount));
        }
        if (limits.high >= limits.low) {
            lore.add("Min: " + money.format(limits.low));
            lore.add("Max: " + money.format(limits.high));
        }
        ItemStack other = Icons.button(Items.NAME_TAG, HubSupport.text("Other amount", ChatFormatting.AQUA), gray(lore));
        button(canvas, OTHER, typed ? GameTags.glint(other) : other, "other",
                race.pending() || limits.high < limits.low, click -> {
                    Feedback.click(click.player());
                    askAmount(click.player(), race.target(), limits);
                });
    }

    private void leave(MenuCanvas canvas, Model race, Optional<Backer> own) {
        if (controls.leave == Use.BUSY) {
            canvas.set(LEAVE, busy());
        } else if (own.isPresent() && race.target() instanceof RaceTarget.Expected expected) {
            button(canvas, LEAVE, Icons.button(Items.RED_CONCRETE,
                            HubSupport.text("Take back your " + money.format(own.get().stake()), ChatFormatting.RED),
                            gray(List.of("You can do this until the race starts."))),
                    "leave", false, guarded(player -> host.leave(player, expected.round())));
        }
    }

    private void enter(MenuCanvas canvas, Model race, Optional<Backer> own, Limits limits) {
        switch (controls.enter) {
            case BUSY -> canvas.set(ENTER, busy());
            case PICK_FIRST -> canvas.set(ENTER, Icons.button(Items.GRAY_CONCRETE,
                    HubSupport.text("Pick a pig first", ChatFormatting.GRAY), List.of()));
            case OUTSIDE -> canvas.set(ENTER, Icons.button(Items.GRAY_CONCRETE, HubSupport.text(
                    limits.high < limits.low ? "You have the maximum stake" : "Choose another amount",
                    ChatFormatting.GRAY), List.of()));
            case PUT, ADD -> {
                RaceTarget target = race.target();
                int pig = pick;
                long coins = amount;
                String label = own.isPresent() ? "Add " + money.formatPlain(coins) + " to "
                        : "Put " + money.formatPlain(coins) + " on ";
                List<String> lore = new ArrayList<>();
                own.ifPresent(backer -> lore.add("Your total now: " + money.format(backer.stake())));
                lore.add("What you get can still change.");
                button(canvas, ENTER, Icons.button(Items.LIME_CONCRETE,
                                HubSupport.text(label + Pig.of(pig).label, ChatFormatting.GREEN), gray(lore)),
                        "enter", false, guarded(player -> host.enter(player, target, pig, coins)));
            }
            case NEW -> button(canvas, ENTER, Icons.button(Items.LIME_CONCRETE,
                            HubSupport.text("New race", ChatFormatting.GREEN),
                            gray(List.of("Go to the next race. This takes no coins."))),
                    "new", false, guarded(player -> {
                        if (race.target() instanceof RaceTarget.Expected expected) {
                            dismissed = Optional.of(expected.round());
                        }
                    }));
            default -> {
            }
        }
    }

    private static void button(MenuCanvas canvas, int slot, ItemStack icon, String act, boolean inert,
                               Consumer<MenuClick> onClick) {
        if (inert) {
            canvas.set(slot, icon);
        } else {
            canvas.set(slot, GameTags.with(icon, GameTags.act(act)), onClick);
        }
    }

    private static ItemStack busy() {
        return Icons.button(Items.GRAY_CONCRETE, HubSupport.text("One moment...", ChatFormatting.GRAY), List.of());
    }

    // --- numbers

    // Empty only when the pot would pass a long, which the service refuses as a stake.
    private OptionalLong would(Model race, Optional<Backer> own, int pig, long added) {
        List<Long> stakes = new ArrayList<>();
        int mine = -1;
        try {
            long losing = 0;
            for (Backer backer : race.backers()) {
                if (backer.pig() != pig) {
                    losing = Math.addExact(losing, backer.stake());
                } else if (own.isPresent() && backer.id().equals(viewer)) {
                    mine = stakes.size();
                    stakes.add(Math.addExact(backer.stake(), added));
                } else {
                    stakes.add(backer.stake());
                }
            }
            if (mine < 0) {
                mine = stakes.size();
                stakes.add(added);
            }
            return OptionalLong.of(PotSplit.of(stakes, losing, race.feeBps()).payouts().get(mine));
        } catch (ArithmeticException tooLarge) {
            return OptionalLong.empty();
        }
    }

    private static long total(List<Backer> backers) {
        return backers.stream().mapToLong(Backer::stake).sum();
    }

    private static int seconds(int ticks) {
        return Math.ceilDiv(ticks, TICKS_PER_SECOND);
    }

    private static List<Component> gray(List<String> lines) {
        return lines.stream().map(line -> HubSupport.text(line, ChatFormatting.GRAY)).toList();
    }

    private enum Use { NONE, BUSY, LEAVE, PICK_FIRST, OUTSIDE, PUT, ADD, NEW }

    private record Controls(RaceTarget target, Use leave, Use enter) {
    }

    private record Limits(long low, long high) {
        boolean allow(long coins) {
            return coins >= low && coins <= high;
        }
    }

    private record Lane(Pig pig, List<Backer> backers, boolean open, boolean mine, boolean picked, OptionalLong would,
                        int rank, boolean glint, Optional<EndReason> end) {
    }

    private enum Pig {
        TRUFFLE("Truffle", ChatFormatting.RED, Items.RED_STAINED_GLASS_PANE),
        BISCUIT("Biscuit", ChatFormatting.AQUA, Items.LIGHT_BLUE_STAINED_GLASS_PANE),
        HAMLET("Hamlet", ChatFormatting.GREEN, Items.LIME_STAINED_GLASS_PANE),
        TURBO("Turbo", ChatFormatting.YELLOW, Items.YELLOW_STAINED_GLASS_PANE);

        private final String label;
        private final ChatFormatting color;
        private final Item pane;

        Pig(String label, ChatFormatting color, Item pane) {
            this.label = label;
            this.color = color;
            this.pane = pane;
        }

        static Pig of(int number) {
            return values()[number - 1];
        }

        int number() {
            return ordinal() + 1;
        }
    }
}

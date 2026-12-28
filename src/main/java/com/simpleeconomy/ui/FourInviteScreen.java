package com.simpleeconomy.ui;

import com.simpleeconomy.core.Money;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Consumer;

/** Picks a player and a stake, then sends one chat request. */
public final class FourInviteScreen implements MenuView {
    static final int PAGE_SIZE = 27;

    private static final int INFO = 4;
    private static final int FIRST_HEAD = 9;
    private static final int NOBODY = 22;
    private static final int FREE = 36;
    private static final int FIRST_PRESET = 38;
    private static final int OTHER = 42;
    private static final int BACK = 45;
    private static final int PREVIOUS = 48;
    private static final int NEXT = 50;
    private static final int SEND = 53;

    private final GamesHost host;
    private List<GamesHost.Person> people;
    private int page;
    private GamesHost.Person picked;
    private long stake;
    private String refusal;

    FourInviteScreen(GamesHost host, ServerPlayer viewer) {
        this.host = host;
        people = host.others(viewer);
    }

    public static void open(ServerPlayer player) {
        HubSupport.runtime(player).ifPresent(runtime -> {
            GamesHost host = new LiveGamesHost(runtime);
            if (host.four().enabled()) {
                ServerMenu.open(player, new FourInviteScreen(host, player));
            } else {
                Feedback.error(player, Component.literal("Connect four is not available now"));
            }
        });
    }

    @Override
    public Component title() {
        return Component.literal("Play Connect four");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    public void draw(MenuCanvas canvas) {
        GamesHost.Four four = host.four();
        if (!four.paid()) {
            stake = 0;
        }
        if (picked != null && !available(picked.id())) {
            picked = null;
        }
        drawInfo(canvas, four);
        drawPeople(canvas);
        drawStakes(canvas, four);
        button(canvas, BACK, "back", Icons.button(Items.ARROW, HubSupport.text("Back", ChatFormatting.YELLOW),
                List.of()), player -> ServerMenu.open(player, new GamesLobbyScreen(host)));
        if (page > 0) {
            button(canvas, PREVIOUS, "prev", Icons.button(Items.SPECTRAL_ARROW,
                    HubSupport.text("Previous page", ChatFormatting.YELLOW), List.of()), player -> turn(player, -1));
        }
        if (page < pages() - 1) {
            button(canvas, NEXT, "next", Icons.button(Items.SPECTRAL_ARROW,
                    HubSupport.text("Next page", ChatFormatting.YELLOW), List.of()), player -> turn(player, 1));
        }
        drawSend(canvas);
        canvas.fill(Icons.filler());
    }

    private void drawInfo(MenuCanvas canvas, GamesHost.Four four) {
        List<Component> lore = new ArrayList<>();
        if (!four.paid()) {
            lore.add(HubSupport.text("Free games only", ChatFormatting.YELLOW));
        }
        if (refusal != null) {
            lore.add(HubSupport.text(refusal, ChatFormatting.RED));
        }
        String title = picked == null ? "Pick a player"
                : picked.name() + ", " + (stake == 0 ? "free game" : host.money().format(stake));
        CompoundTag info = GameTags.info("picker", host.money());
        if (picked != null) {
            info.put("target", tag(picked));
        }
        info.putLong("stake", stake);
        info.putInt("page", page);
        info.putInt("pages", pages());
        canvas.set(INFO, GameTags.with(
                Icons.button(Items.PAPER, HubSupport.text(title, ChatFormatting.YELLOW), lore), info));
    }

    private void drawPeople(MenuCanvas canvas) {
        if (people.isEmpty()) {
            canvas.set(NOBODY, Icons.button(Items.PAPER,
                    HubSupport.text("Nobody else is online", ChatFormatting.GRAY), List.of()));
            return;
        }
        int first = page * PAGE_SIZE;
        for (int i = first; i < Math.min(people.size(), first + PAGE_SIZE); i++) {
            drawPerson(canvas, FIRST_HEAD + i - first, people.get(i));
        }
    }

    private void drawPerson(MenuCanvas canvas, int slot, GamesHost.Person person) {
        boolean online = host.online(person.id());
        boolean busy = online && host.playing(person.id());
        boolean chosen = person.equals(picked);
        Component name = HubSupport.text(person.name(),
                chosen ? ChatFormatting.GREEN : online && !busy ? ChatFormatting.YELLOW : ChatFormatting.DARK_GRAY);
        Component line = !online ? HubSupport.text("No longer online", ChatFormatting.RED)
                : busy ? HubSupport.text("Already in a game", ChatFormatting.RED)
                : chosen ? HubSupport.text("Picked", ChatFormatting.GREEN)
                : HubSupport.text("Click to pick", ChatFormatting.GRAY);
        ItemStack icon = online ? Icons.head(person.id(), person.name(), name, List.of(line))
                : Icons.button(Items.GRAY_DYE, name, List.of(line));
        CompoundTag tag = tag(person);
        tag.putBoolean("picked", chosen);
        tag.putBoolean("busy", busy);
        if (!online || busy) {
            canvas.set(slot, GameTags.with(icon, tag));
            return;
        }
        tag.putString("act", "player:" + person.id());
        button(canvas, slot, tag, glint(icon, chosen), player -> {
            picked = person;
            changed(player);
        });
    }

    private void drawStakes(MenuCanvas canvas, GamesHost.Four four) {
        button(canvas, FREE, "free", glint(Icons.button(Items.PAPER,
                HubSupport.text("Free game", stake == 0 ? ChatFormatting.GREEN : ChatFormatting.YELLOW),
                List.of(HubSupport.text("No stake", ChatFormatting.GRAY))), stake == 0), player -> choose(player, 0));
        if (!four.paid()) {
            return;
        }
        Money money = host.money();
        List<Long> presets = CoinflipCreateScreen.presets(four.minStake(), four.maxStake());
        for (int i = 0; i < presets.size(); i++) {
            long preset = presets.get(i);
            boolean chosen = preset == stake;
            button(canvas, FIRST_PRESET + i, "stake:" + preset,
                    Icons.button(chosen ? Items.GOLD_BLOCK : Items.GOLD_NUGGET, HubSupport.text(money.format(preset),
                            chosen ? ChatFormatting.GREEN : ChatFormatting.GOLD), List.of()),
                    player -> choose(player, preset));
        }
        boolean custom = stake != 0 && !presets.contains(stake);
        List<Component> lore = new ArrayList<>();
        if (custom) {
            lore.add(HubSupport.text("Chosen: " + money.format(stake), ChatFormatting.GREEN));
        }
        lore.add(HubSupport.text("Min: " + money.format(four.minStake()), ChatFormatting.GRAY));
        lore.add(HubSupport.text("Max: " + money.format(four.maxStake()), ChatFormatting.GRAY));
        button(canvas, OTHER, "other", glint(Icons.button(Items.NAME_TAG,
                HubSupport.text("Other amount", ChatFormatting.AQUA), lore), custom), this::askAmount);
    }

    private void drawSend(MenuCanvas canvas) {
        if (picked == null) {
            canvas.set(SEND, Icons.button(Items.GRAY_CONCRETE,
                    HubSupport.text("Pick a player first", ChatFormatting.GRAY), List.of()));
            return;
        }
        GamesHost.Person target = picked;
        long offered = stake;
        String terms = offered == 0 ? "a free game" : host.money().format(offered);
        button(canvas, SEND, "send", Icons.button(Items.LIME_CONCRETE,
                HubSupport.text("Ask " + target.name() + " for " + terms, ChatFormatting.GREEN),
                refusal == null ? List.of() : List.of(HubSupport.text(refusal, ChatFormatting.RED))),
                player -> send(player, target.id(), offered));
    }

    private void send(ServerPlayer player, UUID target, long offered) {
        Optional<String> refused = host.ask(player, target, offered);
        if (!HubSupport.viewing(player, this)) {
            return;
        }
        if (refused.isEmpty()) {
            player.closeContainer();
            return;
        }
        refusal = refused.get();
        ServerMenu.redraw(player);
    }

    private void askAmount(ServerPlayer player) {
        Money money = host.money();
        AnvilInputMenu.open(player, Component.literal("Stake amount"),
                money.formatPlain(stake == 0 ? host.four().minStake() : stake), text -> {
                    OptionalLong amount = money.parse(text);
                    if (amount.isEmpty()) {
                        return Optional.of(Component.literal("Not a valid amount"));
                    }
                    GamesHost.Four four = host.four();
                    if (amount.getAsLong() < four.minStake() || amount.getAsLong() > four.maxStake()) {
                        return Optional.of(Component.literal("Outside the allowed stake range"));
                    }
                    return Optional.empty();
                }, text -> {
                    stake = money.parse(text).orElseThrow();
                    refusal = null;
                    ServerMenu.open(player, this);
                }, () -> ServerMenu.open(player, this));
    }

    private void choose(ServerPlayer player, long amount) {
        stake = amount;
        changed(player);
    }

    private void turn(ServerPlayer player, int delta) {
        people = host.others(player);
        page = Math.clamp(page + delta, 0, pages() - 1);
        changed(player);
    }

    private void changed(ServerPlayer player) {
        refusal = null;
        ServerMenu.redraw(player);
    }

    private int pages() {
        return Math.max(1, (people.size() + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    private boolean available(UUID player) {
        return host.online(player) && !host.playing(player);
    }

    private static ItemStack glint(ItemStack icon, boolean on) {
        return on ? GameTags.glint(icon) : icon;
    }

    private static CompoundTag tag(GamesHost.Person person) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", person.id().toString());
        tag.putString("name", person.name());
        return tag;
    }

    private static void button(MenuCanvas canvas, int slot, String act, ItemStack icon, Consumer<ServerPlayer> action) {
        button(canvas, slot, GameTags.act(act), icon, action);
    }

    private static void button(MenuCanvas canvas, int slot, CompoundTag tag, ItemStack icon,
                               Consumer<ServerPlayer> action) {
        canvas.set(slot, GameTags.with(icon, tag), click -> {
            Feedback.click(click.player());
            action.accept(click.player());
        });
    }
}

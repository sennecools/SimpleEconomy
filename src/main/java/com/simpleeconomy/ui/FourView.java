package com.simpleeconomy.ui;

import com.simpleeconomy.core.Money;
import com.simpleeconomy.games.EndReason;
import com.simpleeconomy.games.FourBoard;
import com.simpleeconomy.games.FourBoard.Cell;
import com.simpleeconomy.games.FourBoard.Piece;
import com.simpleeconomy.games.FourSession;
import com.simpleeconomy.games.FourSession.State;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public final class FourView implements MenuView {
    /** CLOSED: paid games are halted or switched off. */
    public enum Rematch { ASK, WAITING, CLOSED }

    public record Side(UUID id, String name, Piece piece, boolean connected, int grace) {
    }

    public record Model(State state, UUID round, Map<Cell, Piece> pieces, Optional<Cell> last, Set<Cell> winning,
                        Side you, Side other, Piece turn, int ticks, int of, int warn, long stake, long prize,
                        boolean giveUpArmed, Optional<FourSession.Outcome> outcome, OptionalLong received,
                        Rematch rematch) {
        public Model {
            pieces = Map.copyOf(pieces);
            winning = Set.copyOf(winning);
            if (state == State.DONE && outcome.isEmpty()) {
                throw new IllegalArgumentException("a finished game needs an outcome");
            }
            if (state != State.DONE && received.isPresent()) {
                throw new IllegalArgumentException("only DONE may show what was paid");
            }
        }

        public static Model of(FourSession session, UUID viewer, Function<UUID, String> names, Rematch rematch) {
            FourBoard board = session.board();
            Map<Cell, Piece> pieces = new HashMap<>();
            for (int column = 0; column < FourBoard.COLUMNS; column++) {
                for (int row = 0; row < FourBoard.ROWS; row++) {
                    Cell cell = new Cell(column, row);
                    board.at(column, row).ifPresent(piece -> pieces.put(cell, piece));
                }
            }
            Piece mine = session.pieceOf(viewer).orElseThrow();
            return new Model(session.state(), session.id(), pieces, board.last(), board.winningCells(),
                    side(session, mine, names), side(session, mine.other(), names), session.turn(),
                    session.ticksLeft(), session.rules().turnTicks(), session.rules().warnTicks(),
                    session.stake(), session.prize(), session.giveUpArmed(mine), session.outcome(),
                    session.received(mine), rematch);
        }

        private static Side side(FourSession session, Piece piece, Function<UUID, String> names) {
            UUID id = session.player(piece);
            return new Side(id, names.apply(id), piece, session.connected(piece), session.graceLeft(piece));
        }

        private boolean free() {
            return stake == 0;
        }

        private boolean yourTurn() {
            return state == State.PLAYING && turn == you.piece;
        }

        private OptionalInt landing(int column) {
            for (int row = FourBoard.ROWS - 1; row >= 0; row--) {
                if (!pieces.containsKey(new Cell(column, row))) {
                    return OptionalInt.of(row);
                }
            }
            return OptionalInt.empty();
        }
    }

    public interface Host {
        void drop(ServerPlayer player, UUID round, int column);

        void giveUp(ServerPlayer player, UUID round);

        void rematch(ServerPlayer player, UUID round);

        void back(ServerPlayer player);

        void closed(ServerPlayer player, UUID round);
    }

    private static final int ROW = 9;
    private static final int HEAD = 0;
    private static final int STATUS = 9;
    private static final int CLOCK = 18;
    private static final int STAKE = 36;
    private static final int YOUR_SIDE = 8;
    private static final int LEAVE = 45;
    private static final int RULES = 53;
    private static final int TICKS_PER_SECOND = 20;

    private final GameTags.Cache icons = new GameTags.Cache();
    private final Supplier<Model> model;
    private final Host host;
    private final Money money;

    public FourView(Supplier<Model> model, Host host, Money money) {
        this.model = Objects.requireNonNull(model);
        this.host = Objects.requireNonNull(host);
        this.money = Objects.requireNonNull(money);
    }

    @Override
    public Component title() {
        return Component.literal("Connect four");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    public void closed(ServerPlayer player) {
        host.closed(player, model.get().round());
    }

    @Override
    public void draw(MenuCanvas canvas) {
        Model game = model.get();
        for (int column = 0; column < FourBoard.COLUMNS; column++) {
            column(canvas, game, column);
        }
        canvas.set(HEAD, head(game, game.other(), new CompoundTag()));
        canvas.set(HEAD + YOUR_SIDE, head(game, game.you(), info(game)));
        canvas.set(STATUS, status(game, game.other()));
        canvas.set(STATUS + YOUR_SIDE, status(game, game.you()));
        if (game.state() == State.PLAYING) {
            canvas.set(CLOCK + (game.yourTurn() ? YOUR_SIDE : 0), clock(game));
        }
        if (!game.free()) {
            canvas.set(STAKE, stake(game, game.other().name() + "'s stake: "));
            canvas.set(STAKE + YOUR_SIDE, stake(game, "Your stake: "));
        }
        controls(canvas, game);
        canvas.fill(Icons.filler());
    }

    // --- board

    private void column(MenuCanvas canvas, Model game, int column) {
        OptionalInt landing = game.landing(column);
        boolean open = game.yourTurn() && landing.isPresent();
        for (int row = 0; row < FourBoard.ROWS; row++) {
            int slot = row * ROW + column + 1;
            ItemStack icon = cell(game, new Cell(column, row), open, open && landing.getAsInt() == row);
            if (open) {
                canvas.set(slot, icon, act(player -> host.drop(player, game.round(), column)));
            } else {
                canvas.set(slot, icon);
            }
        }
    }

    private ItemStack cell(Model game, Cell cell, boolean open, boolean landing) {
        Piece piece = game.pieces().get(cell);
        boolean last = game.last().equals(Optional.of(cell));
        boolean win = game.winning().contains(cell);
        CompoundTag tag = open ? GameTags.act("drop:" + cell.column()) : new CompoundTag();
        tag.putInt("col", cell.column());
        tag.putInt("row", cell.row());
        if (last) {
            tag.putBoolean("last", true);
        }
        if (win) {
            tag.putBoolean("win", true);
        }
        String columnName = "Column " + (cell.column() + 1);
        List<Component> lore = new ArrayList<>();
        if (piece == null) {
            if (open) {
                lore.add(gray("Click to drop your piece here"));
            }
            return GameTags.with(Icons.button(
                    landing ? Items.LIGHT_BLUE_STAINED_GLASS_PANE : Items.BLUE_STAINED_GLASS_PANE,
                    HubSupport.text(columnName, ChatFormatting.YELLOW), lore), tag);
        }
        tag.putString("piece", id(piece));
        boolean yours = piece == game.you().piece();
        if (last) {
            lore.add(HubSupport.text("Last move", ChatFormatting.YELLOW));
        }
        if (win) {
            lore.add(HubSupport.text("Winning line", ChatFormatting.GREEN));
        }
        lore.add(gray(columnName));
        ItemStack icon = GameTags.with(Icons.button(piece == Piece.RED ? Items.REDSTONE_BLOCK : Items.GOLD_BLOCK,
                HubSupport.text(yours ? "Your piece" : game.other().name() + "'s piece", color(piece)), lore), tag);
        return win || last && game.winning().isEmpty() ? GameTags.glint(icon) : icon;
    }

    // --- sides

    private ItemStack head(Model game, Side side, CompoundTag tag) {
        boolean yours = side == game.you();
        tag.putString("id", side.id().toString());
        tag.putString("name", side.name());
        tag.putString("piece", id(side.piece()));
        if (game.state() == State.PLAYING && game.turn() == side.piece()) {
            tag.putBoolean("turn", true);
        }
        String plays = (yours ? "You play " : "Plays ") + id(side.piece());
        return icons.icon(yours ? HEAD + YOUR_SIDE : HEAD, tag, () -> GameTags.with(Icons.head(side.id(), side.name(),
                HubSupport.text(side.name(), color(side.piece())), List.of(gray(plays))), tag));
    }

    private CompoundTag info(Model game) {
        CompoundTag tag = GameTags.info("connect4", money);
        tag.putString("phase", game.state().name());
        tag.putString("round", game.round().toString());
        tag.putString("you", id(game.you().piece()));
        if (!game.free()) {
            tag.putLong("pot", Math.multiplyExact(game.stake(), 2));
            tag.putLong("stake", game.stake());
            if (game.state() != State.DONE) {
                tag.putLong("would", game.prize());
            }
            game.received().ifPresent(coins -> tag.putLong("won", coins));
        }
        if (game.state() == State.DONE) {
            tag.putString("result", result(game));
        }
        return tag;
    }

    private static String result(Model game) {
        FourSession.Outcome outcome = game.outcome().orElseThrow();
        if (outcome.winner().isPresent()) {
            return outcome.winner().get() == game.you().piece() ? "won" : "lost";
        }
        return outcome.reason() == EndReason.DRAW ? "draw" : "back";
    }

    private ItemStack status(Model game, Side side) {
        boolean yours = side == game.you();
        String other = game.other().name();
        return switch (game.state()) {
            case PLAYING -> {
                boolean turn = game.turn() == side.piece();
                if (!side.connected()) {
                    String back = turn && side.grace() > 0
                            ? " " + seconds(side.grace()) + " s to come back." : "";
                    yield Icons.button(Items.ORANGE_DYE, HubSupport.text(
                            side.name() + " lost connection." + back, ChatFormatting.GOLD), List.of());
                }
                String name = turn ? yours ? "Your turn" : other + "'s turn"
                        : yours ? "Waiting for " + other : other + " is waiting for you";
                yield dye(turn, name, List.of());
            }
            case DONE -> ended(game, side, yours);
            case HALTED -> dye(false, "Closed until the next restart", game.free() || !yours ? List.of()
                    : List.of(gray("Your coins are safe."), gray("You get them back when the server restarts.")));
            default -> dye(false, "One moment...", List.of());
        };
    }

    private ItemStack ended(Model game, Side side, boolean yours) {
        FourSession.Outcome outcome = game.outcome().orElseThrow();
        List<Component> lore = new ArrayList<>();
        if (outcome.winner().isEmpty()) {
            if (yours && !game.free()) {
                lore.add(gray("You get your " + money.format(game.stake()) + " back."));
            }
            return dye(false, outcome.reason() == EndReason.DRAW ? "Draw" : "The game could not be finished", lore);
        }
        boolean won = outcome.winner().get() == side.piece();
        String who = yours ? "You" : side.name();
        String coins = !yours || game.free() ? ""
                : " " + money.format(won ? game.received().orElseThrow() : game.stake());
        if (!won) {
            switch (outcome.reason()) {
                case GAVE_UP -> lore.add(gray(who + " gave up."));
                case OUT_OF_TIME -> lore.add(gray(who + " ran out of time."));
                default -> {
                }
            }
        }
        return dye(won, who + (won ? " won" : " lost") + coins, lore);
    }

    private static ItemStack dye(boolean lit, String name, List<Component> lore) {
        return Icons.button(lit ? Items.LIME_DYE : Items.GRAY_DYE,
                HubSupport.text(name, lit ? ChatFormatting.GREEN : ChatFormatting.GRAY), lore);
    }

    private static ItemStack clock(Model game) {
        Side side = game.yourTurn() ? game.you() : game.other();
        int seconds = seconds(game.ticks());
        boolean warning = game.ticks() <= game.warn();
        List<Component> lore = new ArrayList<>();
        lore.add(gray(seconds(game.of()) + " seconds per turn."));
        lore.add(gray(game.yourTurn() ? "Too late? You lose." : "Too late? " + side.name() + " loses."));
        CompoundTag tag = new CompoundTag();
        tag.putInt("ticks", game.ticks());
        tag.putInt("of", game.of());
        if (!side.connected()) {
            tag.putInt("grace", side.grace());
            if (side.grace() > 0) {
                lore.add(gray("The clock is standing still."));
            }
        }
        Item item = warning ? Items.RED_CONCRETE : Items.ORANGE_CONCRETE;
        ItemStack icon = Icons.button(item, HubSupport.text(
                seconds + (seconds == 1 ? " second left" : " seconds left"),
                warning ? ChatFormatting.RED : ChatFormatting.YELLOW), lore);
        icon.setCount(Math.clamp(seconds, 1, icon.getMaxStackSize()));
        return GameTags.with(icon, tag);
    }

    private ItemStack stake(Model game, String label) {
        return Icons.button(Items.GOLD_INGOT,
                HubSupport.text(label + money.format(game.stake()), ChatFormatting.GOLD),
                List.of(gray("Winner gets " + money.format(game.prize()))));
    }

    // --- controls

    private void controls(MenuCanvas canvas, Model game) {
        switch (game.state()) {
            case PLAYING -> {
                String wins = game.other().name() + " wins" + (game.free() ? "." : " " + money.format(game.prize()) + ".");
                canvas.set(LEAVE, GameTags.with(Icons.button(Items.BARRIER, HubSupport.text(
                                game.giveUpArmed() ? "Click again to give up" : "Give up", ChatFormatting.RED),
                        List.of(gray(wins), gray("Click twice to give up."))), GameTags.act("giveup")),
                        act(player -> host.giveUp(player, game.round())));
            }
            case DONE, HALTED -> canvas.set(LEAVE, GameTags.with(Icons.button(Items.ARROW,
                    HubSupport.text("Back to lobby", ChatFormatting.YELLOW), List.of()), GameTags.act("back")), click -> {
                Feedback.click(click.player());
                host.back(click.player());
            });
            default -> {
            }
        }
        if (game.state() == State.DONE) {
            rematch(canvas, game);
        } else {
            canvas.set(RULES, rules(game));
        }
    }

    private void rematch(MenuCanvas canvas, Model game) {
        String other = game.other().name();
        switch (game.rematch()) {
            case ASK -> {
                List<Component> lore = new ArrayList<>();
                lore.add(gray(game.free() ? "Free game" : "Same stake: " + money.format(game.stake())));
                lore.add(gray(other + " must accept in chat"));
                canvas.set(RULES, GameTags.with(Icons.button(Items.LIME_CONCRETE,
                                HubSupport.text("Ask for a rematch", ChatFormatting.GREEN), lore), GameTags.act("rematch")),
                        act(player -> host.rematch(player, game.round())));
            }
            case WAITING -> canvas.set(RULES, Icons.button(Items.GRAY_CONCRETE,
                    HubSupport.text("Waiting for " + other, ChatFormatting.GRAY), List.of()));
            case CLOSED -> canvas.set(RULES, Icons.button(Items.GRAY_CONCRETE,
                    HubSupport.text("No rematch right now", ChatFormatting.GRAY), List.of()));
        }
    }

    private static ItemStack rules(Model game) {
        List<Component> lore = new ArrayList<>(List.of(gray("Get four in a row: across, up or diagonal."),
                gray("Click a column to drop a piece."), gray(seconds(game.of()) + " seconds per turn."),
                gray("Closing this screen leaves the clock running.")));
        if (!game.free()) {
            lore.add(gray("On a draw both stakes go back."));
        }
        return Icons.button(Items.BOOK, HubSupport.text("Rules", ChatFormatting.AQUA), lore);
    }

    private static Consumer<MenuClick> act(Consumer<ServerPlayer> action) {
        return click -> {
            Feedback.click(click.player());
            action.accept(click.player());
            ServerMenu.redraw(click.player());
        };
    }

    private static String id(Piece piece) {
        return piece == Piece.RED ? "red" : "gold";
    }

    private static ChatFormatting color(Piece piece) {
        return piece == Piece.RED ? ChatFormatting.RED : ChatFormatting.GOLD;
    }

    private static int seconds(int ticks) {
        return Math.ceilDiv(ticks, TICKS_PER_SECOND);
    }

    private static Component gray(String text) {
        return HubSupport.text(text, ChatFormatting.GRAY);
    }
}

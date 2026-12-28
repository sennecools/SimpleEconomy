package com.simpleeconomy.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.function.Consumer;

public final class GamesLobbyScreen implements MenuView {
    private static final int INFO = 4;
    private static final int COINFLIP = 20;
    private static final int RACE = 22;
    private static final int FOUR = 24;
    private static final int BACK = 45;
    private static final int INVITES = 53;

    private final GamesHost host;

    GamesLobbyScreen(GamesHost host) {
        this.host = host;
    }

    public static void open(ServerPlayer player) {
        HubSupport.runtime(player).ifPresent(runtime ->
                ServerMenu.open(player, new GamesLobbyScreen(new LiveGamesHost(runtime))));
    }

    @Override
    public Component title() {
        return Component.literal("Games");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    public void draw(MenuCanvas canvas) {
        ServerPlayer viewer = canvas.viewer();
        GamesHost.Race race = host.race();
        boolean playing = host.playing(viewer.getUUID());
        boolean invites = host.invites(viewer);

        CompoundTag info = GameTags.info("lobby", host.money());
        info.putBoolean("invites", invites);
        info.putString("racePhase", race.phase().name());
        info.putInt("raceTicks", race.ticksLeft());
        info.putBoolean("playing", playing);
        canvas.set(INFO, GameTags.with(Icons.button(Items.NETHER_STAR, HubSupport.text("Games", ChatFormatting.YELLOW),
                List.of(HubSupport.text("Play against other players", ChatFormatting.GRAY))), info));
        drawCoinflip(canvas);
        drawRace(canvas, race);
        drawFour(canvas, playing);
        button(canvas, BACK, "back", Icons.button(Items.ARROW, HubSupport.text("Back", ChatFormatting.YELLOW),
                List.of()), HubScreen::open);
        button(canvas, INVITES, "invites", Icons.button(invites ? Items.LIME_DYE : Items.GRAY_DYE,
                HubSupport.text("Chat invites: " + (invites ? "On" : "Off"),
                        invites ? ChatFormatting.GREEN : ChatFormatting.GRAY),
                List.of(HubSupport.text("For all games", ChatFormatting.GRAY),
                        HubSupport.text("Click to turn " + (invites ? "off" : "on"), ChatFormatting.DARK_GRAY))),
                player -> {
                    host.setInvites(player, !invites);
                    ServerMenu.redraw(player);
                });
        canvas.fill(Icons.filler());
    }

    private void drawCoinflip(MenuCanvas canvas) {
        if (!host.coinflip(canvas.viewer())) {
            canvas.set(COINFLIP, unavailable("Coinflip"));
            return;
        }
        button(canvas, COINFLIP, "coinflip", Icons.button(Items.SUNFLOWER,
                HubSupport.text("Coinflip", ChatFormatting.GREEN),
                List.of(HubSupport.text("Open challenges", ChatFormatting.GRAY))), CoinflipLobbyScreen::open);
    }

    private void drawRace(MenuCanvas canvas, GamesHost.Race race) {
        if (race.closed()) {
            canvas.set(RACE, Icons.button(Items.BARRIER, HubSupport.text("Race unavailable", ChatFormatting.RED),
                    race.held() ? List.of(HubSupport.text("Pending stakes are held for recovery", ChatFormatting.GRAY))
                            : List.of()));
            return;
        }
        if (!race.enabled()) {
            canvas.set(RACE, unavailable("Pig race"));
            return;
        }
        button(canvas, RACE, "race", GameTags.pigHead(HubSupport.text("Pig race", ChatFormatting.GREEN),
                List.of(HubSupport.text(state(race), ChatFormatting.GRAY))), host::openRace);
    }

    private void drawFour(MenuCanvas canvas, boolean playing) {
        GamesHost.Four four = host.four();
        if (!playing && !four.enabled()) {
            canvas.set(FOUR, unavailable("Connect four"));
            return;
        }
        String line = playing ? "Back to your game" : four.paid() ? "Paid or free" : "Free games only";
        button(canvas, FOUR, "connect4", Icons.button(Items.GOLD_BLOCK,
                HubSupport.text("Connect four", ChatFormatting.GREEN),
                List.of(HubSupport.text(line, ChatFormatting.GRAY))), player -> {
            if (!host.openFour(player)) {
                ServerMenu.open(player, new FourInviteScreen(host, player));
            }
        });
    }

    private static String state(GamesHost.Race race) {
        int seconds = (race.ticksLeft() + 19) / 20;
        String left = seconds == 1 ? "1 second" : seconds + " seconds";
        return switch (race.phase()) {
            case IDLE -> "Back a pig to start a race";
            case JOINING -> "Race starts in " + left;
            case CLOSING, LOCKING -> "The race is starting...";
            case RUNNING -> "Racing now, " + left + " to go";
            case SETTLING -> "Photo finish...";
            case DONE -> "The race is over";
            case HALTED -> "Closed until the next restart";
        };
    }

    private static ItemStack unavailable(String game) {
        return Icons.button(Items.GRAY_DYE, HubSupport.text(game, ChatFormatting.DARK_GRAY),
                List.of(HubSupport.text("Not available now", ChatFormatting.RED)));
    }

    private static void button(MenuCanvas canvas, int slot, String act, ItemStack icon, Consumer<ServerPlayer> action) {
        canvas.set(slot, GameTags.with(icon, GameTags.act(act)), click -> {
            Feedback.click(click.player());
            action.accept(click.player());
        });
    }
}

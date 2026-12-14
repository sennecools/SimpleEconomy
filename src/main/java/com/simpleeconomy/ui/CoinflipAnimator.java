package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.rewards.CoinSide;
import com.simpleeconomy.rewards.CoinflipChallenge;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class CoinflipAnimator {
    private static final List<Flip> RUNNING = new ArrayList<>();

    private CoinflipAnimator() {
    }

    public static void play(MinecraftServer server, CoinflipChallenge challenge) {
        EconomyRuntime.current().ifPresent(runtime -> {
            Flip flip = new Flip(server, runtime, challenge);
            RUNNING.add(flip);
            flip.open(flip.acceptor, true);
            flip.open(challenge.creator(), false);
        });
    }

    public static void tick(MinecraftServer server) {
        Iterator<Flip> flips = RUNNING.iterator();
        while (flips.hasNext()) {
            Flip flip = flips.next();
            if (flip.server != server || flip.advance()) {
                flips.remove();
            }
        }
    }

    private static final class Flip implements MenuView {
        private final MinecraftServer server;
        private final EconomyRuntime runtime;
        private final CoinflipChallenge challenge;
        private final UUID acceptor;
        private final UUID winner;
        private final CoinSide outcome;
        private final String creatorName;
        private final String acceptorName;
        private final int duration;
        private final List<Integer> turns = new ArrayList<>();
        private CoinSide face;
        private int turn;
        private int age;
        private boolean revealed;

        private Flip(MinecraftServer server, EconomyRuntime runtime, CoinflipChallenge challenge) {
            this.server = server;
            this.runtime = runtime;
            this.challenge = challenge;
            this.acceptor = challenge.acceptor().orElseThrow();
            this.winner = challenge.winner().orElseThrow();
            this.outcome = challenge.outcome().orElseThrow();
            this.creatorName = HubSupport.name(runtime, challenge.creator());
            this.acceptorName = HubSupport.name(runtime, acceptor);
            this.duration = Math.max(0, runtime.config().current().coinflip().animationTicks());
            // Flips slow down from every 2 ticks to every 8.
            for (int at = 0; at < duration; at += (int) (2 + 6L * at / duration)) {
                turns.add(at);
            }
            this.face = faceAt(0);
        }

        // Alternates so that the reveal is always one more flip onto the settled outcome.
        private CoinSide faceAt(int index) {
            return (turns.size() - index) % 2 == 0 ? outcome : CoinflipText.opposite(outcome);
        }

        private boolean advance() {
            age++;
            if (age >= duration) {
                revealed = true;
                face = outcome;
                redraw(challenge.creator());
                redraw(acceptor);
                report(challenge.creator(), challenge.creatorSide(), acceptorName);
                report(acceptor, CoinflipText.opposite(challenge.creatorSide()), creatorName);
                return true;
            }
            if (turn + 1 < turns.size() && turns.get(turn + 1) <= age) {
                turn++;
                face = faceAt(turn);
                spin(challenge.creator());
                spin(acceptor);
            }
            return false;
        }

        private void open(UUID participant, boolean interrupt) {
            ServerPlayer player = server.getPlayerList().getPlayer(participant);
            if (player == null) {
                return;
            }
            boolean onCoinflipScreen = player.containerMenu instanceof ServerMenu menu
                    && (menu.view() instanceof CoinflipLobbyScreen || menu.view() instanceof CoinflipConfirmScreen
                    || menu.view() instanceof CoinflipCreateScreen || menu.view() instanceof Flip);
            // A creator who is doing something else only gets the ActionBar.
            if (onCoinflipScreen || interrupt && player.containerMenu == player.inventoryMenu) {
                ServerMenu.open(player, this);
            }
        }

        private void redraw(UUID participant) {
            ServerPlayer player = server.getPlayerList().getPlayer(participant);
            if (player != null && HubSupport.viewing(player, this)) {
                ServerMenu.redraw(player);
            }
        }

        private void spin(UUID participant) {
            ServerPlayer player = server.getPlayerList().getPlayer(participant);
            if (player == null) {
                return;
            }
            redraw(participant);
            Feedback.actionBar(player, HubSupport.text("Flipping... " + CoinflipText.side(face), ChatFormatting.GOLD));
            player.playNotifySound(SoundEvents.NOTE_BLOCK_HAT.value(), SoundSource.PLAYERS, 0.5f, 1.2f);
        }

        private void report(UUID participant, CoinSide picked, String opponent) {
            ServerPlayer player = server.getPlayerList().getPlayer(participant);
            if (player == null) {
                return;
            }
            boolean won = participant.equals(winner);
            String amount = runtime.economy().format(won
                    ? Money.subtract(Money.multiply(challenge.stake(), 2), challenge.fee()) : challenge.stake());
            MutableComponent message = Component.literal(CoinflipText.side(outcome) + "! "
                    + (won ? "You won " + amount + " against " : "You lost " + amount + " to ") + opponent + ". ");
            if (!opponent.equals("Unknown")) {
                Money money = new Money(runtime.config().current().currency());
                String rematch = "/coinflip " + money.formatPlain(challenge.stake()) + " "
                        + picked.name().toLowerCase(Locale.ROOT) + " " + opponent;
                message.append(CoinflipText.command("[Rematch]", rematch,
                        "Challenge " + opponent + " again for " + runtime.economy().format(challenge.stake()),
                        ChatFormatting.AQUA));
            }
            if (won) {
                Feedback.success(player, message);
            } else {
                Feedback.error(player, message);
            }
            Feedback.actionBar(player, HubSupport.text(CoinflipText.side(outcome) + " - "
                            + (won ? "you won " + amount : "you lost " + amount),
                    won ? ChatFormatting.GREEN : ChatFormatting.RED));
        }

        @Override
        public Component title() {
            return Component.literal("Coinflip");
        }

        @Override
        public int rows() {
            return 3;
        }

        @Override
        public void draw(MenuCanvas canvas) {
            canvas.fill(Icons.filler());
            drawPlayer(canvas, 11, challenge.creator(), creatorName, challenge.creatorSide());
            drawPlayer(canvas, 15, acceptor, acceptorName, CoinflipText.opposite(challenge.creatorSide()));
            canvas.set(13, Icons.button(CoinflipText.icon(face),
                    HubSupport.text(CoinflipText.side(face), revealed ? ChatFormatting.GREEN : ChatFormatting.GOLD),
                    List.of(HubSupport.text("Stake: " + runtime.economy().format(challenge.stake()),
                            ChatFormatting.GRAY))));
            if (!revealed) {
                return;
            }
            int column = winner.equals(challenge.creator()) ? 2 : 6;
            canvas.set(column, Icons.button(Items.LIME_STAINED_GLASS_PANE,
                    HubSupport.text("Winner", ChatFormatting.GREEN), List.of()));
            canvas.set(18 + column, Icons.button(Items.LIME_STAINED_GLASS_PANE,
                    HubSupport.text("Winner", ChatFormatting.GREEN), List.of()));
            canvas.set(22, Icons.button(Items.ARROW,
                    HubSupport.text("Back to lobby", ChatFormatting.YELLOW), List.of()), click -> {
                Feedback.click(click.player());
                CoinflipLobbyScreen.open(click.player());
            });
        }

        private void drawPlayer(MenuCanvas canvas, int slot, UUID id, String name, CoinSide picked) {
            canvas.set(slot, Icons.head(id, name, HubSupport.text(name, ChatFormatting.YELLOW),
                    List.of(HubSupport.text(CoinflipText.side(picked), ChatFormatting.GRAY))));
        }
    }
}

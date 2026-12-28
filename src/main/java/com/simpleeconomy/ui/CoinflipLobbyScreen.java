package com.simpleeconomy.ui;

import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.config.CoinflipSettings;
import com.simpleeconomy.rewards.CoinflipChallenge;
import com.simpleeconomy.rewards.CoinflipResult;
import com.simpleeconomy.rewards.CoinflipState;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class CoinflipLobbyScreen implements MenuView {
    private static final Logger LOGGER = LoggerFactory.getLogger(CoinflipLobbyScreen.class);
    private static final int PAGE_SIZE = 45;

    private int page;
    private boolean cancelling;

    private CoinflipLobbyScreen() {
    }

    public static void open(ServerPlayer player) {
        if (HubSupport.runtime(player).isPresent()) {
            ServerMenu.open(player, new CoinflipLobbyScreen());
        }
    }

    @Override
    public Component title() {
        return Component.literal("Coinflip Lobby");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    public void draw(MenuCanvas canvas) {
        for (int slot = PAGE_SIZE; slot < 54; slot++) {
            canvas.set(slot, Icons.filler());
        }
        canvas.set(45, Icons.button(Items.ARROW, HubSupport.text("Back", ChatFormatting.YELLOW), List.of()), click -> {
            Feedback.click(click.player());
            // Coinflip has its own permission, so a player can be here without the games.
            if (Permissions.check(click.player(), Permissions.GAMES)) {
                GamesLobbyScreen.open(click.player());
            } else {
                HubScreen.open(click.player());
            }
        });

        Optional<EconomyRuntime> runtime = EconomyRuntime.current();
        if (runtime.isEmpty()) {
            canvas.set(22, Icons.button(Items.BARRIER,
                    HubSupport.text("Economy unavailable", ChatFormatting.RED), List.of()));
            return;
        }
        EconomyRuntime economy = runtime.get();
        UUID viewer = canvas.viewer().getUUID();
        long now = economy.clock().millis();
        List<CoinflipChallenge> challenges = economy.coinflip().openChallenges().stream()
                .filter(challenge -> challenge.state() == CoinflipState.OPEN && challenge.expiresAt() > now)
                .filter(challenge -> challenge.creator().equals(viewer)
                        || challenge.target().map(viewer::equals).orElse(true))
                .sorted(Comparator
                        .<CoinflipChallenge>comparingInt(challenge -> priority(challenge, viewer))
                        .thenComparingLong(CoinflipChallenge::createdAt)
                        .thenComparing(CoinflipChallenge::challengeId))
                .toList();

        int pages = Math.max(1, (challenges.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        page = Math.min(page, pages - 1);
        int first = page * PAGE_SIZE;
        for (int i = first; i < Math.min(challenges.size(), first + PAGE_SIZE); i++) {
            drawChallenge(canvas, economy, challenges.get(i), now, i - first);
        }
        if (challenges.isEmpty()) {
            canvas.set(22, Icons.button(Items.PAPER, HubSupport.text("No open challenges", ChatFormatting.GRAY),
                    List.of(HubSupport.text("Create one below", ChatFormatting.DARK_GRAY))));
        }

        if (page > 0) {
            canvas.set(48, Icons.button(Items.SPECTRAL_ARROW,
                    HubSupport.text("Previous page", ChatFormatting.YELLOW), List.of()),
                    click -> turn(click.player(), -1));
        }
        if (page < pages - 1) {
            canvas.set(50, Icons.button(Items.SPECTRAL_ARROW,
                    HubSupport.text("Next page", ChatFormatting.YELLOW), List.of()),
                    click -> turn(click.player(), 1));
        }

        CoinflipSettings settings = economy.config().current().coinflip();
        if (settings.enabled()) {
            canvas.set(49, Icons.button(Items.EMERALD, HubSupport.text("Create challenge", ChatFormatting.GREEN),
                    List.of(HubSupport.text("Stake " + economy.economy().format(settings.minStake()) + " to "
                            + economy.economy().format(settings.maxStake()), ChatFormatting.GRAY))), click -> {
                Feedback.click(click.player());
                CoinflipCreateScreen.open(click.player());
            });
        } else {
            canvas.set(49, Icons.button(Items.BARRIER,
                    HubSupport.text("Coinflip is disabled", ChatFormatting.RED), List.of()));
        }
        canvas.set(53, Icons.button(Items.CLOCK,
                HubSupport.text("Refresh", ChatFormatting.YELLOW), List.of()), click -> {
            Feedback.click(click.player());
            ServerMenu.redraw(click.player());
        });
    }

    private static int priority(CoinflipChallenge challenge, UUID viewer) {
        if (challenge.target().map(viewer::equals).orElse(false)) {
            return 0;
        }
        return challenge.creator().equals(viewer) ? 1 : 2;
    }

    private void drawChallenge(MenuCanvas canvas, EconomyRuntime runtime, CoinflipChallenge challenge, long now,
                               int slot) {
        UUID viewer = canvas.viewer().getUUID();
        boolean own = challenge.creator().equals(viewer);
        String creator = HubSupport.name(runtime, challenge.creator());
        List<Component> lore = new ArrayList<>();
        lore.add(HubSupport.text("Stake: " + runtime.economy().format(challenge.stake()), ChatFormatting.GOLD));
        lore.add(HubSupport.text("Creator picked: " + CoinflipText.side(challenge.creatorSide()), ChatFormatting.GRAY));
        challenge.target().ifPresent(target -> lore.add(HubSupport.text(
                "For: " + HubSupport.name(runtime, target), ChatFormatting.LIGHT_PURPLE)));
        lore.add(HubSupport.text("Expires in " + (challenge.expiresAt() - now + 999) / 1000 + "s",
                ChatFormatting.DARK_GRAY));
        lore.add(own ? HubSupport.text("Click to cancel and refund", ChatFormatting.RED)
                : HubSupport.text("Click to accept", ChatFormatting.GREEN));
        canvas.set(slot, Icons.head(challenge.creator(), creator,
                HubSupport.text(own ? "Your challenge" : creator, ChatFormatting.YELLOW), lore), click -> {
            if (own) {
                Feedback.click(click.player());
                cancel(click.player(), challenge.challengeId());
            } else {
                Feedback.click(click.player());
                CoinflipConfirmScreen.open(click.player(), challenge.challengeId());
            }
        });
    }

    private void turn(ServerPlayer player, int delta) {
        page = Math.max(0, page + delta);
        Feedback.click(player);
        ServerMenu.redraw(player);
    }

    private void cancel(ServerPlayer player, UUID challengeId) {
        if (cancelling) {
            return;
        }
        HubSupport.runtime(player).ifPresent(runtime -> {
            cancelling = true;
            UUID id = player.getUUID();
            runtime.coinflip().cancel(id, challengeId).whenComplete((result, error) -> {
                cancelling = false;
                if (error != null) {
                    LOGGER.warn("Could not cancel coinflip {}", challengeId, error);
                }
                ServerPlayer online = runtime.server().getPlayerList().getPlayer(id);
                if (online == null) {
                    return;
                }
                if (error != null) {
                    Feedback.error(online, Component.literal("Could not cancel the challenge"));
                } else if (result.status() == CoinflipResult.Status.SUCCESS) {
                    Feedback.actionBar(online, HubSupport.text("Challenge cancelled, stake refunded",
                            ChatFormatting.GREEN));
                } else {
                    Feedback.error(online, Component.literal(CoinflipText.failure(result.status())));
                }
                if (HubSupport.viewing(online, this)) {
                    ServerMenu.redraw(online);
                }
            });
        });
    }
}

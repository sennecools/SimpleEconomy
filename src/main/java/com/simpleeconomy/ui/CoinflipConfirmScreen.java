package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.rewards.CoinflipChallenge;
import com.simpleeconomy.rewards.CoinflipResult;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class CoinflipConfirmScreen implements MenuView {
    private static final Logger LOGGER = LoggerFactory.getLogger(CoinflipConfirmScreen.class);

    private final UUID challengeId;
    private boolean accepting;

    private CoinflipConfirmScreen(UUID challengeId) {
        this.challengeId = challengeId;
    }

    public static void open(ServerPlayer player, UUID challengeId) {
        ServerMenu.open(player, new CoinflipConfirmScreen(challengeId));
    }

    @Override
    public Component title() {
        return Component.literal("Accept Coinflip?");
    }

    @Override
    public int rows() {
        return 3;
    }

    @Override
    public void draw(MenuCanvas canvas) {
        canvas.fill(Icons.filler());
        if (accepting) {
            canvas.set(13, Icons.button(Items.CLOCK,
                    HubSupport.text("Flipping...", ChatFormatting.GOLD), List.of()));
            return;
        }
        canvas.set(15, Icons.button(Items.RED_CONCRETE, HubSupport.text("Back", ChatFormatting.RED), List.of()),
                click -> {
                    Feedback.click(click.player());
                    CoinflipLobbyScreen.open(click.player());
                });

        Optional<EconomyRuntime> runtime = EconomyRuntime.current();
        Optional<CoinflipChallenge> found = runtime.flatMap(current -> current.coinflip().openChallenges().stream()
                .filter(challenge -> challenge.challengeId().equals(challengeId))
                .findFirst());
        if (found.isEmpty()) {
            canvas.set(13, Icons.button(Items.BARRIER,
                    HubSupport.text("That challenge is no longer open", ChatFormatting.RED), List.of()));
            return;
        }
        EconomyRuntime economy = runtime.get();
        CoinflipChallenge challenge = found.get();
        String creator = HubSupport.name(economy, challenge.creator());
        List<Component> terms = List.of(
                HubSupport.text("Stake: " + economy.economy().format(challenge.stake()), ChatFormatting.GOLD),
                HubSupport.text("Your side: " + CoinflipText.side(CoinflipText.opposite(challenge.creatorSide())),
                        ChatFormatting.YELLOW),
                HubSupport.text("Winner receives: "
                                + economy.economy().format(CoinflipText.payout(economy, challenge.stake())),
                        ChatFormatting.GREEN));
        canvas.set(13, Icons.head(challenge.creator(), creator,
                HubSupport.text(creator, ChatFormatting.YELLOW), terms));
        canvas.set(11, Icons.button(Items.LIME_CONCRETE, HubSupport.text("Accept", ChatFormatting.GREEN), terms),
                click -> accept(click.player()));
    }

    private void accept(ServerPlayer player) {
        if (accepting) {
            return;
        }
        HubSupport.runtime(player).ifPresent(runtime -> {
            accepting = true;
            Feedback.click(player);
            ServerMenu.redraw(player);
            UUID id = player.getUUID();
            runtime.coinflip().accept(id, challengeId).whenComplete((result, error) -> {
                if (error != null) {
                    LOGGER.warn("Could not accept coinflip {}", challengeId, error);
                } else if (result.status() == CoinflipResult.Status.SUCCESS) {
                    // The Settled event replaces this screen with the animation.
                    return;
                }
                accepting = false;
                ServerPlayer online = runtime.server().getPlayerList().getPlayer(id);
                if (online == null) {
                    return;
                }
                Feedback.error(online, Component.literal(
                        error != null ? "Could not accept the challenge" : CoinflipText.failure(result.status())));
                if (HubSupport.viewing(online, this)) {
                    CoinflipLobbyScreen.open(online);
                }
            });
        });
    }
}

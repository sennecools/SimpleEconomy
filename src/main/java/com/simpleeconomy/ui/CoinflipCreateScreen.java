package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.config.CoinflipSettings;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.rewards.CoinSide;
import com.simpleeconomy.rewards.CoinflipResult;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

final class CoinflipCreateScreen implements MenuView {
    private static final Logger LOGGER = LoggerFactory.getLogger(CoinflipCreateScreen.class);
    private static final long[] PRESET_FACTORS = {1, 5, 25, 100};

    private CoinSide side = CoinSide.HEADS;
    private long stake;
    private boolean creating;

    private CoinflipCreateScreen(long stake) {
        this.stake = stake;
    }

    static void open(ServerPlayer player) {
        HubSupport.runtime(player).ifPresent(runtime -> ServerMenu.open(player,
                new CoinflipCreateScreen(runtime.config().current().coinflip().minStake())));
    }

    @Override
    public Component title() {
        return Component.literal("New Coinflip");
    }

    @Override
    public int rows() {
        return 3;
    }

    @Override
    public void draw(MenuCanvas canvas) {
        canvas.fill(Icons.filler());
        canvas.set(18, Icons.button(Items.ARROW, HubSupport.text("Back", ChatFormatting.YELLOW), List.of()), click -> {
            Feedback.click(click.player());
            CoinflipLobbyScreen.open(click.player());
        });
        Optional<EconomyRuntime> runtime = EconomyRuntime.current();
        if (runtime.isEmpty()) {
            canvas.set(13, Icons.button(Items.BARRIER,
                    HubSupport.text("Economy unavailable", ChatFormatting.RED), List.of()));
            return;
        }
        EconomyRuntime economy = runtime.get();
        CoinflipSettings settings = economy.config().current().coinflip();
        ServerPlayer viewer = canvas.viewer();

        canvas.set(4, Icons.head(viewer.getUUID(), viewer.getGameProfile().getName(),
                HubSupport.text("Your balance", ChatFormatting.YELLOW),
                List.of(HubSupport.text(economy.economy().format(economy.economy().getBalance(viewer.getUUID())),
                        ChatFormatting.GOLD))));
        canvas.set(10, Icons.button(CoinflipText.icon(side),
                HubSupport.text("Side: " + CoinflipText.side(side), ChatFormatting.YELLOW),
                List.of(HubSupport.text("Click to switch", ChatFormatting.GRAY))), click -> {
            side = CoinflipText.opposite(side);
            Feedback.click(click.player());
            ServerMenu.redraw(click.player());
        });

        List<Long> presets = presets(settings);
        for (int i = 0; i < presets.size(); i++) {
            long preset = presets.get(i);
            canvas.set(12 + i, Icons.button(preset == stake ? Items.GOLD_BLOCK : Items.GOLD_NUGGET,
                    HubSupport.text(economy.economy().format(preset),
                            preset == stake ? ChatFormatting.GREEN : ChatFormatting.GOLD), List.of()), click -> {
                stake = preset;
                Feedback.click(click.player());
                ServerMenu.redraw(click.player());
            });
        }
        canvas.set(16, Icons.button(Items.NAME_TAG, HubSupport.text("Custom amount", ChatFormatting.AQUA), List.of(
                HubSupport.text("Min: " + economy.economy().format(settings.minStake()), ChatFormatting.GRAY),
                HubSupport.text("Max: " + economy.economy().format(settings.maxStake()), ChatFormatting.GRAY))),
                click -> askAmount(click.player()));

        if (creating) {
            canvas.set(22, Icons.button(Items.CLOCK,
                    HubSupport.text("Creating...", ChatFormatting.GRAY), List.of()));
            return;
        }
        canvas.set(22, Icons.button(Items.LIME_CONCRETE, HubSupport.text("Create challenge", ChatFormatting.GREEN),
                List.of(HubSupport.text("Stake: " + economy.economy().format(stake), ChatFormatting.GOLD),
                        HubSupport.text("Side: " + CoinflipText.side(side), ChatFormatting.YELLOW),
                        HubSupport.text("Winner receives: "
                                + economy.economy().format(CoinflipText.payout(economy, stake)), ChatFormatting.GREEN),
                        HubSupport.text("Expires after " + settings.challengeTimeoutSeconds() + "s",
                                ChatFormatting.DARK_GRAY))),
                click -> create(click.player()));
    }

    private static List<Long> presets(CoinflipSettings settings) {
        List<Long> presets = new ArrayList<>();
        for (long factor : PRESET_FACTORS) {
            if (settings.minStake() <= settings.maxStake() / factor) {
                presets.add(Money.multiply(settings.minStake(), factor));
            }
        }
        return presets;
    }

    private void askAmount(ServerPlayer player) {
        HubSupport.runtime(player).ifPresent(runtime -> {
            Money money = new Money(runtime.config().current().currency());
            CoinflipSettings settings = runtime.config().current().coinflip();
            Feedback.click(player);
            AnvilInputMenu.open(player, Component.literal("Stake amount"), money.formatPlain(stake), text -> {
                OptionalLong amount = money.parse(text);
                if (amount.isEmpty()) {
                    return Optional.of(Component.literal("Not a valid amount"));
                }
                if (amount.getAsLong() < settings.minStake() || amount.getAsLong() > settings.maxStake()) {
                    return Optional.of(Component.literal("Outside the allowed stake range"));
                }
                return Optional.empty();
            }, text -> {
                stake = money.parse(text).orElseThrow();
                ServerMenu.open(player, this);
            }, () -> ServerMenu.open(player, this));
        });
    }

    private void create(ServerPlayer player) {
        if (creating) {
            return;
        }
        HubSupport.runtime(player).ifPresent(runtime -> {
            creating = true;
            Feedback.click(player);
            ServerMenu.redraw(player);
            UUID id = player.getUUID();
            long offered = stake;
            CoinSide picked = side;
            runtime.coinflip().create(id, Optional.empty(), offered, picked).whenComplete((result, error) -> {
                creating = false;
                if (error != null) {
                    LOGGER.warn("Could not create a coinflip for {}", id, error);
                }
                ServerPlayer online = runtime.server().getPlayerList().getPlayer(id);
                if (online == null) {
                    return;
                }
                if (error == null && result.status() == CoinflipResult.Status.SUCCESS) {
                    announceCreated(online, runtime, result, offered, picked);
                    if (HubSupport.viewing(online, this)) {
                        CoinflipLobbyScreen.open(online);
                    }
                    return;
                }
                Feedback.error(online, Component.literal(
                        error != null ? "Could not create the challenge" : CoinflipText.failure(result.status())));
                if (HubSupport.viewing(online, this)) {
                    ServerMenu.redraw(online);
                }
            });
        });
    }

    private static void announceCreated(ServerPlayer player, EconomyRuntime runtime, CoinflipResult result,
                                        long stake, CoinSide side) {
        String cancel = "/coinflip cancel " + result.challenge().orElseThrow().challengeId();
        Feedback.success(player, Component.literal("Coinflip created: " + runtime.economy().format(stake) + " on "
                        + CoinflipText.side(side) + " ")
                .append(CoinflipText.command("[Cancel]", cancel, "Cancel and refund your stake", ChatFormatting.RED)));
    }
}

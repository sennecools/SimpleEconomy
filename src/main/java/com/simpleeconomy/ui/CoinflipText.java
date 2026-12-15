package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.rewards.CoinSide;
import com.simpleeconomy.rewards.CoinflipResult;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.math.RoundingMode;

final class CoinflipText {
    private CoinflipText() {
    }

    static CoinSide opposite(CoinSide side) {
        return side == CoinSide.HEADS ? CoinSide.TAILS : CoinSide.HEADS;
    }

    static String side(CoinSide side) {
        return side == CoinSide.HEADS ? "Heads" : "Tails";
    }

    static Item icon(CoinSide side) {
        return side == CoinSide.HEADS ? Items.GOLD_INGOT : Items.IRON_INGOT;
    }

    static long payout(EconomyRuntime runtime, long stake) {
        long pot = Money.multiply(stake, 2);
        int feeBps = runtime.config().current().coinflip().houseFeeBps();
        return Money.subtract(pot, Money.basisPoints(pot, feeBps, RoundingMode.FLOOR));
    }

    static Component command(String label, String command, String hover, ChatFormatting color) {
        return Component.literal(label).withStyle(style -> style
                .withColor(color)
                .withBold(true)
                //? if >=1.21.5 {
                /*.withClickEvent(new ClickEvent.RunCommand(command))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(hover))));
                *///?} else {
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
                //?}
    }

    static String failure(CoinflipResult.Status status) {
        return switch (status) {
            case SUCCESS -> throw new IllegalArgumentException("SUCCESS is not a failure");
            case DISABLED -> "Coinflip is disabled";
            case INVALID_STAKE -> "That stake is not allowed";
            case INSUFFICIENT_FUNDS -> "Not enough money for that stake";
            case TOO_MANY_OPEN -> "You have too many open challenges";
            case NOT_FOUND, NOT_OPEN -> "That challenge is no longer open";
            case NOT_ALLOWED -> "You can't do that with this challenge";
            case BUSY -> "The economy is busy, try again";
            case UNAVAILABLE -> "Economy unavailable";
            case FAILED -> "The coinflip failed";
        };
    }
}

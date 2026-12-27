package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.market.MarketStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.OptionalLong;

final class MarketOrderCreateScreen extends ShopDraftScreen {
    MarketOrderCreateScreen(ServerPlayer player, Runnable back) {
        super(player, back);
    }

    @Override
    public Component title() {
        return ShopUi.text("New buy order");
    }

    @Override
    public int rows() {
        return 4;
    }

    private OptionalLong escrow() {
        try {
            return OptionalLong.of(Money.multiply(unitPrice, quantity));
        } catch (ArithmeticException e) {
            return OptionalLong.empty();
        }
    }

    @Override
    void render(EconomyRuntime runtime) {
        long max = runtime.config().current().market().maxListingStock();
        itemSlot(4, quantity);
        quantityButtons(10, max, false);
        priceButton(20, runtime);
        categoryButton(24);
        backButton(27, back);
        OptionalLong total = escrow();
        if (pending()) {
            set(31, ShopUi.button(Items.CLOCK, ShopUi.text("Processing...", ChatFormatting.YELLOW)));
        } else if (item == null || unitPrice <= 0 || total.isEmpty()) {
            set(31, ShopUi.button(Items.GRAY_CONCRETE, ShopUi.text("Choose an item and price", ChatFormatting.GRAY)));
        } else {
            String cost = ShopUi.money(runtime, total.getAsLong());
            transactionButton(31, "place buy order: " + ListingText.itemCount(quantity) + " for " + cost, List.of(
                    ShopUi.text(quantity + "x " + displayName, ChatFormatting.WHITE),
                    ShopUi.text("Held in escrow: " + cost, ChatFormatting.GOLD),
                    ShopUi.text("Balance: " + ShopUi.money(runtime, runtime.economy().getBalance(player.getUUID())),
                            ChatFormatting.GRAY)), () -> place(runtime));
        }
    }

    private void place(EconomyRuntime runtime) {
        submit(runtime.market().placeBuyOrder(player.getUUID(), item, displayName, category, quantity, unitPrice),
                (current, result) -> {
                    if (result.status() != MarketStatus.SUCCESS) {
                        ShopUi.fail(current, result.status());
                        return;
                    }
                    Feedback.success(current, ShopUi.text("Buy order placed", ChatFormatting.GREEN));
                    if (isCurrent()) {
                        back.run();
                    }
                });
    }
}

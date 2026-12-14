package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.market.MarketStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.math.BigDecimal;

final class ShopSellScreen extends ShopDraftScreen {
    ShopSellScreen(ServerPlayer player, Runnable back) {
        super(player, back);
    }

    @Override
    public Component title() {
        return ShopUi.text("Sell an item");
    }

    @Override
    public int rows() {
        return 4;
    }

    @Override
    void itemSelected(ItemStack stack) {
        quantity = stack.getCount();
    }

    private long maxQuantity(EconomyRuntime runtime) {
        return item == null ? 0
                : Math.min(InventoryPort.of(player).count(item), runtime.config().current().market().maxListingStock());
    }

    @Override
    void render(EconomyRuntime runtime) {
        long max = maxQuantity(runtime);
        itemSlot(4, quantity);
        quantityButtons(10, max, true);
        priceButton(20, runtime);
        categoryButton(24);
        backButton(27, back);
        if (pending()) {
            set(31, ShopUi.button(Items.CLOCK, ShopUi.text("Processing...", ChatFormatting.YELLOW)));
        } else if (item == null || unitPrice <= 0 || quantity < 1 || quantity > max) {
            set(31, ShopUi.button(Items.GRAY_CONCRETE,
                    ShopUi.text("Choose an item, quantity and price", ChatFormatting.GRAY)));
        } else {
            button(31, ShopUi.button(Items.LIME_CONCRETE, ShopUi.text("List for sale", ChatFormatting.GREEN),
                    ShopUi.text(quantity + "x " + displayName, ChatFormatting.WHITE),
                    ShopUi.text(ShopUi.money(runtime, unitPrice) + " each", ChatFormatting.GOLD),
                    ShopUi.text("Sales tax: " + BigDecimal.valueOf(runtime.config().current().market().salesTaxBps(), 2)
                            .toPlainString() + "%", ChatFormatting.GRAY)), click -> list(runtime));
        }
    }

    private void list(EconomyRuntime runtime) {
        long amount = quantity;
        String name = displayName;
        if (amount > maxQuantity(runtime)) {
            ShopUi.fail(player, MarketStatus.ITEMS_MISSING);
            refresh();
            return;
        }
        submit(runtime.market().createListing(InventoryPort.of(player), item, name, category, amount, unitPrice),
                (current, result) -> {
                    if (result.status() != MarketStatus.SUCCESS) {
                        ShopUi.failDeposit(current, result.status());
                        return;
                    }
                    Feedback.success(current, ShopUi.text("Listed " + amount + "x " + name, ChatFormatting.GREEN));
                    if (isCurrent()) {
                        back.run();
                    }
                });
    }
}

package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.market.MarketStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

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
            long taxBps = runtime.config().current().market().salesTaxBps();
            List<Component> lore = new ArrayList<>();
            lore.add(ShopUi.text(quantity + "x " + displayName, ChatFormatting.WHITE));
            lore.add(ShopUi.text(ShopUi.money(runtime, unitPrice) + " each", ChatFormatting.GOLD));
            try {
                long gross = Money.multiply(unitPrice, quantity);
                long tax = Money.basisPoints(gross, taxBps, RoundingMode.FLOOR);
                lore.add(ShopUi.text("Gross: " + ShopUi.money(runtime, gross), ChatFormatting.WHITE));
                lore.add(ShopUi.text("Tax: " + ShopUi.money(runtime, tax) + " ("
                        + BigDecimal.valueOf(taxBps, 2).toPlainString() + "%)", ChatFormatting.GRAY));
                lore.add(ShopUi.text("Net payout: " + ShopUi.money(runtime, Money.subtract(gross, tax)),
                        ChatFormatting.GREEN));
            } catch (ArithmeticException e) {
                lore.add(ShopUi.text("Total is too large", ChatFormatting.RED));
            }
            button(31, ShopUi.button(Items.LIME_CONCRETE, ShopUi.text("List for sale", ChatFormatting.GREEN),
                    lore.toArray(Component[]::new)), click -> list(runtime));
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

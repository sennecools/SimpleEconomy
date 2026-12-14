package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.market.BuyOrderRecord;
import com.simpleeconomy.market.MarketStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class MarketFillScreen extends ShopView {
    private static final long[] PRESETS = {1, 16, 64};

    private final UUID orderId;
    private final Runnable back;

    MarketFillScreen(ServerPlayer player, UUID orderId, Runnable back) {
        super(player);
        this.orderId = orderId;
        this.back = back;
    }

    @Override
    public Component title() {
        return ShopUi.text("Sell to buy order");
    }

    @Override
    public int rows() {
        return 3;
    }

    private Optional<BuyOrderRecord> order(EconomyRuntime runtime) {
        return runtime.market().view().openBuyOrders().stream().filter(o -> o.orderId().equals(orderId)).findFirst();
    }

    @Override
    void render(EconomyRuntime runtime) {
        backButton(22, back);
        Optional<BuyOrderRecord> found = order(runtime);
        if (found.isEmpty()) {
            set(4, ShopUi.button(Items.BARRIER, ShopUi.text("This order is no longer open", ChatFormatting.RED)));
            return;
        }
        BuyOrderRecord order = found.get();
        long remaining = order.quantityTotal() - order.quantityFilled();
        long max = Math.min(remaining, InventoryPort.of(player).count(order.item()));
        set(4, icon(runtime, order, remaining, new ArrayList<>(List.of(
                ShopUi.text("Pays: " + ShopUi.money(runtime, order.unitPrice()) + " each", ChatFormatting.GOLD),
                ShopUi.text("Wanted: " + remaining, ChatFormatting.GRAY),
                ShopUi.text("You have: " + InventoryPort.of(player).count(order.item()), ChatFormatting.GRAY)))));
        for (int i = 0; i < PRESETS.length; i++) {
            sellButton(10 + i, order, PRESETS[i], max);
        }
        sellButton(13, order, max, max);
        if (max > 0) {
            button(14, ShopUi.button(Items.NAME_TAG, ShopUi.text("Sell custom amount", ChatFormatting.YELLOW)),
                    click -> promptNumber("Sell how many?", max, quantity -> confirm(order, quantity, Optional.empty())));
        }
    }

    private void sellButton(int slot, BuyOrderRecord order, long quantity, long max) {
        if (quantity > 0 && quantity <= max) {
            button(slot, ShopUi.button(Items.GOLD_NUGGET, ShopUi.text("Sell " + quantity, ChatFormatting.YELLOW)),
                    click -> confirm(order, quantity, Optional.empty()));
        } else {
            set(slot, ShopUi.button(Items.GRAY_DYE, ShopUi.text("Cannot sell " + (quantity > 0 ? quantity : "any"),
                    ChatFormatting.GRAY)));
        }
    }

    private ItemStack icon(EconomyRuntime runtime, BuyOrderRecord order, long amount, List<Component> lore) {
        lore.add(ShopUi.text("Buyer: " + ShopUi.playerName(runtime, order.buyer()), ChatFormatting.GRAY));
        return ShopUi.item(player, order.item(), order.displayName(), amount, lore);
    }

    private void confirm(BuyOrderRecord order, long quantity, Optional<String> notice) {
        new ShopConfirmScreen(player, "Confirm sale", runtime -> {
            List<Component> lore = new ArrayList<>();
            notice.ifPresent(text -> lore.add(ShopUi.text(text, ChatFormatting.RED)));
            lore.add(ShopUi.text("Selling: " + quantity, ChatFormatting.WHITE));
            lore.add(ShopUi.text("Unit price: " + ShopUi.money(runtime, order.unitPrice()), ChatFormatting.GOLD));
            try {
                long total = Money.multiply(order.unitPrice(), quantity);
                long tax = Money.basisPoints(total, runtime.config().current().market().salesTaxBps(), RoundingMode.FLOOR);
                lore.add(ShopUi.text("Tax: " + ShopUi.money(runtime, tax), ChatFormatting.GRAY));
                lore.add(ShopUi.text("You receive: " + ShopUi.money(runtime, Money.subtract(total, tax)),
                        ChatFormatting.GREEN));
            } catch (ArithmeticException e) {
                lore.add(ShopUi.text("Total is too large", ChatFormatting.RED));
            }
            return icon(runtime, order, quantity, lore);
        }, screen -> fill(screen, order, quantity), this::show).show();
    }

    private void fill(ShopConfirmScreen screen, BuyOrderRecord terms, long quantity) {
        EconomyRuntime.current().ifPresent(runtime -> {
            InventoryPort port = InventoryPort.of(player);
            if (port.count(terms.item()) < quantity) {
                ShopUi.fail(player, MarketStatus.ITEMS_MISSING);
                return;
            }
            screen.submit(runtime.market().fillBuyOrder(port, orderId, terms.revision(), terms.unitPrice(), quantity),
                    (current, result) -> {
                        switch (result.status()) {
                            case SUCCESS -> {
                                Feedback.success(current, ShopUi.text("Sold " + quantity + "x " + terms.displayName(),
                                        ChatFormatting.GREEN));
                                if (screen.isCurrent()) {
                                    show();
                                }
                            }
                            case STALE_TERMS -> {
                                ShopUi.failDeposit(current, result.status());
                                if (screen.isCurrent()) {
                                    order(runtime).ifPresentOrElse(latest -> confirm(latest, quantity, Optional.of(
                                                    "Terms changed, unit price is now "
                                                            + ShopUi.money(runtime, latest.unitPrice()))),
                                            this::show);
                                }
                            }
                            default -> ShopUi.failDeposit(current, result.status());
                        }
                    });
        });
    }
}

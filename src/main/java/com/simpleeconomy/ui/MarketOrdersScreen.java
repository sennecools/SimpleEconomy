package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.market.BuyOrderRecord;
import com.simpleeconomy.market.MarketStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class MarketOrdersScreen extends ShopView {
    private static final int PAGE_SIZE = 45;

    private final Runnable back;
    private boolean mineOnly;
    private int page;

    MarketOrdersScreen(ServerPlayer player, Runnable back) {
        super(player);
        this.back = back;
    }

    @Override
    public Component title() {
        return ShopUi.text("Buy orders");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    void render(EconomyRuntime runtime) {
        List<BuyOrderRecord> orders = new ArrayList<>(runtime.market().view().openBuyOrders());
        if (mineOnly) {
            orders.removeIf(order -> !order.buyer().equals(player.getUUID()));
        }
        orders.sort(Comparator.comparingLong(BuyOrderRecord::createdAt).reversed());
        int pages = pageCount(orders.size(), PAGE_SIZE);
        page = Math.min(page, pages - 1);
        List<BuyOrderRecord> visible = pageOf(orders, page, PAGE_SIZE);
        for (int slot = 0; slot < visible.size(); slot++) {
            BuyOrderRecord order = visible.get(slot);
            boolean own = order.buyer().equals(player.getUUID());
            button(slot, icon(runtime, order, own), click -> {
                if (own) {
                    confirmCancel(order);
                } else {
                    new MarketFillScreen(player, order.orderId(), this::show).show();
                }
            });
        }
        if (orders.isEmpty()) {
            set(22, ShopUi.button(Items.BARRIER, ShopUi.text("No open buy orders", ChatFormatting.RED)));
        }
        backButton(49, back);
        button(47, ShopUi.button(Items.SPYGLASS,
                        ShopUi.text("My orders only: " + (mineOnly ? "on" : "off"), ChatFormatting.AQUA)),
                click -> {
                    mineOnly = !mineOnly;
                    page = 0;
                    refresh();
                });
        if (runtime.config().current().market().buyOrdersEnabled()) {
            button(51, ShopUi.button(Items.WRITABLE_BOOK, ShopUi.text("New buy order", ChatFormatting.GREEN)),
                    click -> new MarketOrderCreateScreen(player, this::show).show());
        } else {
            set(51, ShopUi.button(Items.BARRIER, ShopUi.text("Buy orders are disabled", ChatFormatting.RED)));
        }
        pager(45, 53, page, pages, target -> page = target);
    }

    private ItemStack icon(EconomyRuntime runtime, BuyOrderRecord order, boolean own) {
        long remaining = order.quantityTotal() - order.quantityFilled();
        return ShopUi.item(player, order.item(), order.displayName(), remaining, List.of(
                ShopUi.text("Pays: " + ShopUi.money(runtime, order.unitPrice()) + " each", ChatFormatting.GOLD),
                ShopUi.text("Wanted: " + remaining + " of " + order.quantityTotal(), ChatFormatting.GRAY),
                ShopUi.text("Buyer: " + ShopUi.playerName(runtime, order.buyer()), ChatFormatting.GRAY),
                ShopUi.text(own ? "Click to cancel your order" : "Click to sell to this order", ChatFormatting.YELLOW)));
    }

    private void confirmCancel(BuyOrderRecord order) {
        new ShopConfirmScreen(player, "Cancel buy order?",
                runtime -> icon(runtime, order, true),
                screen -> EconomyRuntime.current().ifPresent(runtime -> screen.submit(
                        runtime.market().cancelBuyOrder(player.getUUID(), order.orderId()),
                        (current, result) -> {
                            if (result.status() == MarketStatus.SUCCESS) {
                                Feedback.success(current, ShopUi.text("Order cancelled and escrow refunded",
                                        ChatFormatting.GREEN));
                            } else {
                                ShopUi.fail(current, result.status());
                            }
                            if (screen.isCurrent()) {
                                show();
                            }
                        })),
                this::show).show();
    }
}

package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.market.ListingRecord;
import com.simpleeconomy.market.ListingState;
import com.simpleeconomy.market.MarketStatus;
import com.simpleeconomy.market.Purchase;
import com.simpleeconomy.market.ShopKind;
import com.simpleeconomy.market.ShopRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;

final class MarketListingScreen extends ShopView {
    private static final long[] SELL_PRESETS = {1, 16, 64};

    private final UUID listingId;
    private final Runnable back;

    MarketListingScreen(ServerPlayer player, UUID listingId, Runnable back) {
        super(player);
        this.listingId = listingId;
        this.back = back;
    }

    @Override
    public Component title() {
        return ShopUi.text("Listing");
    }

    @Override
    public int rows() {
        return 4;
    }

    private static Optional<ListingRecord> active(EconomyRuntime runtime, UUID listingId) {
        return runtime.market().view().listing(listingId).filter(listing -> listing.state() == ListingState.ACTIVE);
    }

    @Override
    void render(EconomyRuntime runtime) {
        backButton(27, back);
        Optional<ListingRecord> found = active(runtime, listingId);
        Optional<ShopRecord> foundShop = found.flatMap(listing -> runtime.market().view().shop(listing.shopId()));
        if (found.isEmpty() || foundShop.isEmpty()) {
            set(4, ShopUi.button(Items.BARRIER, ShopUi.text("No longer available", ChatFormatting.RED)));
            return;
        }
        ListingRecord listing = found.get();
        ShopRecord shop = foundShop.get();
        set(4, ShopUi.listingIcon(runtime, player, listing, details(runtime, listing, shop)));
        button(30, ShopUi.button(Items.CHEST, ShopUi.text("Visit " + shop.name(), ChatFormatting.AQUA)),
                click -> MarketScreen.openShop(player, shop.shopId()));
        if (ShopUi.owns(shop, player.getUUID())) {
            button(13, ShopUi.button(Items.ANVIL, ShopUi.text("Manage your listing", ChatFormatting.GREEN)),
                    click -> new ShopListingScreen(player, listingId, back).show());
            return;
        }
        favoriteButton(runtime, shop);
        if (shop.kind() == ShopKind.ADMIN && Permissions.check(player, Permissions.ADMIN_SHOP)) {
            button(35, ShopUi.button(Items.COMMAND_BLOCK, ShopUi.text("Edit admin listing", ChatFormatting.LIGHT_PURPLE)),
                    click -> ShopAdminListingScreen.edit(player, listing, this::show));
        }
        buyButtons(runtime, listing);
        if (listing.buybackUnitPrice().isPresent()) {
            sellButtons(runtime, listing, listing.buybackUnitPrice().getAsLong());
        }
    }

    private void favoriteButton(EconomyRuntime runtime, ShopRecord shop) {
        boolean favorite = runtime.market().view().favorites(player.getUUID()).contains(shop.shopId());
        button(31, ShopUi.button(favorite ? Items.GOLD_INGOT : Items.IRON_INGOT,
                        ShopUi.text(favorite ? "Remove from favorites" : "Add to favorites", ChatFormatting.GOLD)),
                click -> submit(runtime.market().setFavorite(player.getUUID(), shop.shopId(), !favorite), (current, result) -> {
                    if (result.status() != MarketStatus.SUCCESS) {
                        ShopUi.fail(current, result.status());
                    }
                }));
    }

    private void buyButtons(EconomyRuntime runtime, ListingRecord listing) {
        ListingText text = ShopUi.listingText(runtime, listing);
        long balance = balance(runtime);
        if (runtime.market().isOneOff(listing)) {
            buyButton(10, text.buyLabel(1), listing, text, 1, balance);
            return;
        }
        long[] amounts = text.amounts();
        for (int i = 0; i < amounts.length; i++) {
            buyButton(10 + i, text.buyLabel(amounts[i]), listing, text, amounts[i], balance);
        }
        String another = "Buy another amount";
        text.unavailableLine(1, balance).ifPresentOrElse(
                reason -> set(13, unavailable(another, ShopUi.text(reason, ChatFormatting.RED))),
                () -> {
                    long max = text.maxPurchases(balance);
                    String most = "Up to " + ListingText.itemCount(max * listing.bundleSize());
                    button(13, ShopUi.button(Items.NAME_TAG, ShopUi.text(another, ChatFormatting.GREEN),
                                    ShopUi.text(most, ChatFormatting.GRAY)),
                            click -> promptNumber(text.amountPrompt(), max,
                                    purchases -> confirmBuy(listing, purchases, Optional.empty())));
                });
    }

    private void buyButton(int slot, String label, ListingRecord listing, ListingText text, long purchases, long balance) {
        Component total = ShopUi.text(text.totalLine(purchases), ChatFormatting.GOLD);
        text.unavailableLine(purchases, balance).ifPresentOrElse(
                reason -> set(slot, unavailable(label, total, ShopUi.text(reason, ChatFormatting.RED))),
                () -> button(slot, ShopUi.button(Items.EMERALD, ShopUi.text(label, ChatFormatting.GREEN), total),
                        click -> confirmBuy(listing, purchases, Optional.empty())));
    }

    private void sellButtons(EconomyRuntime runtime, ListingRecord listing, long price) {
        SellLimits limits = new SellLimits(InventoryPort.of(player).count(listing.item()),
                listing.buybackBudget().orElse(Long.MAX_VALUE) / price,
                Math.max(0, runtime.config().current().market().maxListingStock() - listing.stock().orElse(0)));
        for (int i = 0; i < SELL_PRESETS.length; i++) {
            sellButton(runtime, listing, price, 19 + i, SELL_PRESETS[i], limits);
        }
        long max = limits.max();
        if (max == 0) {
            set(22, unavailable("Cannot sell any items", ShopUi.text(limits.problem(1).orElseThrow(), ChatFormatting.RED)));
            return;
        }
        sellButton(runtime, listing, price, 22, max, limits);
        button(23, ShopUi.button(Items.NAME_TAG, ShopUi.text("Sell custom amount", ChatFormatting.YELLOW),
                        ShopUi.text("Up to " + ListingText.itemCount(max), ChatFormatting.GRAY)),
                click -> promptNumber("Sell how many?", max, quantity -> confirmSell(listing, quantity, Optional.empty())));
    }

    private void sellButton(EconomyRuntime runtime, ListingRecord listing, long price, int slot, long quantity,
                            SellLimits limits) {
        String items = ListingText.itemCount(quantity);
        limits.problem(quantity).ifPresentOrElse(
                reason -> set(slot, unavailable("Cannot sell " + items, ShopUi.text(reason, ChatFormatting.RED))),
                () -> button(slot, ShopUi.button(Items.GOLD_NUGGET, ShopUi.text("Sell " + items, ChatFormatting.YELLOW),
                                ShopUi.text("You get: " + total(runtime, price, quantity), ChatFormatting.GOLD),
                                ShopUi.text(perItem(runtime, price), ChatFormatting.GRAY)),
                        click -> confirmSell(listing, quantity, Optional.empty())));
    }

    private static ItemStack unavailable(String name, Component... lore) {
        return ShopUi.button(Items.GRAY_DYE, ShopUi.text(name, ChatFormatting.GRAY), lore);
    }

    private long balance(EconomyRuntime runtime) {
        return runtime.economy().getBalance(player.getUUID());
    }

    private static String perItem(EconomyRuntime runtime, long price) {
        return ShopUi.money(runtime, price) + " per item";
    }

    private static String total(EconomyRuntime runtime, long unitPrice, long quantity) {
        try {
            return ShopUi.money(runtime, Money.multiply(unitPrice, quantity));
        } catch (ArithmeticException e) {
            return "too large";
        }
    }

    private static List<Component> details(EconomyRuntime runtime, ListingRecord listing, ShopRecord shop) {
        List<Component> details = new ArrayList<>();
        details.add(ShopUi.text("Shop: " + shop.name() + " (" + ShopUi.seller(runtime, shop) + ")", ChatFormatting.GRAY));
        details.add(ShopUi.text("Sold: " + listing.totalSold(), ChatFormatting.GRAY));
        return details;
    }

    private void confirm(String heading, ListingRecord terms, BiFunction<EconomyRuntime, ListingRecord, List<Component>> lines,
                         Consumer<ShopConfirmScreen> onConfirm) {
        new ShopConfirmScreen(player, heading, runtime -> {
            // The same revision has the same terms but can have newer stock.
            ListingRecord shown = active(runtime, listingId)
                    .filter(latest -> latest.revision() == terms.revision()).orElse(terms);
            return runtime.market().view().shop(terms.shopId())
                    .map(shop -> {
                        List<Component> details = details(runtime, shown, shop);
                        details.addAll(lines.apply(runtime, shown));
                        return ShopUi.confirmIcon(runtime, player, shown, details);
                    })
                    .orElseGet(() -> ShopUi.button(Items.BARRIER, ShopUi.text("Shop not found", ChatFormatting.RED)));
        }, onConfirm, this::show).show();
    }

    private void confirmBuy(ListingRecord terms, long purchases, Optional<String> notice) {
        confirm("Confirm purchase", terms, (runtime, listing) -> {
            ListingText text = ShopUi.listingText(runtime, listing);
            long balance = balance(runtime);
            List<Component> lines = new ArrayList<>();
            notice.ifPresent(line -> lines.add(ShopUi.text(line, ChatFormatting.RED)));
            lines.add(ShopUi.text(text.buyingLine(purchases), ChatFormatting.WHITE));
            lines.add(ShopUi.text(text.totalLine(purchases), ChatFormatting.GOLD));
            lines.add(ShopUi.text("Balance: " + ShopUi.money(runtime, balance), ChatFormatting.GRAY));
            text.unavailableLine(purchases, balance).ifPresent(line -> lines.add(ShopUi.text(line, ChatFormatting.RED)));
            return lines;
        }, screen -> purchase(screen, terms, purchases));
    }

    private void purchase(ShopConfirmScreen screen, ListingRecord terms, long purchases) {
        EconomyRuntime.current().ifPresent(runtime -> screen.submit(
                runtime.market().purchase(player.getUUID(), listingId, terms.revision(), terms.price(), terms.bundleSize(),
                        purchases, screen.requestId()),
                (current, result) -> {
                    switch (result.status()) {
                        case SUCCESS -> {
                            Purchase purchase = result.value().orElseThrow();
                            Feedback.success(current, ShopUi.text("Bought " + purchase.quantity() + "x "
                                    + terms.displayName() + " for " + ShopUi.money(runtime, purchase.totalPrice()),
                                    ChatFormatting.GREEN));
                            ShopUi.deliver(runtime, current, purchase.inboxIds());
                            if (screen.isCurrent()) {
                                showOrLeave(runtime);
                            }
                        }
                        case STALE_TERMS -> {
                            if (active(runtime, listingId).isEmpty()) {
                                Feedback.error(current, ShopUi.noLongerAvailable());
                            } else {
                                ShopUi.fail(current, result.status());
                            }
                            if (screen.isCurrent()) {
                                active(runtime, listingId)
                                        .filter(latest -> latest.item().equals(terms.item())
                                                && latest.bundleSize() == terms.bundleSize())
                                        .ifPresentOrElse(latest -> confirmBuy(latest, purchases, Optional.of(
                                                        latest.price() == terms.price()
                                                                ? "The listing changed, confirm again"
                                                                : "Price changed. "
                                                                        + ShopUi.listingText(runtime, latest).nowLine())),
                                                () -> showOrLeave(runtime));
                            }
                        }
                        case OUT_OF_STOCK, NOT_FOUND -> {
                            ShopUi.fail(current, result.status());
                            if (screen.isCurrent()) {
                                show();
                            }
                        }
                        default -> ShopUi.fail(current, result.status());
                    }
                }));
    }

    /** A closed listing has nothing left to show. */
    private void showOrLeave(EconomyRuntime runtime) {
        if (active(runtime, listingId).isPresent()) {
            show();
        } else {
            back.run();
        }
    }

    private void confirmSell(ListingRecord terms, long quantity, Optional<String> notice) {
        long price = terms.buybackUnitPrice().orElseThrow();
        confirm("Confirm sale", terms, (runtime, listing) -> {
            List<Component> lines = new ArrayList<>();
            notice.ifPresent(line -> lines.add(ShopUi.text(line, ChatFormatting.RED)));
            lines.add(ShopUi.text("Selling: " + ListingText.itemCount(quantity), ChatFormatting.WHITE));
            lines.add(ShopUi.text("Unit price: " + perItem(runtime, price), ChatFormatting.GOLD));
            lines.add(ShopUi.text("Total: " + total(runtime, price, quantity), ChatFormatting.GOLD));
            lines.add(ShopUi.text("Balance: " + ShopUi.money(runtime, balance(runtime)), ChatFormatting.GRAY));
            listing.buybackBudget().ifPresent(budget -> lines.add(ShopUi.text(
                    "Budget left: " + ShopUi.money(runtime, budget), ChatFormatting.GRAY)));
            return lines;
        }, screen -> sell(screen, terms, quantity));
    }

    private void sell(ShopConfirmScreen screen, ListingRecord terms, long quantity) {
        EconomyRuntime.current().ifPresent(runtime -> {
            InventoryPort port = InventoryPort.of(player);
            if (port.count(terms.item()) < quantity) {
                ShopUi.fail(player, MarketStatus.ITEMS_MISSING);
                return;
            }
            long price = terms.buybackUnitPrice().orElseThrow();
            screen.submit(runtime.market().sellToBuyback(port, listingId, terms.revision(), price, quantity),
                    (current, result) -> {
                        switch (result.status()) {
                            case SUCCESS -> {
                                Feedback.success(current, ShopUi.text("Sold " + quantity + "x " + terms.displayName()
                                        + " for " + ShopUi.money(runtime, result.value().orElseThrow().totalPaid()),
                                        ChatFormatting.GREEN));
                                if (screen.isCurrent()) {
                                    show();
                                }
                            }
                            case STALE_TERMS -> {
                                ShopUi.failDeposit(current, result.status());
                                if (screen.isCurrent()) {
                                    active(runtime, listingId)
                                            .filter(latest -> latest.item().equals(terms.item())
                                                    && latest.buybackUnitPrice().isPresent())
                                            .ifPresentOrElse(latest -> confirmSell(latest, quantity, Optional.of(
                                                            latest.buybackUnitPrice().getAsLong() == price
                                                                    ? "The listing changed, confirm again"
                                                                    : "Price changed to " + perItem(runtime,
                                                                            latest.buybackUnitPrice().getAsLong()))),
                                                    this::show);
                                }
                            }
                            default -> ShopUi.failDeposit(current, result.status());
                        }
                    });
        });
    }

    /** Items the player has, the budget can pay for and the stock has room for. */
    private record SellLimits(long owned, long affordable, long room) {
        long max() {
            return Math.min(owned, Math.min(affordable, room));
        }

        Optional<String> problem(long quantity) {
            if (quantity > owned) {
                return Optional.of("Unavailable: you have " + (owned == 0 ? "none" : "only " + owned));
            }
            if (quantity > affordable) {
                return Optional.of("Unavailable: the buyback budget "
                        + (affordable == 0 ? "is used up" : "covers only " + affordable));
            }
            if (quantity > room) {
                return Optional.of("Unavailable: the shop " + (room == 0 ? "is full" : "takes at most " + room));
            }
            return Optional.empty();
        }
    }
}

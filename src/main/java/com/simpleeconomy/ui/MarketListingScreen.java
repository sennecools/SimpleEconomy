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
import java.util.OptionalLong;
import java.util.UUID;

final class MarketListingScreen extends ShopView {
    private static final long[] PRESETS = {1, 16, 64};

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
        set(4, icon(runtime, listing, shop, listing.stock().orElse(1), List.of()));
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
        long available = listing.stock().orElse(Long.MAX_VALUE);
        for (int i = 0; i < PRESETS.length; i++) {
            long quantity = PRESETS[i];
            if (quantity <= available) {
                button(10 + i, ShopUi.button(Items.EMERALD, ShopUi.text("Buy " + quantity, ChatFormatting.GREEN),
                                ShopUi.text("Total: " + total(runtime, listing.unitPrice(), quantity), ChatFormatting.GOLD)),
                        click -> confirmBuy(listing, quantity, Optional.empty()));
            } else {
                set(10 + i, ShopUi.button(Items.GRAY_DYE, ShopUi.text("Not enough stock for " + quantity, ChatFormatting.GRAY)));
            }
        }
        if (available > 0) {
            long max = listing.stock().orElse(runtime.config().current().market().maxListingStock());
            button(13, ShopUi.button(Items.NAME_TAG, ShopUi.text("Buy custom amount", ChatFormatting.GREEN)),
                    click -> promptNumber("Buy how many?", max, quantity -> confirmBuy(listing, quantity, Optional.empty())));
        }
    }

    private void sellButtons(EconomyRuntime runtime, ListingRecord listing, long price) {
        long owned = InventoryPort.of(player).count(listing.item());
        long budget = listing.buybackBudget().isPresent() ? listing.buybackBudget().getAsLong() / price : Long.MAX_VALUE;
        long max = Math.min(owned, budget);
        for (int i = 0; i < PRESETS.length; i++) {
            long quantity = PRESETS[i];
            sellButton(runtime, listing, 19 + i, quantity, max);
        }
        sellButton(runtime, listing, 22, max, max);
        if (max > 0) {
            button(23, ShopUi.button(Items.NAME_TAG, ShopUi.text("Sell custom amount", ChatFormatting.YELLOW)),
                    click -> promptNumber("Sell how many?", max, quantity -> confirmSell(listing, quantity, Optional.empty())));
        }
    }

    private void sellButton(EconomyRuntime runtime, ListingRecord listing, int slot, long quantity, long max) {
        if (quantity > 0 && quantity <= max) {
            button(slot, ShopUi.button(Items.GOLD_NUGGET, ShopUi.text("Sell " + quantity, ChatFormatting.YELLOW),
                            ShopUi.text("You get: " + total(runtime, listing.buybackUnitPrice().orElseThrow(), quantity),
                                    ChatFormatting.GOLD)),
                    click -> confirmSell(listing, quantity, Optional.empty()));
        } else {
            set(slot, ShopUi.button(Items.GRAY_DYE, ShopUi.text("Cannot sell " + (quantity > 0 ? quantity : "any"),
                    ChatFormatting.GRAY)));
        }
    }

    private static String total(EconomyRuntime runtime, long unitPrice, long quantity) {
        try {
            return ShopUi.money(runtime, Money.multiply(unitPrice, quantity));
        } catch (ArithmeticException e) {
            return "too large";
        }
    }

    private ItemStack icon(EconomyRuntime runtime, ListingRecord listing, ShopRecord shop, long amount,
                           List<Component> extra) {
        List<Component> lore = new ArrayList<>();
        lore.add(ShopUi.text("Price: " + ShopUi.money(runtime, listing.unitPrice()) + " each", ChatFormatting.GOLD));
        lore.add(ShopUi.text("Stock: " + ShopUi.stock(listing), ChatFormatting.GRAY));
        listing.buybackUnitPrice().ifPresent(price ->
                lore.add(ShopUi.text("Buys at: " + ShopUi.money(runtime, price), ChatFormatting.GREEN)));
        lore.add(ShopUi.text("Shop: " + shop.name() + " (" + ShopUi.seller(runtime, shop) + ")", ChatFormatting.GRAY));
        lore.add(ShopUi.text("Sold: " + listing.totalSold(), ChatFormatting.GRAY));
        lore.addAll(extra);
        return ShopUi.item(player, listing.item(), listing.displayName(), amount, lore);
    }

    private List<Component> terms(EconomyRuntime runtime, String action, long quantity, long unitPrice,
                                  Optional<String> notice) {
        List<Component> lines = new ArrayList<>();
        notice.ifPresent(text -> lines.add(ShopUi.text(text, ChatFormatting.RED)));
        lines.add(ShopUi.text(action + ": " + quantity, ChatFormatting.WHITE));
        lines.add(ShopUi.text("Unit price: " + ShopUi.money(runtime, unitPrice), ChatFormatting.GOLD));
        lines.add(ShopUi.text("Total: " + total(runtime, unitPrice, quantity), ChatFormatting.GOLD));
        lines.add(ShopUi.text("Balance: " + ShopUi.money(runtime, runtime.economy().getBalance(player.getUUID())),
                ChatFormatting.GRAY));
        return lines;
    }

    private void confirmBuy(ListingRecord listing, long quantity, Optional<String> notice) {
        new ShopConfirmScreen(player, "Confirm purchase",
                runtime -> runtime.market().view().shop(listing.shopId())
                        .map(shop -> icon(runtime, listing, shop, quantity,
                                terms(runtime, "Buying", quantity, listing.unitPrice(), notice)))
                        .orElseGet(() -> ShopUi.button(Items.BARRIER, ShopUi.text("Shop not found", ChatFormatting.RED))),
                screen -> purchase(screen, listing, quantity),
                this::show).show();
    }

    private void purchase(ShopConfirmScreen screen, ListingRecord terms, long quantity) {
        EconomyRuntime.current().ifPresent(runtime -> screen.submit(
                runtime.market().purchase(player.getUUID(), listingId, terms.revision(), terms.unitPrice(), quantity,
                        screen.requestId()),
                (current, result) -> {
                    switch (result.status()) {
                        case SUCCESS -> {
                            Purchase purchase = result.value().orElseThrow();
                            Feedback.success(current, ShopUi.text("Bought " + purchase.quantity() + "x "
                                    + terms.displayName() + " for " + ShopUi.money(runtime, purchase.totalPrice()),
                                    ChatFormatting.GREEN));
                            ShopUi.deliver(runtime, current, purchase.inboxIds());
                            if (screen.isCurrent()) {
                                show();
                            }
                        }
                        case STALE_TERMS -> {
                            ShopUi.fail(current, result.status());
                            if (screen.isCurrent()) {
                                active(runtime, listingId).ifPresentOrElse(
                                        latest -> confirmBuy(latest, quantity, Optional.of(latest.unitPrice() == terms.unitPrice()
                                                ? "The listing changed, confirm again"
                                                : "Price changed to " + ShopUi.money(runtime, latest.unitPrice()))),
                                        this::show);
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

    private void confirmSell(ListingRecord listing, long quantity, Optional<String> notice) {
        long price = listing.buybackUnitPrice().orElseThrow();
        new ShopConfirmScreen(player, "Confirm sale",
                runtime -> runtime.market().view().shop(listing.shopId())
                        .map(shop -> {
                            List<Component> lines = terms(runtime, "Selling", quantity, price, notice);
                            OptionalLong budget = listing.buybackBudget();
                            budget.ifPresent(value -> lines.add(ShopUi.text(
                                    "Budget left: " + ShopUi.money(runtime, value), ChatFormatting.GRAY)));
                            return icon(runtime, listing, shop, quantity, lines);
                        })
                        .orElseGet(() -> ShopUi.button(Items.BARRIER, ShopUi.text("Shop not found", ChatFormatting.RED))),
                screen -> sell(screen, listing, quantity),
                this::show).show();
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
                                            .filter(latest -> latest.buybackUnitPrice().isPresent())
                                            .ifPresentOrElse(latest -> confirmSell(latest, quantity, Optional.of(
                                                            "Terms changed, unit price is now " + ShopUi.money(runtime,
                                                                    latest.buybackUnitPrice().getAsLong()))),
                                                    this::show);
                                }
                            }
                            default -> ShopUi.failDeposit(current, result.status());
                        }
                    });
        });
    }
}

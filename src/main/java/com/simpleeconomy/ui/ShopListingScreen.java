package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.config.MarketSettings;
import com.simpleeconomy.market.ListingRecord;
import com.simpleeconomy.market.ListingState;
import com.simpleeconomy.market.MarketResult;
import com.simpleeconomy.market.MarketStatus;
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
import java.util.concurrent.CompletableFuture;

final class ShopListingScreen extends ShopView {
    private static final long[] PRESETS = {1, 16, 64};

    private final UUID listingId;
    private final Runnable back;

    ShopListingScreen(ServerPlayer player, UUID listingId, Runnable back) {
        super(player);
        this.listingId = listingId;
        this.back = back;
    }

    @Override
    public Component title() {
        return ShopUi.text("Manage listing");
    }

    @Override
    public int rows() {
        return 4;
    }

    @Override
    void render(EconomyRuntime runtime) {
        backButton(27, back);
        Optional<ListingRecord> found = runtime.market().view().listing(listingId)
                .filter(listing -> listing.state() == ListingState.ACTIVE);
        boolean own = found.flatMap(listing -> runtime.market().view().shop(listing.shopId()))
                .filter(shop -> ShopUi.owns(shop, player.getUUID()))
                .isPresent();
        if (!own) {
            set(4, ShopUi.button(Items.BARRIER, ShopUi.text("No longer available", ChatFormatting.RED)));
            return;
        }
        ListingRecord listing = found.get();
        set(4, icon(runtime, listing, List.of()));
        if (pending()) {
            set(31, ShopUi.button(Items.CLOCK, ShopUi.text("Processing...", ChatFormatting.YELLOW)));
        }
        restockButtons(runtime, listing);
        withdrawButtons(runtime, listing);
        button(16, ShopUi.button(Items.SUNFLOWER, ShopUi.text("Change price", ChatFormatting.GOLD),
                        ShopUi.text("Now: " + ShopUi.money(runtime, listing.unitPrice()), ChatFormatting.GRAY)),
                click -> promptMoney(runtime, "New unit price", listing.unitPrice(),
                        runtime.config().current().market().maxUnitPrice(), price -> {
                            show();
                            run(runtime.market().changePrice(player.getUUID(), listingId, listing.revision(), price),
                                    "Price updated");
                        }));
        featureButton(runtime, listing);
        button(34, ShopUi.button(Items.TNT, ShopUi.text("Remove listing", ChatFormatting.RED),
                ShopUi.text("Remaining stock goes to /inbox", ChatFormatting.GRAY)), click -> confirmRemove(listing));
    }

    private void restockButtons(EconomyRuntime runtime, ListingRecord listing) {
        long held = InventoryPort.of(player).count(listing.item());
        long space = Math.max(0, runtime.config().current().market().maxListingStock() - listing.stock().orElse(0));
        long max = Math.min(held, space);
        for (int i = 0; i < PRESETS.length; i++) {
            restockButton(10 + i, PRESETS[i], "Restock " + PRESETS[i], max);
        }
        restockButton(13, max, "Restock all (" + max + ")", max);
        if (max > 0) {
            button(14, ShopUi.button(Items.NAME_TAG, ShopUi.text("Restock custom amount", ChatFormatting.GREEN)),
                    click -> promptNumber("Restock how many?", max, quantity -> {
                        show();
                        restock(quantity);
                    }));
        }
    }

    private void restockButton(int slot, long quantity, String label, long max) {
        if (quantity > 0 && quantity <= max) {
            button(slot, ShopUi.button(Items.LIME_DYE, ShopUi.text(label, ChatFormatting.GREEN)),
                    click -> restock(quantity));
        } else {
            set(slot, ShopUi.button(Items.GRAY_DYE, ShopUi.text(label + " unavailable", ChatFormatting.GRAY)));
        }
    }

    private void restock(long quantity) {
        EconomyRuntime.current().ifPresent(runtime ->
                submit(runtime.market().restock(InventoryPort.of(player), listingId, quantity), (current, result) -> {
                    if (result.status() == MarketStatus.SUCCESS) {
                        Feedback.success(current, ShopUi.text("Restocked " + quantity, ChatFormatting.GREEN));
                    } else {
                        ShopUi.failDeposit(current, result.status());
                    }
                }));
    }

    private void withdrawButtons(EconomyRuntime runtime, ListingRecord listing) {
        long stock = listing.stock().orElse(0);
        for (int i = 0; i < PRESETS.length; i++) {
            withdrawButton(19 + i, PRESETS[i], "Withdraw " + PRESETS[i], stock);
        }
        withdrawButton(22, stock, "Withdraw all (" + stock + ")", stock);
        if (stock > 0) {
            button(23, ShopUi.button(Items.NAME_TAG, ShopUi.text("Withdraw custom amount", ChatFormatting.YELLOW)),
                    click -> promptNumber("Withdraw how many?", stock, quantity -> {
                        show();
                        withdraw(quantity);
                    }));
        }
    }

    private void withdrawButton(int slot, long quantity, String label, long stock) {
        if (quantity > 0 && quantity <= stock) {
            button(slot, ShopUi.button(Items.ORANGE_DYE, ShopUi.text(label, ChatFormatting.YELLOW),
                    ShopUi.text("Items go to /inbox", ChatFormatting.GRAY)), click -> withdraw(quantity));
        } else {
            set(slot, ShopUi.button(Items.GRAY_DYE, ShopUi.text(label + " unavailable", ChatFormatting.GRAY)));
        }
    }

    private void withdraw(long quantity) {
        EconomyRuntime.current().ifPresent(runtime -> run(
                runtime.market().withdrawStock(player.getUUID(), listingId, quantity),
                "Moved " + quantity + " to /inbox"));
    }

    private void run(CompletableFuture<MarketResult<ListingRecord>> operation, String success) {
        submit(operation, (current, result) -> {
            if (result.status() == MarketStatus.SUCCESS) {
                Feedback.success(current, ShopUi.text(success, ChatFormatting.GREEN));
            } else {
                ShopUi.fail(current, result.status());
            }
        });
    }

    private ItemStack icon(EconomyRuntime runtime, ListingRecord listing, List<Component> extra) {
        List<Component> lore = new ArrayList<>();
        lore.add(ShopUi.text("Price: " + ShopUi.money(runtime, listing.unitPrice()) + " each", ChatFormatting.GOLD));
        lore.add(ShopUi.text("Stock: " + ShopUi.stock(listing), ChatFormatting.GRAY));
        lore.add(ShopUi.text("Sold: " + listing.totalSold(), ChatFormatting.GRAY));
        if (ShopUi.featured(runtime, listing)) {
            lore.add(ShopUi.text("Featured until " + ShopUi.date(listing.featuredUntil().getAsLong()),
                    ChatFormatting.LIGHT_PURPLE));
        }
        lore.addAll(extra);
        return ShopUi.item(player, listing.item(), listing.displayName(), listing.stock().orElse(1), lore);
    }

    private void featureButton(EconomyRuntime runtime, ListingRecord listing) {
        if (ShopUi.featured(runtime, listing)) {
            set(25, ShopUi.button(Items.NETHER_STAR, ShopUi.text("Already featured", ChatFormatting.LIGHT_PURPLE),
                    ShopUi.text("Until " + ShopUi.date(listing.featuredUntil().getAsLong()), ChatFormatting.GRAY)));
            return;
        }
        MarketSettings settings = runtime.config().current().market();
        button(25, ShopUi.button(Items.FIREWORK_STAR, ShopUi.text("Feature listing", ChatFormatting.LIGHT_PURPLE),
                ShopUi.text("Price: " + ShopUi.money(runtime, settings.featuredPrice()), ChatFormatting.GOLD),
                ShopUi.text("Lasts " + duration(settings.featuredDurationSeconds()), ChatFormatting.GRAY)),
                click -> confirmFeature(listing));
    }

    private static String duration(long seconds) {
        if (seconds >= 3600) {
            return seconds / 3600 + "h " + seconds % 3600 / 60 + "m";
        }
        return seconds / 60 + "m " + seconds % 60 + "s";
    }

    private void confirmFeature(ListingRecord listing) {
        new ShopConfirmScreen(player, "Feature listing?", runtime -> {
            MarketSettings settings = runtime.config().current().market();
            return icon(runtime, listing, List.of(
                    ShopUi.text("Feature for " + duration(settings.featuredDurationSeconds()), ChatFormatting.LIGHT_PURPLE),
                    ShopUi.text("Cost: " + ShopUi.money(runtime, settings.featuredPrice()), ChatFormatting.GOLD),
                    ShopUi.text("Balance: " + ShopUi.money(runtime,
                            runtime.economy().getBalance(player.getUUID())), ChatFormatting.GRAY)));
        }, screen -> EconomyRuntime.current().ifPresent(runtime -> screen.submit(
                runtime.market().feature(player.getUUID(), listingId, screen.requestId()),
                (current, result) -> {
                    if (result.status() != MarketStatus.SUCCESS) {
                        ShopUi.fail(current, result.status());
                        return;
                    }
                    Feedback.success(current, ShopUi.text("Listing featured", ChatFormatting.GREEN));
                    if (screen.isCurrent()) {
                        show();
                    }
                })), this::show).show();
    }

    private void confirmRemove(ListingRecord listing) {
        new ShopConfirmScreen(player, "Remove listing?",
                runtime -> icon(runtime, listing, List.of(
                        ShopUi.text("Remaining stock goes to /inbox", ChatFormatting.RED))),
                screen -> EconomyRuntime.current().ifPresent(runtime -> screen.submit(
                        runtime.market().removeListing(player.getUUID(), listingId, listing.revision()),
                        (current, result) -> {
                            if (result.status() == MarketStatus.SUCCESS) {
                                Feedback.success(current, ShopUi.text("Listing removed", ChatFormatting.GREEN));
                                if (screen.isCurrent()) {
                                    back.run();
                                }
                            } else {
                                ShopUi.fail(current, result.status());
                                if (screen.isCurrent()) {
                                    show();
                                }
                            }
                        })),
                this::show).show();
    }
}

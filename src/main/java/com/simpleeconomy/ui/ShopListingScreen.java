package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.config.MarketSettings;
import com.simpleeconomy.market.ListingRecord;
import com.simpleeconomy.market.ListingState;
import com.simpleeconomy.market.MarketStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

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

    private Optional<ListingRecord> active(EconomyRuntime runtime) {
        return runtime.market().view().listing(listingId).filter(listing -> listing.state() == ListingState.ACTIVE);
    }

    @Override
    void render(EconomyRuntime runtime) {
        backButton(27, back);
        Optional<ListingRecord> found = active(runtime);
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
        if (!runtime.market().isOneOff(listing)) {
            restockButtons(runtime, listing);
        }
        withdrawButtons(runtime, listing);
        termsButtons(runtime, listing);
        featureButton(runtime, listing);
        button(34, ShopUi.button(Items.TNT, ShopUi.text("Remove listing", ChatFormatting.RED),
                ShopUi.text("Remaining stock goes to /inbox", ChatFormatting.GRAY)), click -> confirmRemove(listing));
    }

    private void termsButtons(EconomyRuntime runtime, ListingRecord listing) {
        MarketSettings settings = runtime.config().current().market();
        ListingText text = ShopUi.listingText(runtime, listing);
        Component now = ShopUi.text(text.nowLine(), ChatFormatting.GRAY);
        button(16, ShopUi.button(Items.SUNFLOWER, ShopUi.text("Change price", ChatFormatting.GOLD), now),
                click -> promptMoney(runtime, text.pricePrompt(), listing.price(), settings.maxUnitPrice(),
                        price -> changeTerms(listing, price, listing.bundleSize())));
        if (runtime.market().isOneOff(listing)) {
            return;
        }
        button(18, ShopUi.button(Items.HOPPER, ShopUi.text(text.bundleLabel(), ChatFormatting.GOLD), now),
                click -> promptNumber(text.bundlePrompt(), listing.bundleSize(), settings.maxListingStock(),
                        bundleSize -> changeTerms(listing, listing.price(), bundleSize)));
    }

    private void changeTerms(ListingRecord seen, long price, long bundleSize) {
        show();
        EconomyRuntime.current().ifPresent(runtime -> submit(
                runtime.market().changeTerms(player.getUUID(), listingId, seen.revision(), price, bundleSize),
                (current, result) -> {
                    if (result.status() == MarketStatus.SUCCESS) {
                        ListingText saved = ShopUi.listingText(runtime, result.value().orElseThrow());
                        Feedback.success(current, ShopUi.text(saved.offerSentence(), ChatFormatting.GREEN));
                        saved.restLine().ifPresent(line ->
                                Feedback.info(current, ShopUi.text(line, ChatFormatting.YELLOW)));
                        return;
                    }
                    ShopUi.fail(current, result.status());
                    if (result.status() == MarketStatus.STALE_TERMS) {
                        active(runtime).ifPresent(latest -> Feedback.info(current,
                                ShopUi.text(ShopUi.listingText(runtime, latest).nowLine(), ChatFormatting.YELLOW)));
                    }
                }));
    }

    private void restockButtons(EconomyRuntime runtime, ListingRecord listing) {
        long held = InventoryPort.of(player).count(listing.item());
        long space = Math.max(0, runtime.config().current().market().maxListingStock() - listing.stock().orElse(0));
        long max = Math.min(held, space);
        for (int i = 0; i < PRESETS.length; i++) {
            restockButton(10 + i, PRESETS[i], "Restock " + ListingText.itemCount(PRESETS[i]), held, space);
        }
        if (max == 0) {
            restockButton(13, 1, "Restock all", held, space);
            return;
        }
        restockButton(13, max, "Restock all (" + max + ")", held, space);
        button(14, ShopUi.button(Items.NAME_TAG, ShopUi.text("Restock custom amount", ChatFormatting.GREEN),
                        ShopUi.text("Up to " + ListingText.itemCount(max), ChatFormatting.GRAY)),
                click -> promptNumber("Restock how many?", max, quantity -> {
                    show();
                    restock(quantity);
                }));
    }

    private void restockButton(int slot, long quantity, String label, long held, long space) {
        if (quantity > held) {
            set(slot, unavailable(label, "you have " + (held == 0 ? "none" : "only " + held)));
        } else if (quantity > space) {
            set(slot, unavailable(label, space == 0 ? "the listing is full" : "room for only " + space + " more"));
        } else {
            button(slot, ShopUi.button(Items.LIME_DYE, ShopUi.text(label, ChatFormatting.GREEN)),
                    click -> restock(quantity));
        }
    }

    private static ItemStack unavailable(String label, String reason) {
        return ShopUi.button(Items.GRAY_DYE, ShopUi.text(label, ChatFormatting.GRAY),
                ShopUi.text("Unavailable: " + reason, ChatFormatting.RED));
    }

    private void restock(long quantity) {
        EconomyRuntime.current().ifPresent(runtime ->
                submit(runtime.market().restock(InventoryPort.of(player), listingId, quantity), (current, result) -> {
                    if (result.status() == MarketStatus.SUCCESS) {
                        Feedback.success(current, ShopUi.text("Restocked " + ListingText.itemCount(quantity),
                                ChatFormatting.GREEN));
                    } else {
                        ShopUi.failDeposit(current, result.status());
                    }
                }));
    }

    private void withdrawButtons(EconomyRuntime runtime, ListingRecord listing) {
        long stock = listing.stock().orElse(0);
        if (runtime.market().isOneOff(listing)) {
            withdrawButton(19, 1, "Withdraw " + ListingText.itemCount(1), stock);
            return;
        }
        for (int i = 0; i < PRESETS.length; i++) {
            withdrawButton(19 + i, PRESETS[i], "Withdraw " + ListingText.itemCount(PRESETS[i]), stock);
        }
        if (stock == 0) {
            withdrawButton(22, 1, "Withdraw all", stock);
            return;
        }
        withdrawButton(22, stock, "Withdraw all (" + stock + ")", stock);
        button(23, ShopUi.button(Items.NAME_TAG, ShopUi.text("Withdraw custom amount", ChatFormatting.YELLOW),
                        ShopUi.text("Up to " + ListingText.itemCount(stock), ChatFormatting.GRAY)),
                click -> promptNumber("Withdraw how many?", stock, quantity -> {
                    show();
                    withdraw(quantity);
                }));
    }

    private void withdrawButton(int slot, long quantity, String label, long stock) {
        if (quantity > stock) {
            set(slot, unavailable(label, (stock == 0 ? "none" : "only " + stock) + " in stock"));
        } else {
            button(slot, ShopUi.button(Items.ORANGE_DYE, ShopUi.text(label, ChatFormatting.YELLOW),
                    ShopUi.text("Items go to /inbox", ChatFormatting.GRAY)), click -> withdraw(quantity));
        }
    }

    private void withdraw(long quantity) {
        EconomyRuntime.current().ifPresent(runtime ->
                submit(runtime.market().withdrawStock(player.getUUID(), listingId, quantity), (current, result) -> {
                    if (result.status() == MarketStatus.SUCCESS) {
                        Feedback.success(current, ShopUi.text("Moved " + ListingText.itemCount(quantity) + " to /inbox",
                                ChatFormatting.GREEN));
                        if (isCurrent() && active(runtime).isEmpty()) {
                            back.run();
                        }
                    } else {
                        ShopUi.fail(current, result.status());
                    }
                }));
    }

    private ItemStack icon(EconomyRuntime runtime, ListingRecord listing, List<Component> extra) {
        List<Component> details = new ArrayList<>();
        details.add(ShopUi.text("Sold: " + listing.totalSold(), ChatFormatting.GRAY));
        if (ShopUi.featured(runtime, listing)) {
            details.add(ShopUi.text("Featured until " + ShopUi.date(listing.featuredUntil().getAsLong()),
                    ChatFormatting.LIGHT_PURPLE));
        }
        details.addAll(extra);
        return ShopUi.listingIcon(runtime, player, listing, details);
    }

    private ItemStack confirmIcon(EconomyRuntime runtime, ListingRecord seen, List<Component> extra) {
        // The same revision has the same terms but can have newer stock.
        ListingRecord shown = active(runtime).filter(latest -> latest.revision() == seen.revision()).orElse(seen);
        return icon(runtime, shown, extra);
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
            return confirmIcon(runtime, listing, List.of(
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
                runtime -> confirmIcon(runtime, listing, List.of(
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

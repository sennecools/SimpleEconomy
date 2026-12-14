package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.config.MarketSettings;
import com.simpleeconomy.market.ListingRecord;
import com.simpleeconomy.market.MarketStatus;
import com.simpleeconomy.market.ShopRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

public final class ShopManageScreen extends ShopView {
    private static final int PAGE_SIZE = 36;

    private int page;

    private ShopManageScreen(ServerPlayer player) {
        super(player);
    }

    public static void open(ServerPlayer player) {
        new ShopManageScreen(player).show();
    }

    @Override
    public Component title() {
        return ShopUi.text("My shop");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    void render(EconomyRuntime runtime) {
        button(52, ShopUi.button(Items.COMPASS, ShopUi.text("Marketplace", ChatFormatting.YELLOW)),
                click -> MarketScreen.open(player));
        button(51, ShopUi.button(Items.ENDER_CHEST, ShopUi.text("Inbox", ChatFormatting.AQUA)),
                click -> InboxScreen.open(player));
        Optional<ShopRecord> shop = runtime.market().view().shopOf(player.getUUID());
        if (shop.isEmpty()) {
            openButton(runtime);
        } else {
            renderShop(runtime, shop.get());
        }
    }

    private void openButton(EconomyRuntime runtime) {
        if (pending()) {
            set(22, ShopUi.button(Items.CLOCK, ShopUi.text("Processing...", ChatFormatting.YELLOW)));
            return;
        }
        int maxLength = runtime.config().current().market().maxShopNameLength();
        String suggestion = player.getGameProfile().getName() + "'s Shop";
        button(22, ShopUi.button(Items.EMERALD_BLOCK, ShopUi.text("Open your shop", ChatFormatting.GREEN)),
                click -> promptText("Shop name", suggestion.substring(0, Math.min(suggestion.length(), maxLength)),
                        maxLength, name -> {
                            show();
                            submit(runtime.market().openShop(player.getUUID(), name), (current, result) -> {
                                if (result.status() != MarketStatus.SUCCESS) {
                                    ShopUi.fail(current, result.status());
                                }
                            });
                        }));
    }

    private void renderShop(EconomyRuntime runtime, ShopRecord shop) {
        MarketSettings settings = runtime.config().current().market();
        List<ListingRecord> listings = new ArrayList<>(runtime.market().view().listingsOf(shop.shopId()));
        listings.sort(Comparator.comparingLong(ListingRecord::createdAt));
        int capacity = settings.baseSlots() + shop.extraSlots();
        int shown = Math.max(capacity, listings.size());
        int pages = pageCount(shown, PAGE_SIZE);
        page = Math.min(page, pages - 1);
        int first = page * PAGE_SIZE;
        for (int slot = 0; slot < PAGE_SIZE && first + slot < shown; slot++) {
            int index = first + slot;
            if (index < listings.size()) {
                ListingRecord listing = listings.get(index);
                button(slot, icon(runtime, listing),
                        click -> new ShopListingScreen(player, listing.listingId(), this::show).show());
            } else {
                button(slot, ShopUi.button(Items.LIGHT_GRAY_STAINED_GLASS_PANE,
                                ShopUi.text("Empty slot", ChatFormatting.GRAY),
                                ShopUi.text("Click to sell an item", ChatFormatting.YELLOW)),
                        click -> sell());
            }
        }
        set(40, ShopUi.button(Items.OAK_SIGN, ShopUi.text(shop.name(), ChatFormatting.GOLD),
                ShopUi.text("Slots used: " + listings.size() + "/" + capacity, ChatFormatting.GRAY),
                ShopUi.text("Balance: " + ShopUi.money(runtime, runtime.economy().getBalance(player.getUUID())),
                        ChatFormatting.GRAY)));
        if (listings.size() < capacity) {
            button(46, ShopUi.button(Items.EMERALD, ShopUi.text("Sell an item", ChatFormatting.GREEN)), click -> sell());
        } else {
            set(46, ShopUi.button(Items.GRAY_DYE, ShopUi.text("All slots are in use", ChatFormatting.GRAY)));
        }
        button(47, ShopUi.button(Items.NAME_TAG, ShopUi.text("Rename shop", ChatFormatting.AQUA)),
                click -> promptText("Shop name", shop.name(), settings.maxShopNameLength(), name -> {
                    show();
                    submit(runtime.market().renameShop(player.getUUID(), name), (current, result) -> {
                        if (result.status() != MarketStatus.SUCCESS) {
                            ShopUi.fail(current, result.status());
                        }
                    });
                }));
        if (shop.extraSlots() < settings.maxExtraSlots()) {
            button(48, ShopUi.button(Items.CHEST, ShopUi.text("Buy an extra slot", ChatFormatting.AQUA),
                            ShopUi.text("Price: " + ShopUi.money(runtime, settings.extraSlotPrice()), ChatFormatting.GOLD)),
                    click -> confirmSlot());
        } else {
            set(48, ShopUi.button(Items.GRAY_DYE, ShopUi.text("Maximum slots reached", ChatFormatting.GRAY)));
        }
        button(50, ShopUi.button(Items.SPYGLASS, ShopUi.text("View as customer", ChatFormatting.AQUA)),
                click -> MarketScreen.openShop(player, shop.shopId()));
        pager(45, 53, page, pages, target -> page = target);
    }

    private ItemStack icon(EconomyRuntime runtime, ListingRecord listing) {
        List<Component> lore = new ArrayList<>();
        lore.add(ShopUi.text("Price: " + ShopUi.money(runtime, listing.unitPrice()) + " each", ChatFormatting.GOLD));
        boolean empty = listing.stock().isPresent() && listing.stock().getAsLong() == 0;
        lore.add(ShopUi.text("Stock: " + ShopUi.stock(listing), empty ? ChatFormatting.RED : ChatFormatting.GRAY));
        lore.add(ShopUi.text("Sold: " + listing.totalSold(), ChatFormatting.GRAY));
        if (ShopUi.featured(runtime, listing)) {
            lore.add(ShopUi.text("Featured", ChatFormatting.LIGHT_PURPLE));
        }
        lore.add(ShopUi.text("Click to manage", ChatFormatting.YELLOW));
        return ShopUi.item(player, listing.item(), listing.displayName(), listing.stock().orElse(1), lore);
    }

    private void sell() {
        new ShopSellScreen(player, this::show).show();
    }

    private void confirmSlot() {
        new ShopConfirmScreen(player, "Buy a slot?",
                runtime -> ShopUi.button(Items.CHEST, ShopUi.text("Extra shop slot", ChatFormatting.AQUA),
                        ShopUi.text("Price: " + ShopUi.money(runtime,
                                runtime.config().current().market().extraSlotPrice()), ChatFormatting.GOLD),
                        ShopUi.text("Balance: " + ShopUi.money(runtime,
                                runtime.economy().getBalance(player.getUUID())), ChatFormatting.GRAY)),
                screen -> EconomyRuntime.current().ifPresent(runtime -> screen.submit(
                        runtime.market().buyExtraSlot(player.getUUID(), screen.requestId()),
                        (current, result) -> {
                            if (result.status() != MarketStatus.SUCCESS) {
                                ShopUi.fail(current, result.status());
                                return;
                            }
                            Feedback.success(current, ShopUi.text("Bought an extra shop slot", ChatFormatting.GREEN));
                            if (screen.isCurrent()) {
                                show();
                            }
                        })),
                this::show).show();
    }
}

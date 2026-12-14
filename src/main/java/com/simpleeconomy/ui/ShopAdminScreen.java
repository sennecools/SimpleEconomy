package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.market.ListingRecord;
import com.simpleeconomy.market.MarketStatus;
import com.simpleeconomy.market.ShopKind;
import com.simpleeconomy.market.ShopRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class ShopAdminScreen extends ShopView {
    private static final int PAGE_SIZE = 45;

    private final Optional<UUID> shopId;
    private final Runnable back;
    private int page;

    ShopAdminScreen(ServerPlayer player, Runnable back) {
        this(player, Optional.empty(), back);
    }

    private ShopAdminScreen(ServerPlayer player, Optional<UUID> shopId, Runnable back) {
        super(player);
        this.shopId = shopId;
        this.back = back;
    }

    @Override
    PermissionNode<Boolean> permission() {
        return Permissions.ADMIN_SHOP;
    }

    @Override
    public Component title() {
        return ShopUi.text(shopId.isPresent() ? "Admin shop" : "Admin shops");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    void render(EconomyRuntime runtime) {
        backButton(49, back);
        if (shopId.isPresent()) {
            renderListings(runtime, shopId.get());
        } else {
            renderShops(runtime);
        }
    }

    private void renderShops(EconomyRuntime runtime) {
        List<ShopRecord> shops = new ArrayList<>(runtime.market().view().shops());
        shops.removeIf(shop -> shop.kind() != ShopKind.ADMIN);
        shops.sort(Comparator.comparing(ShopRecord::name, String.CASE_INSENSITIVE_ORDER));
        int pages = pageCount(shops.size(), PAGE_SIZE);
        page = Math.min(page, pages - 1);
        List<ShopRecord> visible = pageOf(shops, page, PAGE_SIZE);
        for (int slot = 0; slot < visible.size(); slot++) {
            ShopRecord shop = visible.get(slot);
            button(slot, ShopUi.button(Items.NETHER_STAR, ShopUi.text(shop.name(), ChatFormatting.LIGHT_PURPLE),
                    ShopUi.text("Listings: " + runtime.market().view().listingsOf(shop.shopId()).size(),
                            ChatFormatting.GRAY),
                    ShopUi.text("Click to manage", ChatFormatting.YELLOW)), click -> openShop(shop.shopId()));
        }
        if (pending()) {
            set(51, ShopUi.button(Items.CLOCK, ShopUi.text("Processing...", ChatFormatting.YELLOW)));
        } else {
            button(51, ShopUi.button(Items.EMERALD_BLOCK, ShopUi.text("Create admin shop", ChatFormatting.GREEN)),
                    click -> promptText("Admin shop name", "Server Shop",
                            runtime.config().current().market().maxShopNameLength(), name -> create(runtime, name)));
        }
        pager(45, 53, page, pages, target -> page = target);
    }

    private void create(EconomyRuntime runtime, String name) {
        show();
        if (!ready()) {
            return;
        }
        submit(runtime.market().createAdminShop(player.getUUID(), name), (current, result) -> {
            if (result.status() != MarketStatus.SUCCESS) {
                ShopUi.fail(current, result.status());
                return;
            }
            if (isCurrent()) {
                openShop(result.value().orElseThrow().shopId());
            }
        });
    }

    private void openShop(UUID id) {
        new ShopAdminScreen(player, Optional.of(id), this::show).show();
    }

    private void renderListings(EconomyRuntime runtime, UUID id) {
        List<ListingRecord> listings = new ArrayList<>(runtime.market().view().listingsOf(id));
        listings.sort(Comparator.comparingLong(ListingRecord::createdAt));
        int pages = pageCount(listings.size(), PAGE_SIZE);
        page = Math.min(page, pages - 1);
        List<ListingRecord> visible = pageOf(listings, page, PAGE_SIZE);
        for (int slot = 0; slot < visible.size(); slot++) {
            ListingRecord listing = visible.get(slot);
            List<Component> lore = new ArrayList<>();
            lore.add(ShopUi.text("Price: " + ShopUi.money(runtime, listing.unitPrice()), ChatFormatting.GOLD));
            lore.add(ShopUi.text("Stock: " + ShopUi.stock(listing), ChatFormatting.GRAY));
            listing.buybackUnitPrice().ifPresent(price ->
                    lore.add(ShopUi.text("Buys at: " + ShopUi.money(runtime, price), ChatFormatting.GREEN)));
            lore.add(ShopUi.text("Click to edit", ChatFormatting.YELLOW));
            button(slot, ShopUi.item(player, listing.item(), listing.displayName(), listing.stock().orElse(1), lore),
                    click -> ShopAdminListingScreen.edit(player, listing, this::show));
        }
        button(47, ShopUi.button(Items.EMERALD, ShopUi.text("Add listing", ChatFormatting.GREEN)),
                click -> ShopAdminListingScreen.create(player, id, this::show));
        button(51, ShopUi.button(Items.SPYGLASS, ShopUi.text("View as customer", ChatFormatting.AQUA)),
                click -> MarketScreen.openShop(player, id));
        pager(45, 53, page, pages, target -> page = target);
    }
}

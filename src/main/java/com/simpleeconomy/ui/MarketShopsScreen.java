package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.market.MarketStatus;
import com.simpleeconomy.market.MarketView;
import com.simpleeconomy.market.ShopKind;
import com.simpleeconomy.market.ShopRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class MarketShopsScreen extends ShopView {
    private static final int PAGE_SIZE = 45;

    private final Runnable back;
    private int page;

    MarketShopsScreen(ServerPlayer player, Runnable back) {
        super(player);
        this.back = back;
    }

    @Override
    public Component title() {
        return ShopUi.text("Shops");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    void render(EconomyRuntime runtime) {
        MarketView view = runtime.market().view();
        Set<UUID> favorites = view.favorites(player.getUUID());
        List<ShopRecord> shops = new ArrayList<>(view.shops());
        shops.sort(Comparator.<ShopRecord, Boolean>comparing(shop -> !favorites.contains(shop.shopId()))
                .thenComparing(shop -> shop.kind() != ShopKind.ADMIN)
                .thenComparing(ShopRecord::name, String.CASE_INSENSITIVE_ORDER));
        int pages = pageCount(shops.size(), PAGE_SIZE);
        page = Math.min(page, pages - 1);
        List<ShopRecord> visible = pageOf(shops, page, PAGE_SIZE);
        for (int slot = 0; slot < visible.size(); slot++) {
            ShopRecord shop = visible.get(slot);
            boolean favorite = favorites.contains(shop.shopId());
            button(slot, icon(runtime, view, shop, favorite), click -> {
                if (click.kind() == ClickKind.RIGHT) {
                    submit(runtime.market().setFavorite(player.getUUID(), shop.shopId(), !favorite), (current, result) -> {
                        if (result.status() != MarketStatus.SUCCESS) {
                            ShopUi.fail(current, result.status());
                        }
                    });
                } else {
                    MarketScreen.openShop(player, shop.shopId());
                }
            });
        }
        if (shops.isEmpty()) {
            set(22, ShopUi.button(Items.BARRIER, ShopUi.text("No shops yet", ChatFormatting.RED)));
        }
        backButton(49, back);
        pager(45, 53, page, pages, target -> page = target);
    }

    private ItemStack icon(EconomyRuntime runtime, MarketView view, ShopRecord shop, boolean favorite) {
        Component name = ShopUi.text(shop.name(), favorite ? ChatFormatting.GOLD : ChatFormatting.WHITE);
        List<Component> lore = new ArrayList<>();
        lore.add(ShopUi.text("Owner: " + ShopUi.seller(runtime, shop), ChatFormatting.GRAY));
        lore.add(ShopUi.text("Listings: " + view.listingsOf(shop.shopId()).size(), ChatFormatting.GRAY));
        if (!shop.description().isEmpty()) {
            lore.add(ShopUi.text(shop.description(), ChatFormatting.DARK_GRAY));
        }
        lore.add(ShopUi.text("Left click to open", ChatFormatting.YELLOW));
        lore.add(ShopUi.text(favorite ? "Right click to unfavorite" : "Right click to favorite", ChatFormatting.YELLOW));
        return shop.owner()
                .map(owner -> Icons.head(owner, ShopUi.playerName(runtime, owner), name, lore))
                .orElseGet(() -> Icons.button(Items.NETHER_STAR, name, lore));
    }
}

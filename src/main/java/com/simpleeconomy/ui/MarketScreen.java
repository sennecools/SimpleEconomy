package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.market.ListingRecord;
import com.simpleeconomy.market.MarketCategory;
import com.simpleeconomy.market.MarketQuery;
import com.simpleeconomy.market.MarketSort;
import com.simpleeconomy.market.MarketStatus;
import com.simpleeconomy.market.MarketView;
import com.simpleeconomy.market.Page;
import com.simpleeconomy.market.ShopRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

public final class MarketScreen extends ShopView {
    private static final int PAGE_SIZE = 36;

    private final Optional<UUID> shopId;
    private final String heading;
    private Optional<MarketCategory> category = Optional.empty();
    private String search = "";
    private MarketSort sort = MarketSort.NEWEST;
    private boolean favoritesOnly;
    private boolean featuredOnly;
    private int page;

    private MarketScreen(ServerPlayer player, Optional<UUID> shopId, String heading) {
        super(player);
        this.shopId = shopId;
        this.heading = heading;
    }

    public static void open(ServerPlayer player) {
        new MarketScreen(player, Optional.empty(), "Marketplace").show();
    }

    public static void openShop(ServerPlayer player, UUID shopId) {
        Optional<EconomyRuntime> runtime = EconomyRuntime.current();
        if (runtime.isEmpty()) {
            Feedback.error(player, ShopUi.text("Economy unavailable.", ChatFormatting.RED));
            return;
        }
        Optional<ShopRecord> shop = runtime.get().market().view().shop(shopId);
        if (shop.isEmpty()) {
            Feedback.error(player, ShopUi.text("That shop does not exist.", ChatFormatting.RED));
            return;
        }
        new MarketScreen(player, Optional.of(shopId), shop.get().name()).show();
    }

    @Override
    public Component title() {
        return ShopUi.text(heading);
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    void render(EconomyRuntime runtime) {
        MarketView view = runtime.market().view();
        Page<ListingRecord> result = listings(runtime, view);
        page = result.page();
        for (int slot = 0; slot < result.items().size() && slot < PAGE_SIZE; slot++) {
            ListingRecord listing = result.items().get(slot);
            button(slot, icon(runtime, view, listing), click -> openListing(listing.listingId()));
        }
        if (result.items().isEmpty()) {
            set(13, ShopUi.button(Items.BARRIER, ShopUi.text("No listings found", ChatFormatting.RED)));
        }
        toolbar(runtime, view);
        pager(45, 53, page, result.pageCount(), target -> page = target);
    }

    private void toolbar(EconomyRuntime runtime, MarketView view) {
        button(36, ShopUi.button(Items.PLAYER_HEAD, ShopUi.text("Browse shops", ChatFormatting.AQUA)),
                click -> new MarketShopsScreen(player, this::show).show());
        button(37, ShopUi.button(Items.BOOKSHELF, ShopUi.text("Categories", ChatFormatting.AQUA),
                        ShopUi.text("Current: " + category.map(ShopUi::pretty).orElse("All"), ChatFormatting.GRAY)),
                click -> new MarketCategoryScreen(player, chosen -> {
                    category = chosen;
                    page = 0;
                    show();
                }, this::show).show());
        button(38, ShopUi.button(Items.HOPPER, ShopUi.text("Sort: " + ShopUi.pretty(sort), ChatFormatting.AQUA),
                        ShopUi.text("Left: next, right: previous", ChatFormatting.GRAY)),
                click -> {
                    MarketSort[] sorts = MarketSort.values();
                    int step = click.kind() == ClickKind.RIGHT ? sorts.length - 1 : 1;
                    sort = sorts[(sort.ordinal() + step) % sorts.length];
                    page = 0;
                    refresh();
                });
        button(39, ShopUi.button(Items.OAK_SIGN, ShopUi.text("Search", ChatFormatting.AQUA),
                        ShopUi.text(search.isEmpty() ? "No search" : "Searching: " + search, ChatFormatting.GRAY),
                        ShopUi.text("Right click to clear", ChatFormatting.GRAY)),
                click -> {
                    if (click.kind() == ClickKind.RIGHT) {
                        search = "";
                        page = 0;
                        refresh();
                    } else {
                        promptSearch(search, text -> {
                            search = text;
                            page = 0;
                            show();
                        });
                    }
                });
        button(40, ShopUi.button(favoritesOnly ? Items.GOLDEN_APPLE : Items.APPLE,
                        ShopUi.text("Favorites only: " + (favoritesOnly ? "on" : "off"), ChatFormatting.GOLD)),
                click -> {
                    favoritesOnly = !favoritesOnly;
                    page = 0;
                    refresh();
                });
        button(41, ShopUi.button(featuredOnly ? Items.NETHER_STAR : Items.FIREWORK_STAR,
                        ShopUi.text("Featured only: " + (featuredOnly ? "on" : "off"), ChatFormatting.GOLD)),
                click -> {
                    featuredOnly = !featuredOnly;
                    page = 0;
                    refresh();
                });
        button(42, ShopUi.button(Items.WRITABLE_BOOK, ShopUi.text("Buy orders", ChatFormatting.AQUA)),
                click -> new MarketOrdersScreen(player, this::show).show());
        if (Permissions.check(player, Permissions.ADMIN_SHOP)) {
            button(43, ShopUi.button(Items.COMMAND_BLOCK, ShopUi.text("Admin shops", ChatFormatting.LIGHT_PURPLE)),
                    click -> new ShopAdminScreen(player, this::show).show());
        }
        shopId.ifPresent(id -> favoriteButton(view, id));

        if (shopId.isPresent()) {
            backButton(46, () -> open(player));
        } else {
            button(46, ShopUi.button(Items.COMPASS, ShopUi.text("Main menu", ChatFormatting.YELLOW)),
                    click -> HubScreen.open(player));
        }
        button(47, ShopUi.button(Items.ENDER_CHEST, ShopUi.text("Inbox", ChatFormatting.AQUA)),
                click -> InboxScreen.open(player));
        set(49, ShopUi.button(Items.SUNFLOWER, ShopUi.text("Balance: "
                + ShopUi.money(runtime, runtime.economy().getBalance(player.getUUID())), ChatFormatting.GOLD)));
        button(51, ShopUi.button(Items.CHEST, ShopUi.text("My shop", ChatFormatting.GREEN)),
                click -> ShopManageScreen.open(player));
    }

    private void favoriteButton(MarketView view, UUID id) {
        boolean favorite = view.favorites(player.getUUID()).contains(id);
        button(44, ShopUi.button(favorite ? Items.GOLD_INGOT : Items.IRON_INGOT,
                        ShopUi.text(favorite ? "Remove from favorites" : "Add to favorites", ChatFormatting.GOLD)),
                click -> EconomyRuntime.current().ifPresent(runtime ->
                        submit(runtime.market().setFavorite(player.getUUID(), id, !favorite), (current, result) -> {
                            if (result.status() != MarketStatus.SUCCESS) {
                                ShopUi.fail(current, result.status());
                            }
                        })));
    }

    private Page<ListingRecord> listings(EconomyRuntime runtime, MarketView view) {
        if (!featuredOnly) {
            return view.search(new MarketQuery(player.getUUID(), category, search, sort, shopId, favoritesOnly,
                    page, PAGE_SIZE));
        }
        String needle = search.toLowerCase(Locale.ROOT);
        List<ListingRecord> matches = new ArrayList<>(view.featured(runtime.clock().millis()));
        matches.removeIf(listing -> category.filter(c -> c != listing.category()).isPresent()
                || shopId.filter(id -> !id.equals(listing.shopId())).isPresent()
                || favoritesOnly && !view.favorites(player.getUUID()).contains(listing.shopId())
                || !listing.displayName().toLowerCase(Locale.ROOT).contains(needle)
                && !listing.item().itemId().toLowerCase(Locale.ROOT).contains(needle));
        int pages = pageCount(matches.size(), PAGE_SIZE);
        int clamped = Math.max(0, Math.min(page, pages - 1));
        return new Page<>(pageOf(matches, clamped, PAGE_SIZE), clamped, pages);
    }

    private ItemStack icon(EconomyRuntime runtime, MarketView view, ListingRecord listing) {
        List<Component> lore = new ArrayList<>();
        lore.add(ShopUi.text("Price: " + ShopUi.money(runtime, listing.unitPrice()) + " each", ChatFormatting.GOLD));
        boolean empty = listing.stock().isPresent() && listing.stock().getAsLong() == 0;
        lore.add(ShopUi.text("Stock: " + ShopUi.stock(listing), empty ? ChatFormatting.RED : ChatFormatting.GRAY));
        listing.buybackUnitPrice().ifPresent(price ->
                lore.add(ShopUi.text("Buys at: " + ShopUi.money(runtime, price), ChatFormatting.GREEN)));
        view.shop(listing.shopId()).ifPresent(shop -> lore.add(ShopUi.text(
                "Shop: " + shop.name() + " (" + ShopUi.seller(runtime, shop) + ")", ChatFormatting.GRAY)));
        if (ShopUi.featured(runtime, listing)) {
            lore.add(ShopUi.text("Featured", ChatFormatting.LIGHT_PURPLE));
        }
        lore.add(ShopUi.text("Click to view", ChatFormatting.YELLOW));
        return ShopUi.item(player, listing.item(), listing.displayName(), listing.stock().orElse(1), lore);
    }

    private void openListing(UUID listingId) {
        EconomyRuntime.current().ifPresent(runtime -> {
            MarketView view = runtime.market().view();
            boolean own = view.listing(listingId)
                    .flatMap(listing -> view.shop(listing.shopId()))
                    .filter(shop -> ShopUi.owns(shop, player.getUUID()))
                    .isPresent();
            if (own) {
                new ShopListingScreen(player, listingId, this::show).show();
            } else {
                new MarketListingScreen(player, listingId, this::show).show();
            }
        });
    }
}

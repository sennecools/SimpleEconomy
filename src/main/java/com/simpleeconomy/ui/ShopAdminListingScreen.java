package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.market.ListingRecord;
import com.simpleeconomy.market.MarketStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

final class ShopAdminListingScreen extends ShopDraftScreen {
    private final UUID shopId;
    private final Optional<UUID> listingId;
    private long revision;
    private OptionalLong stock = OptionalLong.empty();
    private OptionalLong buybackPrice = OptionalLong.empty();
    private OptionalLong budget = OptionalLong.empty();
    private boolean stockEdited;
    private boolean budgetEdited;

    private ShopAdminListingScreen(ServerPlayer player, UUID shopId, Optional<UUID> listingId, Runnable back) {
        super(player, back);
        this.shopId = shopId;
        this.listingId = listingId;
    }

    static void create(ServerPlayer player, UUID shopId, Runnable back) {
        new ShopAdminListingScreen(player, shopId, Optional.empty(), back).show();
    }

    static void edit(ServerPlayer player, ListingRecord listing, Runnable back) {
        ShopAdminListingScreen screen = new ShopAdminListingScreen(player, listing.shopId(),
                Optional.of(listing.listingId()), back);
        screen.load(listing);
        screen.show();
    }

    private void load(ListingRecord listing) {
        item = listing.item();
        displayName = listing.displayName();
        category = listing.category();
        unitPrice = listing.price();
        bundleSize = listing.bundleSize();
        revision = listing.revision();
        stock = listing.stock();
        buybackPrice = listing.buybackUnitPrice();
        budget = listing.buybackBudget();
        stockEdited = false;
        budgetEdited = false;
    }

    @Override
    Permissions.Node permission() {
        return Permissions.ADMIN_SHOP;
    }

    @Override
    public Component title() {
        return ShopUi.text(listingId.isPresent() ? "Edit admin listing" : "New admin listing");
    }

    @Override
    public int rows() {
        return 5;
    }

    @Override
    void render(EconomyRuntime runtime) {
        ListingText terms = terms(runtime, stock);
        itemSlot(4, terms);
        priceButton(19, runtime, terms);
        stockButton(runtime, terms);
        bundleButton(22, runtime, terms);
        buybackButton(runtime);
        budgetButton(runtime);
        categoryButton(31);
        backButton(36, back);
        submitButton(40, "Save listing", problems(),
                () -> List.of(ShopUi.text(terms.offerSentence(), ChatFormatting.GOLD)), () -> save(runtime));
        listingId.ifPresent(id -> button(44, ShopUi.button(Items.TNT, ShopUi.text("Remove listing", ChatFormatting.RED)),
                click -> confirmRemove(id)));
    }

    private List<String> problems() {
        List<String> problems = missingChoices();
        if (unitPrice > 0 && buybackPrice.isPresent() && buybackPrice.getAsLong() > unitPrice / bundleSize) {
            problems.add("Buyback pays more for " + ListingText.itemCount(bundleSize) + " than the price");
        }
        return problems;
    }

    private void stockButton(EconomyRuntime runtime, ListingText terms) {
        List<Component> lore = new ArrayList<>();
        terms.restLine().ifPresent(line -> lore.add(ShopUi.text(line, ChatFormatting.RED)));
        lore.add(ShopUi.text("Left: set a limit", ChatFormatting.GRAY));
        lore.add(ShopUi.text("Right: unlimited", ChatFormatting.GRAY));
        button(21, ShopUi.button(Items.BARREL, ShopUi.text(terms.stockLine(), ChatFormatting.WHITE),
                lore.toArray(Component[]::new)), click -> {
            if (click.kind() == ClickKind.RIGHT) {
                stock = OptionalLong.empty();
                stockEdited = true;
                refresh();
            } else {
                long max = runtime.config().current().market().maxListingStock();
                promptNumber("Stock", Math.max(1, stock.orElse(1)), max, amount -> {
                    stock = OptionalLong.of(amount);
                    stockEdited = true;
                    show();
                });
            }
        });
    }

    private void buybackButton(EconomyRuntime runtime) {
        String value = buybackPrice.isPresent() ? ShopUi.money(runtime, buybackPrice.getAsLong()) + " per item" : "Off";
        button(23, ShopUi.button(Items.GOLD_INGOT, ShopUi.text("Buyback price: " + value, ChatFormatting.GREEN),
                ShopUi.text("Left: set a price", ChatFormatting.GRAY),
                ShopUi.text("Right: turn off", ChatFormatting.GRAY)), click -> {
            if (click.kind() == ClickKind.RIGHT) {
                buybackPrice = OptionalLong.empty();
                refresh();
            } else {
                promptMoney(runtime, "Buyback price", buybackPrice.orElse(0),
                        runtime.config().current().market().maxUnitPrice(), price -> {
                            buybackPrice = OptionalLong.of(price);
                            show();
                        });
            }
        });
    }

    private void budgetButton(EconomyRuntime runtime) {
        if (buybackPrice.isEmpty()) {
            set(25, ShopUi.button(Items.GRAY_DYE, ShopUi.text("Set a buyback price to use a budget", ChatFormatting.GRAY)));
            return;
        }
        String value = budget.isPresent() ? ShopUi.money(runtime, budget.getAsLong()) : "Unlimited";
        button(25, ShopUi.button(Items.EMERALD, ShopUi.text("Buyback budget: " + value, ChatFormatting.GREEN),
                ShopUi.text("Left: set a budget", ChatFormatting.GRAY),
                ShopUi.text("Right: unlimited", ChatFormatting.GRAY)), click -> {
            if (click.kind() == ClickKind.RIGHT) {
                budget = OptionalLong.empty();
                budgetEdited = true;
                refresh();
            } else {
                promptMoney(runtime, "Buyback budget", budget.orElse(0), Long.MAX_VALUE, amount -> {
                    budget = OptionalLong.of(amount);
                    budgetEdited = true;
                    show();
                });
            }
        });
    }

    private void save(EconomyRuntime runtime) {
        Optional<ListingRecord> latest = listingId.flatMap(id -> runtime.market().view().listing(id));
        OptionalLong newStock = stockEdited ? stock : latest.map(ListingRecord::stock).orElse(stock);
        OptionalLong newBudget = buybackPrice.isEmpty() ? OptionalLong.empty()
                : budgetEdited ? budget : latest.map(ListingRecord::buybackBudget).orElse(budget);
        submit(runtime.market().upsertAdminListing(player.getUUID(), shopId, listingId, revision, item, displayName,
                category, newStock, unitPrice, bundleSize, buybackPrice, newBudget), (current, result) -> {
            if (result.status() == MarketStatus.SUCCESS) {
                Feedback.success(current, ShopUi.text("Listing saved", ChatFormatting.GREEN));
                if (isCurrent()) {
                    back.run();
                }
                return;
            }
            ShopUi.fail(current, result.status());
            if (result.status() == MarketStatus.STALE_TERMS) {
                listingId.flatMap(id -> runtime.market().view().listing(id)).ifPresent(this::load);
            }
        });
    }

    private void confirmRemove(UUID id) {
        new ShopConfirmScreen(player, "Remove listing?",
                runtime -> ShopUi.button(Items.TNT, ShopUi.text("Remove " + displayName, ChatFormatting.RED)),
                screen -> EconomyRuntime.current().ifPresent(runtime -> {
                    if (!Permissions.check(player, Permissions.ADMIN_SHOP)) {
                        ShopUi.fail(player, MarketStatus.NOT_OWNER);
                        return;
                    }
                    screen.submit(runtime.market().removeListing(player.getUUID(), id, revision), (current, result) -> {
                        if (result.status() == MarketStatus.SUCCESS) {
                            Feedback.success(current, ShopUi.text("Listing removed", ChatFormatting.GREEN));
                            if (screen.isCurrent()) {
                                back.run();
                            }
                        } else {
                            ShopUi.fail(current, result.status());
                            runtime.market().view().listing(id).ifPresent(this::load);
                            if (screen.isCurrent()) {
                                show();
                            }
                        }
                    });
                }),
                this::show).show();
    }
}

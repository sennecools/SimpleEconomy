package com.simpleeconomy.ui;

import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.inventory.ItemLine;
import com.simpleeconomy.market.ListingGroup;
import com.simpleeconomy.market.ListingRecord;
import com.simpleeconomy.market.MarketCategory;
import com.simpleeconomy.market.MarketStatus;
import com.simpleeconomy.market.ShopKind;
import com.simpleeconomy.market.ShopRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.ItemLike;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

final class ShopUi {
    private static final Logger LOG = LoggerFactory.getLogger(ShopUi.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    private ShopUi() {
    }

    static Component text(String value, ChatFormatting... formats) {
        return Component.literal(value).withStyle(style -> style.withItalic(false)).withStyle(formats);
    }

    static ItemStack button(ItemLike item, Component name, Component... lore) {
        return Icons.button(item, name, List.of(lore));
    }

    static ItemStack item(ServerPlayer player, ItemKey key, String name, long amount, List<Component> lore) {
        ItemStack stack;
        try {
            stack = InventoryItemCodec.decode(key, player.registryAccess(), 1);
        } catch (ItemDecodeException e) {
            return Icons.button(Items.BARRIER, text("Unknown item: " + name, ChatFormatting.RED), lore);
        }
        stack.setCount((int) Math.max(1, Math.min(amount, stack.getMaxStackSize())));
        List<Component> own = stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines();
        stack.set(DataComponents.LORE, new ItemLore(ListingText.lore(own, lore, ItemLore.MAX_LINES)));
        return stack;
    }

    static ListingText listingText(EconomyRuntime runtime, ListingRecord listing) {
        return draftText(runtime, listing.price(), listing.bundleSize(), listing.stock());
    }

    static ListingText draftText(EconomyRuntime runtime, long price, long bundleSize, OptionalLong stock) {
        return new ListingText(amount -> money(runtime, amount), price, bundleSize, stock,
                runtime.config().current().market().maxListingStock());
    }

    static ItemStack listingIcon(EconomyRuntime runtime, ServerPlayer player, ListingRecord listing, List<Component> details) {
        return listingIcon(runtime, player, new ListingGroup(List.of(listing)), details);
    }

    /** Shows the lead of the group with the stock of the whole group. */
    static ItemStack listingIcon(EconomyRuntime runtime, ServerPlayer player, ListingGroup group, List<Component> details) {
        if (!runtime.market().isOneOff(group.lead())) {
            return termsIcon(runtime, player, group, details);
        }
        List<Component> marked = new ArrayList<>();
        marked.add(text(ListingText.ONE_OFF_LINE, ChatFormatting.GRAY));
        marked.addAll(details);
        return termsIcon(runtime, player, group, marked);
    }

    /** Without the one-off line, because Better-UI shows a line it does not know in a buy confirm as a warning. */
    static ItemStack confirmIcon(EconomyRuntime runtime, ServerPlayer player, ListingRecord listing, List<Component> details) {
        return termsIcon(runtime, player, new ListingGroup(List.of(listing)), details);
    }

    private static ItemStack termsIcon(EconomyRuntime runtime, ServerPlayer player, ListingGroup group,
                                       List<Component> details) {
        ListingRecord listing = group.lead();
        ListingText terms = draftText(runtime, listing.price(), listing.bundleSize(), group.stock());
        List<Component> lore = new ArrayList<>();
        lore.add(text(terms.priceLine(), ChatFormatting.GOLD));
        lore.add(text(terms.perPurchaseLine(), ChatFormatting.WHITE));
        lore.add(text(terms.stockLine(), terms.soldOut() ? ChatFormatting.RED : ChatFormatting.GRAY));
        terms.restLine().ifPresent(line -> lore.add(text(line, ChatFormatting.RED)));
        listing.buybackUnitPrice().ifPresent(price -> lore.add(text(terms.buybackLine(price), ChatFormatting.GREEN)));
        if (group.hasVariants()) {
            lore.add(text(ListingText.variantsLine(group.listings().size()), ChatFormatting.AQUA));
        }
        lore.addAll(details);
        return bundleIcon(player, listing.item(), listing.displayName(), terms, lore);
    }

    static ItemStack marketIcon(EconomyRuntime runtime, ServerPlayer player, ListingGroup group) {
        List<Component> details = new ArrayList<>();
        runtime.market().view().shop(group.lead().shopId()).ifPresent(shop -> details.add(
                text("Shop: " + shop.name() + " (" + seller(runtime, shop) + ")", ChatFormatting.GRAY)));
        if (group.listings().stream().anyMatch(listing -> featured(runtime, listing))) {
            details.add(text("Featured", ChatFormatting.LIGHT_PURPLE));
        }
        details.add(text("Click to view", ChatFormatting.YELLOW));
        return listingIcon(runtime, player, group, details);
    }

    /** The current record of a drawn listing, or empty once it is gone or its terms changed. */
    static Optional<ListingRecord> unchanged(EconomyRuntime runtime, ListingRecord drawn) {
        return runtime.market().view().listing(drawn.listingId()).filter(latest -> latest.revision() == drawn.revision());
    }

    static Component noLongerAvailable() {
        return text("No longer available", ChatFormatting.RED);
    }

    static ShopView listingScreen(EconomyRuntime runtime, ServerPlayer player, ListingRecord listing, Runnable back) {
        boolean own = runtime.market().view().shop(listing.shopId()).filter(shop -> owns(shop, player.getUUID())).isPresent();
        return own ? new ShopListingScreen(player, listing.listingId(), back)
                : new MarketListingScreen(player, listing.listingId(), back);
    }

    static ItemStack bundleIcon(ServerPlayer player, ItemKey key, String name, ListingText terms, List<Component> lore) {
        ItemStack stack = item(player, key, name, 1, lore);
        stack.setCount(terms.iconCount(stack.getMaxStackSize()));
        return stack;
    }

    static String itemName(ItemStack stack) {
        StringBuilder name = new StringBuilder();
        stack.getHoverName().getString().chars()
                .filter(c -> c != '\u00a7' && !Character.isISOControl(c))
                .forEach(c -> name.append((char) c));
        String clean = name.toString().strip();
        if (clean.isEmpty()) {
            return stack.getItem().getDescriptionId();
        }
        return clean.substring(0, Math.min(clean.length(), 256));
    }

    static boolean isLive(ServerPlayer player) {
        return !player.hasDisconnected() && player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player;
    }

    static <T> void await(ServerPlayer player, CompletableFuture<T> future, Runnable always,
                          BiConsumer<ServerPlayer, T> onResult) {
        future.whenComplete((value, error) -> {
            if (error != null) {
                LOG.error("Shop UI operation failed", error);
            }
            if (!player.level().getServer().isSameThread()) {
                return;
            }
            try {
                always.run();
                ServerPlayer current = player.level().getServer().getPlayerList().getPlayer(player.getUUID());
                if (current == null || current.hasDisconnected()) {
                    return;
                }
                if (error != null) {
                    Feedback.error(current, text("Something went wrong, please try again.", ChatFormatting.RED));
                } else {
                    onResult.accept(current, value);
                }
            } catch (RuntimeException e) {
                LOG.error("Shop UI callback failed", e);
            }
        });
    }

    static void deliver(EconomyRuntime runtime, ServerPlayer player, List<UUID> inboxIds) {
        if (inboxIds.isEmpty()) {
            return;
        }
        await(player, runtime.handoffs().claim(InventoryPort.of(player), inboxIds), () -> { }, (current, result) -> {
            switch (result.status()) {
                case CLAIMED -> Feedback.info(current, text("Items delivered: " + quantity(result.delivered()), ChatFormatting.GREEN));
                case PARTIAL, NO_SPACE -> Feedback.info(current,
                        text("Your inventory is full. The rest is waiting in /inbox.", ChatFormatting.YELLOW));
                case NOTHING_TO_CLAIM -> { }
                default -> Feedback.info(current, text("Your items are waiting in /inbox.", ChatFormatting.YELLOW));
            }
        });
    }

    static long quantity(List<ItemLine> lines) {
        return lines.stream().mapToLong(ItemLine::quantity).sum();
    }

    static String money(EconomyRuntime runtime, long amount) {
        return runtime.economy().format(amount);
    }

    static String playerName(EconomyRuntime runtime, UUID player) {
        return runtime.economy().cache().get(player).flatMap(AccountSnapshot::lastKnownName).orElse("Unknown player");
    }

    static String seller(EconomyRuntime runtime, ShopRecord shop) {
        return shop.kind() == ShopKind.ADMIN ? "Server" : shop.owner().map(id -> playerName(runtime, id)).orElse("Unknown player");
    }

    static boolean owns(ShopRecord shop, UUID player) {
        return shop.owner().filter(player::equals).isPresent();
    }

    static boolean featured(EconomyRuntime runtime, ListingRecord listing) {
        return listing.featuredUntil().isPresent() && listing.featuredUntil().getAsLong() > runtime.clock().millis();
    }

    static String date(long epochMillis) {
        return DATE.format(Instant.ofEpochMilli(epochMillis));
    }

    static String pretty(Enum<?> value) {
        String name = value.name().replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    static ItemLike categoryIcon(MarketCategory category) {
        return switch (category) {
            case BUILDING -> Items.BRICKS;
            case NATURE -> Items.OAK_SAPLING;
            case REDSTONE -> Items.REDSTONE;
            case TOOLS -> Items.IRON_PICKAXE;
            case COMBAT -> Items.IRON_SWORD;
            case FOOD -> Items.BREAD;
            case BREWING -> Items.BREWING_STAND;
            case ENCHANTING -> Items.ENCHANTED_BOOK;
            case INGREDIENTS -> Items.IRON_INGOT;
            case MISC -> Items.CHEST;
        };
    }

    static String describe(MarketStatus status) {
        return switch (status) {
            case SUCCESS -> "Done.";
            case NOT_FOUND -> "That no longer exists.";
            case NOT_OWNER -> "That is not yours.";
            case STALE_TERMS -> "The terms changed. Please check and try again.";
            case OUT_OF_STOCK -> "Not enough stock.";
            case INSUFFICIENT_FUNDS -> "Insufficient funds.";
            case LIMIT_EXCEEDED -> "A limit would be exceeded.";
            case NO_FREE_SLOT -> "Your shop has no free slot.";
            case FEATURE_LIMIT -> "All featured spots are taken.";
            case BUDGET_EXHAUSTED -> "The buyback budget is exhausted.";
            case ITEMS_MISSING -> "You do not have those items.";
            case TOO_MUCH_DATA -> "That item holds too much data to be sold. You still have it.";
            case INVALID -> "That is not allowed.";
            case DISABLED -> "That feature is disabled.";
            case IN_PROGRESS -> "Another item transfer is still in progress.";
            case BUSY -> "The economy is busy, try again.";
            case UNAVAILABLE -> "The economy is unavailable.";
            case FAILED -> "The operation failed.";
        };
    }

    static void fail(ServerPlayer player, MarketStatus status) {
        Feedback.error(player, text(describe(status), ChatFormatting.RED));
    }

    static void failDeposit(ServerPlayer player, MarketStatus status) {
        fail(player, status);
        if (status != MarketStatus.ITEMS_MISSING && status != MarketStatus.TOO_MUCH_DATA && status != MarketStatus.IN_PROGRESS) {
            Feedback.info(player, text("Any items that left your inventory are in /inbox.", ChatFormatting.YELLOW));
        }
    }
}

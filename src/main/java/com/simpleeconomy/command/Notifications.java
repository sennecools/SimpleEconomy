package com.simpleeconomy.command;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.inventory.InboxEntry;
import com.simpleeconomy.inventory.InboxEvent;
import com.simpleeconomy.inventory.InboxSource;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketEvent;
import com.simpleeconomy.rewards.CoinflipEvent;
import com.simpleeconomy.rewards.CoinflipState;
import com.simpleeconomy.ui.CoinflipAnimator;
import com.simpleeconomy.ui.Feedback;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** Turns committed service events into player feedback on the server thread. */
final class Notifications {

    private static final int MAX_NOTICE_ITEMS = 7;
    private static final int MAX_NOTICE_CHARS = 8192;

    private final MinecraftServer server;
    private final Executor mainThread;
    private final EconomyService economy;
    private final SaleNotices saleNotices;

    private final Function<UUID, CompletableFuture<List<InboxEntry>>> waitingItems;

    Notifications(MinecraftServer server, Executor mainThread, EconomyService economy, SaleNotices saleNotices,
            Function<UUID, CompletableFuture<List<InboxEntry>>> waitingItems) {
        this.server = server;
        this.mainThread = mainThread;
        this.economy = economy;
        this.saleNotices = saleNotices;
        this.waitingItems = waitingItems;
    }

    void coinflip(CoinflipEvent event) {
        onServerThread(() -> {
            switch (event) {
                case CoinflipEvent.Settled settled -> CoinflipAnimator.play(server, settled.challenge());
                case CoinflipEvent.Refunded refunded -> {
                    // Cancellation is already answered by whoever cancelled; only expiry is unprompted.
                    if (refunded.challenge().state() == CoinflipState.EXPIRED) {
                        online(refunded.challenge().creator(), player -> Feedback.info(player, Component.literal(
                                "Your coinflip expired; " + economy.format(refunded.challenge().stake()) + " refunded.")));
                    }
                }
            }
        });
    }

    void market(MarketEvent event) {
        onServerThread(() -> {
            switch (event) {
                case MarketEvent.Sale sale -> saleNotices.sold(sale.seller());
                case MarketEvent.BuyOrderFilled filled -> listening(filled.buyer(), NoticePreferences.ORDERS, player ->
                        orderFilled(filled, NoticeLines.icon(filled.item(), server.registryAccess()),
                                card -> NoticePreferences.show(player, NoticePreferences.ORDERS, card),
                                line -> Feedback.success(player, line)));
            }
        });
    }

    void inbox(InboxEvent event) {
        onServerThread(() -> {
            switch (event) {
                case InboxEvent.ItemsAdded added -> announcedTo(added, player -> itemsAdded(added));
            }
        });
    }

    /** Whether the inbox notice is the only message about these items; the other sources are reported by who added them. */
    static boolean announced(InboxSource source, boolean ordersWanted) {
        return switch (source) {
            case MARKET_PURCHASE, LISTING_WITHDRAW, HANDOFF_RETURN -> false;
            case BUY_ORDER_FILL -> !ordersWanted;
            case LISTING_REMOVED, LEGACY_IMPORT, ADMIN -> true;
        };
    }

    /** Every fill keeps its own chat line, because the client joins equal notices into one. */
    static void orderFilled(MarketEvent.BuyOrderFilled filled, String icon, Predicate<JsonObject> show,
            Consumer<Component> tell) {
        JsonObject card = NoticeLines.card(filled.quantity() + "x " + filled.displayName());
        card.addProperty("item", icon);
        card.addProperty("delivered", filled.delivered());
        card.addProperty("total", filled.total());
        card.addProperty("hint", "Collect it in /inbox");
        Optional<String> marker = show.test(card) ? Optional.of(icon) : Optional.empty();
        tell.accept(NoticeLines.orderFilled(filled.quantity(), filled.displayName(), marker));
    }

    private void announcedTo(InboxEvent.ItemsAdded added, Consumer<ServerPlayer> action) {
        listening(added.account(), NoticePreferences.INBOX, player -> {
            if (announced(added.source(), NoticePreferences.wants(player, NoticePreferences.ORDERS))) {
                action.accept(player);
            }
        });
    }

    /** The player may have left or switched the notice off while the inbox was read. */
    private void itemsAdded(InboxEvent.ItemsAdded added) {
        waitingItems.apply(added.account()).whenCompleteAsync((entries, failure) -> {
            if (failure != null) {
                SimpleEconomy.LOGGER.warn("Could not read the inbox of {} for its notice", added.account(), failure);
            }
            announcedTo(added, player -> {
                JsonObject card = inboxCard(failure == null ? entries : List.of(),
                        item -> NoticeLines.icon(item, server.registryAccess()));
                if (!NoticePreferences.show(player, NoticePreferences.INBOX, card)) {
                    player.sendSystemMessage(NoticeLines.inbox());
                }
            });
        }, this::onServerThread);
    }

    /** Shows the first waiting lines and counts them all; an icon too large for the notice becomes the plain one. */
    static JsonObject inboxCard(List<InboxEntry> entries, Function<ItemKey, String> icon) {
        JsonObject card = NoticeLines.card("New items to collect");
        card.addProperty("hint", "Open /inbox");
        if (entries.isEmpty()) {
            return card;
        }
        card.addProperty("itemLines", entries.size());
        JsonArray items = new JsonArray();
        card.add("items", items);
        for (InboxEntry entry : entries.subList(0, Math.min(MAX_NOTICE_ITEMS, entries.size()))) {
            items.add(icon.apply(entry.item()));
            if (card.toString().length() > MAX_NOTICE_CHARS) {
                items.remove(items.size() - 1);
                items.add(NoticeLines.plainIcon(entry.item()));
            }
        }
        return card;
    }

    private void onServerThread(Runnable task) {
        mainThread.execute(() -> {
            if (server.isSameThread()) {
                task.run();
            }
        });
    }

    private void listening(UUID id, String kind, Consumer<ServerPlayer> action) {
        online(id, player -> {
            if (NoticePreferences.wants(player, kind)) {
                action.accept(player);
            }
        });
    }

    private void online(UUID id, Consumer<ServerPlayer> action) {
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player != null) {
            action.accept(player);
        }
    }
}

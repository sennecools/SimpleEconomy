package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketResult;
import com.simpleeconomy.market.MarketService;
import com.simpleeconomy.market.MarketService.SaleNotice;
import com.simpleeconomy.market.MarketStatus;
import com.simpleeconomy.ui.Feedback;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/** Tells sellers about their sales: at once but not in a flood, and in one message after a join; main thread only. */
final class SaleNotices {

    static final int JOIN_DELAY_TICKS = 40;
    static final int PAUSE_TICKS = 100;
    static final int MAX_LINES = 3;

    /** The sellers on the server and their stored notices. */
    interface Host {
        boolean online(UUID seller);

        /** Whether the seller wants to hear about sales; only for a seller who is online. */
        boolean wants(UUID seller);

        void tell(UUID seller, Component message);

        /** Also shows one sale as a notice; false for a player whose client does not draw them. */
        boolean show(UUID seller, SaleNotice sale, String icon);

        /** The item as the chat line and the notice name it for their icon. */
        String icon(ItemKey item);

        CompletableFuture<MarketResult<List<SaleNotice>>> claim(UUID seller);

        CompletableFuture<MarketResult<Boolean>> restore(UUID seller, List<SaleNotice> notices);
    }

    private static final class Seller {
        private boolean due;
        private boolean joined;
        private boolean claiming;
        private int notBefore;
    }

    private final Host host;
    private final Executor nextTick;
    private final LongFunction<String> money;
    private final Map<UUID, Seller> sellers = new HashMap<>();
    private int now;
    private boolean stopping;

    SaleNotices(Host host, Executor nextTick, LongFunction<String> money) {
        this.host = Objects.requireNonNull(host, "host");
        this.nextTick = Objects.requireNonNull(nextTick, "nextTick");
        this.money = Objects.requireNonNull(money, "money");
    }

    static SaleNotices forServer(MinecraftServer server, Executor nextTick, LongFunction<String> money,
            Supplier<MarketService> market) {
        return new SaleNotices(new Host() {
            @Override
            public boolean online(UUID seller) {
                ServerPlayer player = server.getPlayerList().getPlayer(seller);
                return player != null && !player.hasDisconnected();
            }

            @Override
            public boolean wants(UUID seller) {
                return NoticePreferences.wants(server.getPlayerList().getPlayer(seller), NoticePreferences.SALES);
            }

            @Override
            public void tell(UUID seller, Component message) {
                Feedback.success(server.getPlayerList().getPlayer(seller), message);
            }

            @Override
            public boolean show(UUID seller, SaleNotice sale, String icon) {
                return NoticePreferences.show(server.getPlayerList().getPlayer(seller), NoticePreferences.SALES,
                        card(sale, icon, money));
            }

            @Override
            public String icon(ItemKey item) {
                return NoticeLines.icon(item, server.registryAccess());
            }

            @Override
            public CompletableFuture<MarketResult<List<SaleNotice>>> claim(UUID seller) {
                return market.get().claimSaleNotices(seller);
            }

            @Override
            public CompletableFuture<MarketResult<Boolean>> restore(UUID seller, List<SaleNotice> notices) {
                return market.get().restoreSaleNotices(seller, notices);
            }
        }, nextTick, money);
    }

    /** A row of several purchases carries no buyer or counts of its own, so the client keeps the summary text. */
    static JsonObject card(SaleNotice sale, String icon, LongFunction<String> money) {
        JsonObject card = NoticeLines.card(sale.items() + "x " + sale.displayName() + " to "
                + sale.buyerName().orElse("someone"));
        card.addProperty("money", money.apply(sale.income()));
        card.addProperty("item", icon);
        if (sale.sales() == 1) {
            sale.buyerName().ifPresent(name -> card.addProperty("buyer", name));
            card.addProperty("head", sale.buyerId().toString());
            card.addProperty("quantity", sale.items());
            sale.stock().ifPresent(stock -> card.addProperty("stock", stock));
        }
        return card;
    }

    void joined(UUID id) {
        Seller seller = sellers.computeIfAbsent(id, key -> new Seller());
        seller.due = true;
        seller.joined = true;
        seller.notBefore = now + JOIN_DELAY_TICKS;
    }

    void sold(UUID id) {
        sellers.computeIfAbsent(id, key -> new Seller()).due = true;
    }

    void tick() {
        now++;
        for (Iterator<Map.Entry<UUID, Seller>> entries = sellers.entrySet().iterator(); entries.hasNext();) {
            Map.Entry<UUID, Seller> entry = entries.next();
            Seller seller = entry.getValue();
            if (seller.claiming || now < seller.notBefore) {
                continue;
            }
            // A claim deletes the stored sales, so a seller who switched them off is never claimed for.
            if (seller.due && listening(entry.getKey())) {
                claim(entry.getKey(), seller);
            } else {
                entries.remove();
            }
        }
    }

    private boolean listening(UUID id) {
        return host.online(id) && host.wants(id);
    }

    /** From now on a claimed list goes back to storage, because nobody would read the message any more. */
    void stop() {
        stopping = true;
    }

    private void claim(UUID id, Seller seller) {
        boolean afterJoin = seller.joined;
        seller.due = false;
        seller.joined = false;
        seller.claiming = true;
        host.claim(id).whenCompleteAsync((result, failure) -> {
            if (failure == null && result.status() == MarketStatus.SUCCESS) {
                claimed(id, seller, afterJoin, result.value().orElseThrow());
                return;
            }
            seller.claiming = false;
            if (failure == null && result.status() == MarketStatus.BUSY) {
                seller.due = true;
                seller.joined |= afterJoin;
                seller.notBefore = Math.max(seller.notBefore, now + PAUSE_TICKS);
            } else {
                SimpleEconomy.LOGGER.warn("Could not read the sale notices of {} ({}); they stay stored", id,
                        failure == null ? result.status() : MarketStatus.FAILED, failure);
            }
        }, nextTick);
    }

    private void claimed(UUID id, Seller seller, boolean afterJoin, List<SaleNotice> notices) {
        if (notices.isEmpty()) {
            seller.claiming = false;
        } else if (stopping || seller.joined || !listening(id)) {
            restore(id, seller, notices);
        } else {
            seller.claiming = false;
            seller.notBefore = now + PAUSE_TICKS;
            if (afterJoin) {
                host.tell(id, Component.literal(summary(notices, money)));
            } else {
                host.tell(id, news(notices, money, shown(notices).stream().map(sale -> show(id, sale)).toList()));
            }
        }
    }

    /** The icon for the chat line when the notice was shown. A claimed sale is only told once, so a failure here must not stop it. */
    private Optional<String> show(UUID id, SaleNotice sale) {
        try {
            String icon = icon(sale.item());
            return host.show(id, sale, icon) ? Optional.of(icon) : Optional.empty();
        } catch (RuntimeException broken) {
            SimpleEconomy.LOGGER.warn("Could not show a sale of {} as a notice", id, broken);
            return Optional.empty();
        }
    }

    private String icon(ItemKey item) {
        try {
            return host.icon(item);
        } catch (RuntimeException broken) {
            SimpleEconomy.LOGGER.warn("Could not make the icon of {}", item.itemId(), broken);
            return NoticeLines.plainIcon(item);
        }
    }

    private void restore(UUID id, Seller seller, List<SaleNotice> notices) {
        host.restore(id, notices).whenCompleteAsync((result, failure) -> {
            if (failure == null && result.status() == MarketStatus.BUSY) {
                restore(id, seller, notices);
                return;
            }
            seller.claiming = false;
            if (failure != null || result.status() != MarketStatus.SUCCESS) {
                SimpleEconomy.LOGGER.error("Could not store {} sale notices of {} again ({}); the seller will not see them",
                        notices.size(), id, failure == null ? result.status() : MarketStatus.FAILED, failure);
            }
        }, nextTick);
    }

    /** Takes one icon per shown row, empty where the client draws none. */
    static Component news(List<SaleNotice> notices, LongFunction<String> money, List<Optional<String>> icons) {
        MutableComponent news = Component.empty();
        for (int row = 0; row < shown(notices).size(); row++) {
            if (row > 0) {
                news.append("\n");
            }
            news.append(NoticeLines.sale(notices.get(row), money, icons.get(row)));
        }
        List<SaleNotice> rest = notices.subList(shown(notices).size(), notices.size());
        if (!rest.isEmpty()) {
            news.append("\nand " + count(sum(rest, SaleNotice::sales), "more sale") + ": +"
                    + money.apply(sum(rest, SaleNotice::income)));
        }
        return news;
    }

    private static List<SaleNotice> shown(List<SaleNotice> notices) {
        return notices.subList(0, Math.min(MAX_LINES, notices.size()));
    }

    static String summary(List<SaleNotice> notices, LongFunction<String> money) {
        return "While you were away: " + count(sum(notices, SaleNotice::sales), "sale") + ", "
                + count(sum(notices, SaleNotice::items), "item") + ", +" + money.apply(sum(notices, SaleNotice::income));
    }

    private static long sum(List<SaleNotice> notices, ToLongFunction<SaleNotice> value) {
        long sum = 0;
        for (SaleNotice notice : notices) {
            sum += Math.min(value.applyAsLong(notice), Long.MAX_VALUE - sum);
        }
        return sum;
    }

    private static String count(long amount, String noun) {
        return amount + " " + noun + (amount == 1 ? "" : "s");
    }
}

package com.simpleeconomy.market;

import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketService.SaleNotice;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

/** SQL access to the market tables (contracts section 6). */
final class MarketRows {

    private static final String SHOP_COLUMNS = "shop_id, kind, owner_id, name, description, extra_slots, created_at, updated_at";
    private static final String LISTING_COLUMNS = "listing_id, shop_id, item_id, item_snbt, item_data_version, display_name, "
            + "category, unit_price, bundle_size, stock, buyback_unit_price, buyback_budget, state, revision, featured_until, "
            + "total_sold, created_at, updated_at";
    private static final String ORDER_COLUMNS = "order_id, buyer_id, item_id, item_snbt, item_data_version, display_name, "
            + "category, unit_price, quantity_total, quantity_filled, escrow_remaining, state, revision, created_at, updated_at";

    private MarketRows() {}

    static Optional<ShopRecord> shop(Connection c, UUID shopId) throws SQLException {
        return one(c, "SELECT " + SHOP_COLUMNS + " FROM shops WHERE shop_id = ?", MarketRows::readShop, shopId.toString());
    }

    static Optional<ShopRecord> shopOf(Connection c, UUID owner) throws SQLException {
        return one(c, "SELECT " + SHOP_COLUMNS + " FROM shops WHERE owner_id = ?", MarketRows::readShop, owner.toString());
    }

    static Optional<ListingRecord> listing(Connection c, UUID listingId) throws SQLException {
        return one(c, "SELECT " + LISTING_COLUMNS + " FROM listings WHERE listing_id = ?", MarketRows::readListing,
                listingId.toString());
    }

    static Optional<BuyOrderRecord> order(Connection c, UUID orderId) throws SQLException {
        return one(c, "SELECT " + ORDER_COLUMNS + " FROM buy_orders WHERE order_id = ?", MarketRows::readOrder,
                orderId.toString());
    }

    static List<ShopRecord> allShops(Connection c) throws SQLException {
        return many(c, "SELECT " + SHOP_COLUMNS + " FROM shops", MarketRows::readShop);
    }

    static List<ListingRecord> activeListings(Connection c) throws SQLException {
        return many(c, "SELECT " + LISTING_COLUMNS + " FROM listings WHERE state = 'ACTIVE'", MarketRows::readListing);
    }

    static List<BuyOrderRecord> openOrders(Connection c) throws SQLException {
        return many(c, "SELECT " + ORDER_COLUMNS + " FROM buy_orders WHERE state = 'OPEN'", MarketRows::readOrder);
    }

    static Map<UUID, Set<UUID>> favorites(Connection c) throws SQLException {
        Map<UUID, Set<UUID>> favorites = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT account_id, shop_id FROM favorite_shops");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                favorites.computeIfAbsent(uuid(rs, "account_id"), id -> new HashSet<>()).add(uuid(rs, "shop_id"));
            }
        }
        return favorites;
    }

    static long activeListingCount(Connection c, UUID shopId) throws SQLException {
        return count(c, "SELECT COUNT(*) FROM listings WHERE shop_id = ? AND state = 'ACTIVE'", shopId.toString());
    }

    static long featuredCount(Connection c, long now) throws SQLException {
        return count(c, "SELECT COUNT(*) FROM listings WHERE state = 'ACTIVE' AND featured_until > ?", now);
    }

    static long openOrderCount(Connection c, UUID buyer) throws SQLException {
        return count(c, "SELECT COUNT(*) FROM buy_orders WHERE buyer_id = ? AND state = 'OPEN'", buyer.toString());
    }

    static boolean ledgerKeyUsed(Connection c, String idempotencyKey) throws SQLException {
        return count(c, "SELECT COUNT(*) FROM ledger_tx WHERE idempotency_key = ?", idempotencyKey) > 0;
    }

    static void insertShop(Connection c, ShopRecord shop) throws SQLException {
        update(c, "INSERT INTO shops (" + SHOP_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                shop.shopId().toString(), shop.kind().name(), shop.owner().map(UUID::toString).orElse(null), shop.name(),
                shop.description(), shop.extraSlots(), shop.createdAt(), shop.updatedAt());
    }

    static void insertListing(Connection c, ListingRecord l) throws SQLException {
        update(c, "INSERT INTO listings (" + LISTING_COLUMNS
                        + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                l.listingId().toString(), l.shopId().toString(), l.item().itemId(), l.item().snbt(),
                l.item().dataVersion(), l.displayName(), l.category().name(), l.price(), l.bundleSize(),
                l.stock(), l.buybackUnitPrice(), l.buybackBudget(), l.state().name(), l.revision(), l.featuredUntil(),
                l.totalSold(), l.createdAt(), l.updatedAt());
    }

    /** Adds to the row of this seller, listing and buyer; min() saturates because SQLite turns an overflowing sum into REAL. */
    static void addSaleNotice(Connection c, UUID seller, UUID listingId, UUID buyer, long sales, long items, long income,
            long lastAt) throws SQLException {
        updateOne(c, "INSERT INTO sale_notices (seller_id, listing_id, buyer_id, sales, items, income, last_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (seller_id, listing_id, buyer_id) DO UPDATE SET "
                + "sales = min(sales + excluded.sales, 9223372036854775807), "
                + "items = min(items + excluded.items, 9223372036854775807), "
                + "income = min(income + excluded.income, 9223372036854775807), "
                + "last_at = max(last_at, excluded.last_at)", seller.toString(), listingId.toString(), buyer.toString(),
                sales, items, income, lastAt);
    }

    /** Reads and deletes in the caller's transaction, highest income first. */
    static List<SaleNotice> takeSaleNotices(Connection c, UUID seller) throws SQLException {
        List<SaleNotice> notices = many(c, "SELECT n.listing_id, l.display_name, l.item_id, l.item_snbt, "
                + "l.item_data_version, n.buyer_id, a.name AS buyer_name, n.sales, n.items, n.income, n.last_at, l.stock FROM sale_notices n JOIN listings l ON l.listing_id = n.listing_id "
                + "JOIN accounts a ON a.account_id = n.buyer_id WHERE n.seller_id = ? "
                + "ORDER BY n.income DESC, n.last_at DESC, n.listing_id, n.buyer_id", MarketRows::readSaleNotice,
                seller.toString());
        int deleted = update(c, "DELETE FROM sale_notices WHERE seller_id = ?", seller.toString());
        if (deleted != notices.size()) {
            throw new IllegalStateException("read " + notices.size() + " sale notices but deleted " + deleted);
        }
        return notices;
    }

    static void insertOrder(Connection c, BuyOrderRecord o) throws SQLException {
        update(c, "INSERT INTO buy_orders (" + ORDER_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                o.orderId().toString(), o.buyer().toString(), o.item().itemId(), o.item().snbt(), o.item().dataVersion(),
                o.displayName(), o.category().name(), o.unitPrice(), o.quantityTotal(), o.quantityFilled(),
                o.escrowRemaining(), o.state().name(), o.revision(), o.createdAt(), o.updatedAt());
    }

    /** Executes a conditional write that must touch exactly one row inside an already validated transaction. */
    static void updateOne(Connection c, String sql, Object... params) throws SQLException {
        int rows = update(c, sql, params);
        if (rows != 1) {
            throw new IllegalStateException("conditional market write matched " + rows + " rows: " + sql);
        }
    }

    static int update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            return ps.executeUpdate();
        }
    }

    private static long count(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @FunctionalInterface
    private interface RowReader<T> {
        T read(ResultSet rs) throws SQLException;
    }

    private static <T> Optional<T> one(Connection c, String sql, RowReader<T> reader, Object... params) throws SQLException {
        List<T> rows = many(c, sql, reader, params);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    private static <T> List<T> many(Connection c, String sql, RowReader<T> reader, Object... params) throws SQLException {
        List<T> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(reader.read(rs));
                }
            }
        }
        return rows;
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            Object value = params[i];
            int index = i + 1;
            switch (value) {
                case null -> ps.setNull(index, Types.NULL);
                case OptionalLong optional when optional.isPresent() -> ps.setLong(index, optional.getAsLong());
                case OptionalLong ignored -> ps.setNull(index, Types.INTEGER);
                case Long number -> ps.setLong(index, number);
                case Integer number -> ps.setLong(index, number);
                case String text -> ps.setString(index, text);
                default -> throw new IllegalArgumentException("unsupported parameter type " + value.getClass());
            }
        }
    }

    private static ShopRecord readShop(ResultSet rs) throws SQLException {
        return new ShopRecord(uuid(rs, "shop_id"), ShopKind.valueOf(rs.getString("kind")),
                Optional.ofNullable(rs.getString("owner_id")).map(UUID::fromString), rs.getString("name"),
                rs.getString("description"), rs.getInt("extra_slots"), rs.getLong("created_at"), rs.getLong("updated_at"));
    }

    private static ListingRecord readListing(ResultSet rs) throws SQLException {
        return new ListingRecord(uuid(rs, "listing_id"), uuid(rs, "shop_id"), item(rs), rs.getString("display_name"),
                MarketCategory.valueOf(rs.getString("category")), rs.getLong("unit_price"), rs.getLong("bundle_size"),
                optionalLong(rs, "stock"), optionalLong(rs, "buyback_unit_price"), optionalLong(rs, "buyback_budget"),
                ListingState.valueOf(rs.getString("state")), rs.getLong("revision"), optionalLong(rs, "featured_until"),
                rs.getLong("total_sold"), rs.getLong("created_at"), rs.getLong("updated_at"));
    }

    private static BuyOrderRecord readOrder(ResultSet rs) throws SQLException {
        return new BuyOrderRecord(uuid(rs, "order_id"), uuid(rs, "buyer_id"), item(rs), rs.getString("display_name"),
                MarketCategory.valueOf(rs.getString("category")), rs.getLong("unit_price"), rs.getLong("quantity_total"),
                rs.getLong("quantity_filled"), rs.getLong("escrow_remaining"), BuyOrderState.valueOf(rs.getString("state")),
                rs.getLong("revision"), rs.getLong("created_at"), rs.getLong("updated_at"));
    }

    private static SaleNotice readSaleNotice(ResultSet rs) throws SQLException {
        return new SaleNotice(uuid(rs, "listing_id"), rs.getString("display_name"), item(rs),
                uuid(rs, "buyer_id"), Optional.ofNullable(rs.getString("buyer_name")), rs.getLong("sales"), rs.getLong("items"),
                rs.getLong("income"), rs.getLong("last_at"), optionalLong(rs, "stock"));
    }

    private static ItemKey item(ResultSet rs) throws SQLException {
        return new ItemKey(rs.getString("item_id"), rs.getString("item_snbt"), rs.getInt("item_data_version"));
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        return UUID.fromString(rs.getString(column));
    }

    private static OptionalLong optionalLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? OptionalLong.empty() : OptionalLong.of(value);
    }
}

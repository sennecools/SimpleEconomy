# SimpleEconomy v2 integration contracts

Binding for every lane. Signatures are exact: add private helpers freely, but change a public
signature, table or column only through the contracts owner. Section numbers are referenced from code.

## 0. Ground rules

- **Targets.** MC 1.21 through 1.21.11 on NeoForge and Fabric: 24 Stonecutter projects `<mc>-<loader>` from one source
  tree, constants `neoforge`/`fabric`, active `1.21.1-neoforge`, Mojang mappings.
- **Server only.** Dedicated servers only (not singleplayer or LAN); vanilla clients can join. No mixins.
- **Loader boundary.** `net.minecraft.*`, `net.neoforged.*`, `net.fabricmc.*`, `com.mojang.*` imports are allowed **only** in
  `com.simpleeconomy.ui`, `com.simpleeconomy.command`, `com.simpleeconomy.migration` and
  `com.simpleeconomy.SimpleEconomy`. Every other package (`api`, `core`, `config`, `storage`, `economy`,
  `rewards`, `market`, `inventory`, `request`, `trade`, `games`) is plain Java 21 plus `java.sql`, `com.google.gson` and
  `org.slf4j` only,
  and is unit-tested without Minecraft. sqlite-jdbc ships as `META-INF/embedded/sqlite-jdbc.jar`, never jarJar or
  `include`, and is reached only through `storage.SqliteDriver`'s isolated class loader: main code never imports
  `org.sqlite`, so other mods exporting `org.sqlite` cannot clash with it.
- **Money** is `long` minor units (`core.Money`, §3). No `float`/`double` anywhere money or rates flow.
  Rates are basis points (`int`, 100 bps = 1%). All arithmetic uses `Money.add/subtract/multiply/basisPoints`
  (overflow throws `ArithmeticException`, mapped to `LIMIT_EXCEEDED`/`INVALID`).
- **Items** are opaque in pure code: `inventory.ItemKey(itemId, snbt, dataVersion)`. Only `ui/InventoryItemCodec`
  creates or decodes them (§10.5).
- **IDs** are `java.util.UUID`, stored as lowercase canonical 36-char `TEXT`. **Time** is `java.time.Clock`
  injected; stored as `INTEGER` epoch millis UTC. Calendar dates are ISO `yyyy-MM-dd` `TEXT`, ISO weeks `yyyy-Www`.
- **Threads.** One DB writer thread and one DB reader thread (§5). "Main thread" is an injected
  `java.util.concurrent.Executor` (`server::execute` in production, `Runnable::run` in tests). Services complete
  their futures on the main thread. Never `join()` a service future on the main thread.
- **Expected failures are statuses**, never exceptional completion. Futures complete exceptionally only for
  programming errors.
- **Committed caches.** Each service keeps an immutable snapshot behind one `volatile` field, replaced only from
  `Tx.afterCommit` hooks on the writer thread (§5.3). Readers on any thread never block and never see uncommitted data.
- Comments: at most one line; none by default.

## 1. Packages and owners

| Package / file | Lane | MC types |
|---|---|---|
| `api/**`, `core/Money.java`, `docs/contracts.md` | contracts | no |
| `config/**` | config | no |
| `storage/**` | db | no |
| `economy/**` | economy | no |
| `rewards/**` | rewards | no |
| `market/**` | market | no |
| `inventory/**` | inventory | no |
| `request/**` | requests | no |
| `trade/**` | trade | no |
| `games/**` | games | no |
| `ui/Inventory*.java` (MC adapter for `inventory`) | inventory | yes |
| `migration/**` (replaces planned `legacy`) | legacy | yes |
| `ui/ServerMenu, AnvilInputMenu, Icons, Feedback` | menus | yes |
| `ui/Market*, Shop*, Inbox*` | shopui | yes |
| `ui/Hub*, Daily*, Coinflip*` | hub | yes |
| `ui/Trade*`, `command/TradeCommands` | trade | yes |
| `ui/Game*, Race*, Four*, LiveGamesHost` | games | yes |
| `command/**` incl. `command/EconomyRuntime.java`, `SimpleEconomy.java` | commands | yes |
| `command/ChatRequests, RequestCommands, RequestMutes` | requests | yes |
| `command/GameCommands, GameInvites` | games | yes |

`core/EconomyRuntime.java` from the plan moves to `command/EconomyRuntime.java` because it holds `MinecraftServer`.

## 2. Public API — `com.simpleeconomy.api` (frozen)

```java
public interface SimpleEconomyAPI {
    static SimpleEconomyAPI get();                       // IllegalStateException when not running
    static Optional<SimpleEconomyAPI> getIfAvailable();
    long getBalance(UUID player);                        // 0 when unknown or a system account
    Optional<AccountSnapshot> getAccountSnapshot(UUID player);
    String format(long amount);                          // current currency
    CompletableFuture<TransactionResult> deposit(UUID player, long amount, String reason, String idempotencyKey);
    CompletableFuture<TransactionResult> withdraw(UUID player, long amount, String reason, String idempotencyKey);
    CompletableFuture<TransactionResult> transfer(UUID from, UUID to, long amount, String reason, String idempotencyKey);
}
public record AccountSnapshot(UUID accountId, Optional<String> lastKnownName, long balance, long createdAt, long updatedAt)
public record TransactionResult(Status status, Optional<UUID> transactionId, TransactionType type, long amount,
                                Map<UUID, Long> balancesAfter, boolean replayed)
    enum Status { SUCCESS, INVALID_AMOUNT, INVALID_REQUEST, ACCOUNT_NOT_FOUND, INSUFFICIENT_FUNDS,
                  LIMIT_EXCEEDED, IDEMPOTENCY_CONFLICT, BUSY, UNAVAILABLE, FAILED }
    static TransactionResult rejected(Status status, TransactionType type, long amount)
public enum TransactionType { DEPOSIT, WITHDRAW, TRANSFER, STARTING_GRANT, ADMIN_ADD, ADMIN_REMOVE, ADMIN_SET,
    DAILY_REWARD, INTEREST, COINFLIP_ESCROW, COINFLIP_PAYOUT, COINFLIP_REFUND, MARKET_PURCHASE, MARKET_BUYBACK,
    BUY_ORDER_ESCROW, BUY_ORDER_FILL, BUY_ORDER_REFUND, SHOP_SLOT_PURCHASE, SHOP_FEATURE_PURCHASE, LEGACY_IMPORT,
    TRADE, GAME_ESCROW, GAME_PAYOUT, GAME_REFUND }       // last four since 2.4.0
public final class api.internal.ApiInstaller { install(impl); boolean uninstall(impl); SimpleEconomyAPI current(); } // SimpleEconomy-internal
```

Semantics (implemented by `economy.EconomyService`):
- Thread-safe from any thread. Reads come from the committed cache. Write futures complete on the main thread while
  the server runs (inline on the writer thread during shutdown, §13.3).
- Validation order: nulls → `NullPointerException`; `amount <= 0` → `INVALID_AMOUNT`; `reason.strip()` not 1..256
  chars, key not `[A-Za-z0-9._:/-]{1,128}`, or `from.equals(to)` → `INVALID_REQUEST`; then ledger checks.
- Key is stored as `"api:" + idempotencyKey`. Same key + same request (type, accounts, amount; reason ignored) →
  original result with `replayed = true`. Same key + different request → `IDEMPOTENCY_CONFLICT`.
- `deposit`/`transfer` create the credited account (no starting grant). `withdraw`/`transfer` debit of an unknown
  account → `ACCOUNT_NOT_FOUND`. Postings: `DEPOSIT` MINT→player, `WITHDRAW` player→SINK, `TRANSFER` from→to.
- Queue full → `BUSY`; runtime absent/stopping or storage failed → `UNAVAILABLE`; rolled-back error → `FAILED`.
- `TransactionType` names are persisted; only append constants.

## 3. `com.simpleeconomy.core.Money`

```java
public final class Money {
    public static final int MAX_DECIMALS = 6;
    public static final long BASIS_POINTS_PER_UNIT = 10_000L;
    public static final Currency DEFAULT_CURRENCY = new Currency("coin", "coins", "", true, 2, true, true);
    public record Currency(String singular, String plural, String symbol, boolean symbolFirst,
                           int decimals, boolean grouping, boolean hideZeroFraction)  // validated: names 1..32, symbol 0..8, decimals 0..6
    public Money(Currency currency);
    public Currency currency();
    public long scale();                                   // 10^decimals
    public long ofWhole(long units);
    public String format(long amount);                     // "1,234.50 coins", "1 coin", "$1,234.50", "-12.30 coins"
    public String formatPlain(long amount);                // "1234.50", round-trips through parse()
    public OptionalLong parse(String text);                // non-negative "1,234.5"; empty on bad syntax/excess decimals/overflow
    public BigDecimal toDecimal(long amount);
    public long fromDecimal(BigDecimal value);             // exact, ArithmeticException otherwise
    public long fromDecimal(BigDecimal value, RoundingMode mode);
    public static long add(long a, long b); subtract(long a, long b); multiply(long amount, long factor);
    public static long basisPoints(long amount, long basisPoints, RoundingMode mode);
    public static long requirePositive(long amount); requireNonNegative(long amount);
}
```
Singular name only when `amount == scale()`. Separators are fixed `,` and `.` (no locale). Create `new Money(cfg.currency())`
per use; it is cheap and immutable. Rounding policy: taxes, fees and interest use `RoundingMode.FLOOR`.

## 4. Configuration — `com.simpleeconomy.config` (config lane)

File `config/simpleeconomy/config.json`, `"configVersion": 2`. In JSON, money is a decimal **string** in whole currency
units (`"250"`, `"0.01"`) parsed with `Money.parse` using that file's `currency.decimals`; rates are integer bps; durations
are integer seconds. A v1 file (no `configVersion`) is migrated: copied to `config.v1.json.bak`, doubles converted via
`BigDecimal.valueOf(double)` exactly (rates ×10 000 to bps), then the v2 file is written atomically
(temp + `ATOMIC_MOVE`). Unknown keys are errors.

```java
public record EconomyConfig(int configVersion, Money.Currency currency, AccountSettings accounts, MarketSettings market,
        DailySettings daily, CoinflipSettings coinflip, InterestSettings interest, StorageSettings storage,
        TradeSettings trade, GamesSettings games) {
    public static final int CURRENT_VERSION = 2;
    public static EconomyConfig defaults();
}
public record AccountSettings(long startingBalance, long maxBalance, long minPayAmount, int baltopSize, int historyPageSize)
public record MarketSettings(int salesTaxBps, int baseSlots, int maxExtraSlots, long extraSlotPrice, long featuredPrice,
        long featuredDurationSeconds, int maxFeaturedListings, long maxUnitPrice, long maxListingStock,
        int maxShopNameLength, boolean buyOrdersEnabled, int maxOpenBuyOrders)
public record DailySettings(ZoneId zone, List<Long> cycleRewards, Map<Integer, Long> milestoneBonuses, boolean resetOnMissedDay, boolean remindOnJoin)
public record CoinflipSettings(boolean enabled, long minStake, long maxStake, int houseFeeBps, long challengeTimeoutSeconds,
        int maxOpenChallengesPerPlayer, int animationTicks)
public record InterestSettings(boolean enabled, int rateBps, long maxPayout, long minimumBalance)
public record StorageSettings(int writerQueueCapacity, int readerQueueCapacity, int busyTimeoutMillis,
        long slowOperationWarnMillis, int shutdownTimeoutSeconds, int backupsToKeep)
public record TradeSettings(boolean enabled, int requestSeconds, int cooldownSeconds, int itemPlaces, int taxBps)
public record GamesSettings(PigRace pigRace, ConnectFour connectFour) {
    public static GamesSettings defaults(Money money);                    // money of the file: stakes follow its decimals
    public record PigRace(boolean enabled, long minStake, long maxStake, int houseFeeBps,
            int joinSeconds, int raceSeconds, int announceEverySeconds)
    public record ConnectFour(boolean enabled, long minStake, long maxStake, int houseFeeBps, int turnSeconds,
            int warnSeconds, int disconnectGraceSeconds, int requestSeconds, int cooldownSeconds)
}

public final class ConfigService {
    public static ConfigService load(Path file) throws ConfigException;   // creates defaults if missing; invalid file throws
    public EconomyConfig current();                                       // volatile snapshot
    public ReloadResult reload();                                         // never replaces the snapshot on error
    public void addListener(Consumer<EconomyConfig> listener);            // called on the reloading thread after swap
}
public record ReloadResult(boolean applied, List<String> errors, List<String> restartRequired)
public final class ConfigException extends Exception
public final class ConfigCodec { static EconomyConfig parse(String json) throws ConfigException; static String write(EconomyConfig c); }
```

Compact constructors validate and throw `IllegalArgumentException("<json.path>: <problem>")`; collections are copied
immutable. Rules: all money ≥ 0; `startingBalance ≤ maxBalance`; `minPayAmount ≥ 1`; tax/fee bps 0..10 000;
`cycleRewards.size() ∈ {7, 14, 30}`; milestone keys ≥ 1; `minStake ≥ 1 ≤ maxStake`; queue capacities ≥ 16;
page/top sizes 1..100. `maxUnitPrice` caps the price of one listing purchase, and the per-item price of buy orders and
buyback; `maxListingStock` counts items and also caps the items of one purchase call. Trade: `requestSeconds` 10..600,
`cooldownSeconds` 0..3600, `itemPlaces` 1..9, `taxBps` 0..10 000.

Defaults: currency `DEFAULT_CURRENCY`; accounts `100`, `1000000000`, `0.01`, 10, 10; market 500 bps, 9 base, 18 extra,
`1000`, `500`, 86 400 s, 7, `1000000`, 100 000, 32, true, 5; daily `UTC`, `[100,150,200,250,300,350,400]`,
`{7: 500, 14: 1500, 28: 5000}`, true, true; coinflip true, `10`, `100000`, 0 bps, 120 s, 3, 60 ticks; interest true, 100 bps, `250`, `0`;
storage 1024, 256, 5000 ms, 250 ms, 15 s, 5; trade true, 60 s, 30 s, 9, 0 bps;
`games.pigRace` true, `10`, `100000`, 0 bps, 40 s, 12 s, 120 s;
`games.connectFour` true, `10`, `100000`, 0 bps, 30 s, 10 s, 30 s, 60 s, 30 s.

`trade` and `games` (2.4.0) are each optional as a whole: a file without them loads with the defaults and is not rewritten. If
`trade` is there, all five keys are required; if `games` is there, both parts and all their keys are. `configVersion` stays 2.
A new or v1-migrated file contains both, and 2.3.0 and older refuse them as unknown keys; the rollback script removes them
(§6.1). `EconomyConfig` has no constructor without them, so no caller can reset them by accident.

Limits of `games`: `joinSeconds` 10..300, `raceSeconds` 10..15, `announceEverySeconds` 0..3600, `turnSeconds` 10..300,
`warnSeconds` 0..`turnSeconds`, `disconnectGraceSeconds` 0..300, `requestSeconds` 10..600, `cooldownSeconds` 0..3600.

Hot reload (`/simpleeconomy reload`): `currency.decimals` change is rejected (error, must match DB `meta.currency_decimals`);
`storage.*` changes are kept in the file and listed in `restartRequired`; everything else applies immediately.
Services read `Supplier<EconomyConfig>` (= `configService::current`) per operation, never cache it. A running race or Connect
four game keeps the times it started with. Switching a game off refuses new rounds and requests; open rounds finish.

## 5. Storage — `com.simpleeconomy.storage` (db lane)

### 5.1 API

```java
public final class DbExecutor implements AutoCloseable {
    public static DbExecutor open(Path databaseFile, StorageSettings settings, Executor callbackExecutor, Clock clock)
            throws StorageException;                          // creates dirs, pragmas, backup-before-migrate, migrations
    public <T> CompletableFuture<T> write(String operation, TxWork<T> work);
    public <T> CompletableFuture<T> read(String operation, ReadWork<T> work);
    public <T> T writeBlocking(String operation, TxWork<T> work) throws StorageException;  // startup, tests, migration only
    public <T> T readBlocking(String operation, ReadWork<T> work) throws StorageException;
    public CompletableFuture<Path> backup(Path target);       // VACUUM INTO, queued as a write
    public DbMetrics metrics();
    public State state();
    public boolean shutdown(Duration timeout);                // barrier; true when fully drained
    @Override public void close();                            // shutdown(settings.shutdownTimeoutSeconds)
    public enum State { OPEN, FAILED, CLOSING, CLOSED }
}
@FunctionalInterface public interface TxWork<T> { T run(Tx tx) throws SQLException; }
@FunctionalInterface public interface ReadWork<T> { T run(Connection connection) throws SQLException; }
public interface Tx {
    Connection connection();
    long now();                          // clock millis captured once at BEGIN; use for every timestamp in the tx
    void afterCommit(Runnable hook);
    void setRollbackOnly();
}
public record DbMetrics(DbExecutor.State state, int queueDepth, int queueCapacity, long submitted, long completed,
        long rejected, long failed, long lastLatencyMicros, long maxLatencyMicros)
public class StorageException extends Exception
public final class StorageRejectedException extends RuntimeException { enum Reason { BUSY, UNAVAILABLE } Reason reason(); }
public record Migration(int version, String name, String sql)
public final class Migrations { public static final List<Migration> ALL; }   // V1 = §6, V2 and V3 = §6.1
```

### 5.2 Behavior
- Writer: one daemon thread, one connection, `ArrayBlockingQueue(writerQueueCapacity)`. Each `write` runs
  `BEGIN IMMEDIATE` → `work` → `COMMIT` (or `ROLLBACK` if `setRollbackOnly()` or exception). Reader: one thread, one
  read-only connection, its own bounded queue; reads see only committed data (WAL).
- Pragmas on both connections: `journal_mode=WAL`, `synchronous=FULL`, `foreign_keys=ON`,
  `busy_timeout=busyTimeoutMillis`; `PRAGMA wal_checkpoint(TRUNCATE)` on shutdown. `storage` depends on `config` only for `StorageSettings`.
- Rejection: queue full → future fails `StorageRejectedException(BUSY)` immediately; state ≠ OPEN → `UNAVAILABLE`.
- Work throws `SQLException` → rollback, future fails `StorageException` (cause kept). SQLite result codes
  `IOERR*`, `FULL`, `CORRUPT`, `NOTADB`, `CANTOPEN`, `READONLY`, `PROTOCOL` → state `FAILED` (fail closed: every later
  write `UNAVAILABLE`, reads still served). `RuntimeException` → rollback, rethrown through the future, state unchanged.
- `afterCommit` hook throwing → logged ERROR and state `FAILED` (cache no longer trustworthy); the future still completes
  with the committed value.
- Latency = enqueue→completion; operations slower than `slowOperationWarnMillis` log WARN with `operation`.
- `shutdown`: state `CLOSING` (new writes `UNAVAILABLE`), drain queued work, checkpoint, close; returns false on timeout
  and abandons remaining queued work (futures fail `UNAVAILABLE`).
- Migrations: `schema_migrations` tracks applied versions; each migration in its own transaction. If the DB already has
  applied versions and pending ones exist, first `VACUUM INTO '<file>.v<current>-<yyyyMMddHHmmss>.bak'`, keeping
  `backupsToKeep` newest. A DB version newer than `Migrations.ALL` → `StorageException` (no downgrade).

### 5.3 Ledger transaction and after-commit publishing pattern

```java
db.write("market.purchase", tx -> {
    PostResult r = economy.ledger().post(tx, request);          // validates, writes, registers its cache publish hook
    if (r instanceof PostResult.Rejected rej) { tx.setRollbackOnly(); return MarketResult.of(rej); }
    ...domain writes...
    tx.afterCommit(() -> marketCache.publish(changed));         // writer thread, in registration order
    return result;
}).thenApply(...)                                               // runs on the main thread
```
Ordering guarantee: COMMIT → all hooks (cache swaps) in order → future completion on `callbackExecutor`. A callback
therefore always observes caches that include its own transaction. Hooks only swap snapshots or post to the main
thread; they never do I/O.

## 6. Schema V1 (`Migrations.ALL[0]`, name `initial`)

All tables are `STRICT`. Database file: `<world>/data/simpleeconomy/economy.sqlite`.

```sql
CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, applied_at INTEGER NOT NULL) STRICT;
CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) STRICT;   -- 'currency_decimals', 'created_at', 'request_mute:<uuid>:<kind>'

CREATE TABLE accounts (
  account_id TEXT PRIMARY KEY CHECK (length(account_id) = 36),
  kind TEXT NOT NULL CHECK (kind IN ('PLAYER','SYSTEM')),
  name TEXT COLLATE NOCASE,
  balance INTEGER NOT NULL,
  starting_granted INTEGER NOT NULL DEFAULT 0 CHECK (starting_granted IN (0,1)),
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  CHECK (kind = 'SYSTEM' OR balance >= 0)
) STRICT;
CREATE INDEX accounts_name ON accounts(name);

CREATE TABLE ledger_tx (
  tx_seq INTEGER PRIMARY KEY AUTOINCREMENT,
  tx_id TEXT NOT NULL UNIQUE,
  type TEXT NOT NULL,
  idempotency_key TEXT NOT NULL UNIQUE CHECK (length(idempotency_key) BETWEEN 1 AND 200),
  request_hash TEXT NOT NULL,
  reason TEXT NOT NULL,
  actor_id TEXT,
  created_at INTEGER NOT NULL
) STRICT;
CREATE TABLE ledger_entry (
  entry_id INTEGER PRIMARY KEY AUTOINCREMENT,
  tx_seq INTEGER NOT NULL REFERENCES ledger_tx(tx_seq),
  account_id TEXT NOT NULL REFERENCES accounts(account_id),
  delta INTEGER NOT NULL CHECK (delta <> 0),
  balance_after INTEGER NOT NULL,
  UNIQUE (tx_seq, account_id)
) STRICT;
CREATE INDEX ledger_entry_account ON ledger_entry(account_id, entry_id);
CREATE TRIGGER ledger_tx_no_update BEFORE UPDATE ON ledger_tx BEGIN SELECT RAISE(ABORT, 'ledger is append-only'); END;
CREATE TRIGGER ledger_tx_no_delete BEFORE DELETE ON ledger_tx BEGIN SELECT RAISE(ABORT, 'ledger is append-only'); END;
CREATE TRIGGER ledger_entry_no_update BEFORE UPDATE ON ledger_entry BEGIN SELECT RAISE(ABORT, 'ledger is append-only'); END;
CREATE TRIGGER ledger_entry_no_delete BEFORE DELETE ON ledger_entry BEGIN SELECT RAISE(ABORT, 'ledger is append-only'); END;

CREATE TABLE account_week_min (
  account_id TEXT NOT NULL REFERENCES accounts(account_id),
  iso_week TEXT NOT NULL CHECK (length(iso_week) = 8),
  min_balance INTEGER NOT NULL CHECK (min_balance >= 0),
  PRIMARY KEY (account_id, iso_week)
) STRICT, WITHOUT ROWID;
CREATE TABLE interest_runs (
  iso_week TEXT PRIMARY KEY,
  started_at INTEGER NOT NULL,
  completed_at INTEGER,
  paid_count INTEGER NOT NULL DEFAULT 0,
  total_paid INTEGER NOT NULL DEFAULT 0
) STRICT;

CREATE TABLE daily_rewards (
  account_id TEXT PRIMARY KEY REFERENCES accounts(account_id),
  streak INTEGER NOT NULL CHECK (streak >= 0),
  best_streak INTEGER NOT NULL CHECK (best_streak >= streak),
  last_claim_day TEXT CHECK (last_claim_day IS NULL OR length(last_claim_day) = 10),
  total_claims INTEGER NOT NULL DEFAULT 0 CHECK (total_claims >= 0),
  grace_days INTEGER NOT NULL DEFAULT 0 CHECK (grace_days >= 0),
  updated_at INTEGER NOT NULL
) STRICT;

CREATE TABLE coinflip_challenges (
  challenge_id TEXT PRIMARY KEY,
  creator_id TEXT NOT NULL REFERENCES accounts(account_id),
  target_id TEXT REFERENCES accounts(account_id),
  acceptor_id TEXT REFERENCES accounts(account_id),
  stake INTEGER NOT NULL CHECK (stake > 0),
  creator_side TEXT NOT NULL CHECK (creator_side IN ('HEADS','TAILS')),
  state TEXT NOT NULL CHECK (state IN ('OPEN','SETTLED','CANCELLED','EXPIRED')),
  outcome TEXT CHECK (outcome IS NULL OR outcome IN ('HEADS','TAILS')),
  winner_id TEXT REFERENCES accounts(account_id),
  fee INTEGER NOT NULL DEFAULT 0 CHECK (fee >= 0),
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  resolved_at INTEGER,
  CHECK ((state = 'SETTLED') = (outcome IS NOT NULL AND winner_id IS NOT NULL AND acceptor_id IS NOT NULL)),
  CHECK ((state = 'OPEN') = (resolved_at IS NULL))
) STRICT;
CREATE INDEX coinflip_state ON coinflip_challenges(state, expires_at);

CREATE TABLE shops (
  shop_id TEXT PRIMARY KEY,
  kind TEXT NOT NULL CHECK (kind IN ('PLAYER','ADMIN')),
  owner_id TEXT UNIQUE REFERENCES accounts(account_id),
  name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 64),
  description TEXT NOT NULL DEFAULT '',
  extra_slots INTEGER NOT NULL DEFAULT 0 CHECK (extra_slots >= 0),
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  CHECK ((kind = 'PLAYER') = (owner_id IS NOT NULL))
) STRICT;
CREATE TABLE listings (
  listing_id TEXT PRIMARY KEY,
  shop_id TEXT NOT NULL REFERENCES shops(shop_id),
  item_id TEXT NOT NULL,
  item_snbt TEXT NOT NULL,
  item_data_version INTEGER NOT NULL,
  display_name TEXT NOT NULL,
  category TEXT NOT NULL,
  unit_price INTEGER NOT NULL CHECK (unit_price > 0),
  stock INTEGER CHECK (stock IS NULL OR stock >= 0),                  -- NULL = unlimited (admin shops only)
  buyback_unit_price INTEGER CHECK (buyback_unit_price IS NULL OR buyback_unit_price > 0),
  buyback_budget INTEGER CHECK (buyback_budget IS NULL OR buyback_budget >= 0),   -- NULL = unlimited
  state TEXT NOT NULL CHECK (state IN ('ACTIVE','REMOVED')),
  revision INTEGER NOT NULL CHECK (revision >= 1),
  featured_until INTEGER,
  total_sold INTEGER NOT NULL DEFAULT 0 CHECK (total_sold >= 0),
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  CHECK (state = 'ACTIVE' OR stock IS NULL OR stock = 0)
) STRICT;
CREATE INDEX listings_shop ON listings(shop_id, state);
CREATE TABLE favorite_shops (
  account_id TEXT NOT NULL REFERENCES accounts(account_id),
  shop_id TEXT NOT NULL REFERENCES shops(shop_id),
  created_at INTEGER NOT NULL,
  PRIMARY KEY (account_id, shop_id)
) STRICT, WITHOUT ROWID;
CREATE TABLE buy_orders (
  order_id TEXT PRIMARY KEY,
  buyer_id TEXT NOT NULL REFERENCES accounts(account_id),
  item_id TEXT NOT NULL,
  item_snbt TEXT NOT NULL,
  item_data_version INTEGER NOT NULL,
  display_name TEXT NOT NULL,
  category TEXT NOT NULL,
  unit_price INTEGER NOT NULL CHECK (unit_price > 0),
  quantity_total INTEGER NOT NULL CHECK (quantity_total > 0),
  quantity_filled INTEGER NOT NULL DEFAULT 0 CHECK (quantity_filled BETWEEN 0 AND quantity_total),
  escrow_remaining INTEGER NOT NULL CHECK (escrow_remaining >= 0),
  state TEXT NOT NULL CHECK (state IN ('OPEN','FILLED','CANCELLED')),
  revision INTEGER NOT NULL CHECK (revision >= 1),
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  CHECK (state = 'OPEN' OR escrow_remaining = 0)
) STRICT;
CREATE INDEX buy_orders_state ON buy_orders(state, buyer_id);

CREATE TABLE handoff_journal (
  handoff_id TEXT PRIMARY KEY,
  account_id TEXT NOT NULL REFERENCES accounts(account_id),
  direction TEXT NOT NULL CHECK (direction IN ('TO_PLAYER','FROM_PLAYER')),
  purpose TEXT NOT NULL,
  state TEXT NOT NULL CHECK (state IN ('PREPARED','COMMITTED','ABORTED','RETURNED_TO_INBOX')),
  payload TEXT NOT NULL,       -- JSON [{"inboxId":uuid|null,"itemId":s,"snbt":s,"dataVersion":n,"quantity":n}]
  applied TEXT,                -- JSON [n,...] parallel to payload; set when COMMITTED
  created_at INTEGER NOT NULL,
  resolved_at INTEGER,
  CHECK ((state = 'PREPARED') = (resolved_at IS NULL))
) STRICT;
CREATE INDEX handoff_pending ON handoff_journal(account_id, state);
CREATE TABLE inbox_items (
  inbox_id TEXT PRIMARY KEY,
  account_id TEXT NOT NULL REFERENCES accounts(account_id),
  item_id TEXT NOT NULL,
  item_snbt TEXT NOT NULL,
  item_data_version INTEGER NOT NULL,
  quantity INTEGER NOT NULL CHECK (quantity > 0),
  source TEXT NOT NULL,
  source_ref TEXT NOT NULL,
  state TEXT NOT NULL CHECK (state IN ('AVAILABLE','RESERVED','CLAIMED')),
  handoff_id TEXT REFERENCES handoff_journal(handoff_id),
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  CHECK ((state = 'AVAILABLE') = (handoff_id IS NULL))
) STRICT;
CREATE INDEX inbox_account ON inbox_items(account_id, state, created_at);

CREATE TABLE legacy_imports (
  component TEXT PRIMARY KEY CHECK (component IN ('economy','shops','playerdata','daily_rewards','transactions')),
  source_sha256 TEXT NOT NULL,
  imported_at INTEGER NOT NULL,
  report TEXT NOT NULL
) STRICT;
CREATE TABLE legacy_history (
  history_id INTEGER PRIMARY KEY AUTOINCREMENT,
  account_id TEXT NOT NULL REFERENCES accounts(account_id),
  occurred_at INTEGER NOT NULL,
  kind TEXT NOT NULL,
  amount INTEGER NOT NULL,
  description TEXT NOT NULL
) STRICT;
CREATE INDEX legacy_history_account ON legacy_history(account_id, occurred_at);
```

Invariants checked by `economy.LedgerVerifier` (startup runs 1 and 4; tests run all):
1. `SUM(accounts.balance) = 0` (MINT holds minus the money supply).
2. Every `ledger_tx` has entries with `SUM(delta) = 0` (zero-entry tx allowed only for `ADMIN_SET` no-op).
3. Every account `balance` = its latest `balance_after` (0 if none).
4. ESCROW balance = `SUM(stake)` of `OPEN` coinflips + `SUM(escrow_remaining)` of `OPEN` buy orders + `SUM(stake)` of
   `HELD` game seats. A `HELD` seat in a `SETTLED` or `REFUNDED` round is a problem too.

### 6.1 Later migrations (`Migrations.ALL[1..3]`)

Released migrations never change; a new one is appended. The V1 block above already shows `daily_rewards.grace_days`,
which V2 adds.

```sql
-- V2, "daily grace days"
ALTER TABLE daily_rewards ADD COLUMN grace_days INTEGER NOT NULL DEFAULT 0 CHECK (grace_days >= 0);

-- V3, "listing bundles and sale notices"
ALTER TABLE listings ADD COLUMN bundle_size INTEGER NOT NULL DEFAULT 1 CHECK (bundle_size >= 1);
CREATE TABLE sale_notices (
  seller_id TEXT NOT NULL REFERENCES accounts(account_id),
  listing_id TEXT NOT NULL REFERENCES listings(listing_id),
  buyer_id TEXT NOT NULL REFERENCES accounts(account_id),
  sales INTEGER NOT NULL CHECK (sales > 0),
  items INTEGER NOT NULL CHECK (items > 0),
  income INTEGER NOT NULL CHECK (income >= 0),
  last_at INTEGER NOT NULL,
  PRIMARY KEY (seller_id, listing_id, buyer_id)
) STRICT, WITHOUT ROWID;

-- V4, "game rounds and seats"
CREATE TABLE game_rounds (
  round_id TEXT PRIMARY KEY CHECK (length(round_id) = 36),
  game TEXT NOT NULL CHECK (game IN ('PIG_RACE','CONNECT_FOUR')),
  state TEXT NOT NULL CHECK (state IN ('OPEN','RUNNING','SETTLED','REFUNDED')),
  fee_bps INTEGER NOT NULL CHECK (fee_bps BETWEEN 0 AND 10000),
  fee INTEGER NOT NULL DEFAULT 0 CHECK (fee >= 0),
  result INTEGER,
  end_reason TEXT,
  created_at INTEGER NOT NULL,
  resolved_at INTEGER,
  CHECK ((state IN ('OPEN','RUNNING')) = (resolved_at IS NULL)),
  CHECK (state <> 'SETTLED' OR result IS NOT NULL)
) STRICT;
CREATE INDEX game_rounds_state ON game_rounds(state);
CREATE UNIQUE INDEX game_one_race ON game_rounds(game)
  WHERE game = 'PIG_RACE' AND state IN ('OPEN','RUNNING');

CREATE TABLE game_seats (
  round_id TEXT NOT NULL REFERENCES game_rounds(round_id),
  account_id TEXT NOT NULL REFERENCES accounts(account_id),
  seat_no INTEGER NOT NULL CHECK (seat_no >= 1),
  choice INTEGER NOT NULL,
  stake INTEGER NOT NULL CHECK (stake > 0),
  state TEXT NOT NULL CHECK (state IN ('HELD','PAID','LOST','REFUNDED')),
  payout INTEGER NOT NULL DEFAULT 0 CHECK (payout >= 0),
  moves INTEGER NOT NULL CHECK (moves >= 1),
  reason TEXT,
  told INTEGER NOT NULL DEFAULT 0 CHECK (told IN (0,1)),
  PRIMARY KEY (round_id, account_id),
  UNIQUE (round_id, seat_no),
  CHECK ((state = 'HELD') = (reason IS NULL))
) STRICT;
CREATE INDEX game_seats_held ON game_seats(state, account_id);
```
- `listings.unit_price` keeps its name and is now the **price of one purchase** of `bundle_size` items. Existing and
  legacy-imported (§9) listings get size 1, so their price does not change. `stock`, `total_sold` and
  `buyback_unit_price` stay per item, and so does everything in `buy_orders`.
- V4 stores only rounds with a stake; a free Connect four game has no row. `choice` and `result` are the pig 1..4 or the
  Connect four seat 1..2. `moves` counts every stake, top-up and take-back of a seat and is part of its ledger keys (§14).
  `reason` and `end_reason` are `EndReason` names. `told = 0` means the player still has to hear the result.
- An older database goes to version 4 in one start, after the backup `economy.sqlite.v<1|2|3>-<timestamp>.bak` (§5.2).
- Rollback of V4: a jar without V4 refuses the database. The normal way back is to keep the jar and set both games to
  `enabled: false`; recovery still refunds open rounds. To really go back to a schema 3 jar:
  1. Start the new jar once with both games off, so that no seat is `HELD`, and stop the server.
  2. Run `scripts/rollback_games.py --database <economy.sqlite> --config <config.json>`, then again with `--apply`. It refuses
     when the database is in use, a seat is `HELD`, a round is unfinished or the ledger does not add up. Otherwise it copies
     both files, drops `game_seats` and `game_rounds`, deletes version 4 from `schema_migrations` and removes the
     top-level keys `games` and `trade` from the config, because 2.3.0 refuses both. Exit 0: ready, done or nothing to do; exit 1: refused, database and config unchanged. It is safe to run again.
  3. Put the old jar back. No key has to be removed by hand.

  Ledger rows with `TRADE` and `GAME_*` types stay and are readable in an older jar. Never restore the `v3` backup for this: that undoes
  every later payment.
- Rollback of V3: a jar without V3 refuses the database and the economy stays off. Stop the server, put back a backup that jar
  can open and remove `-wal`/`-shm`. Every later economy change is lost; there is no downgrade conversion.
- V4 is the only migration of 2.4.0. Trade adds none, and 2.4.0 has no new `InboxSource`, `HandoffState` or `HandoffDirection` value, so 2.3.0 can read
  everything after the rollback of V4 below (§10.8). An unknown `InboxSource` would make a whole inbox unreadable for an older jar.

## 7. Accounts and ledger — `com.simpleeconomy.economy` (economy lane)

```java
public final class SystemAccounts {
    public static final UUID MINT   = UUID.fromString("00000000-0000-0000-0000-000000000001");  // may go negative
    public static final UUID SINK   = UUID.fromString("00000000-0000-0000-0000-000000000002");  // taxes, fees, purchases from admin shops
    public static final UUID ESCROW = UUID.fromString("00000000-0000-0000-0000-000000000003");  // coinflip and game stakes, buy orders
    public static boolean isSystem(UUID id);
}
public final class EconomyService implements SimpleEconomyAPI {
    public EconomyService(DbExecutor db, Supplier<EconomyConfig> config, Clock clock);
    public void start() throws StorageException;   // blocking: system accounts, meta.currency_decimals (insert or must equal config), invariants 1+4, cache load
    public Ledger ledger();
    public EconomyCache cache();
    public CompletableFuture<AccountResult> ensureAccount(UUID player, String name);     // login: create, rename, starting grant once
    public CompletableFuture<TransactionResult> pay(UUID from, UUID to, long amount, UUID requestId);     // TRANSFER, minPayAmount
    public CompletableFuture<TransactionResult> adminAdd(Optional<UUID> actor, UUID target, long amount, UUID requestId);
    public CompletableFuture<TransactionResult> adminRemove(Optional<UUID> actor, UUID target, long amount, UUID requestId);
    public CompletableFuture<TransactionResult> adminSet(Optional<UUID> actor, UUID target, long balance, UUID requestId);
    public CompletableFuture<List<HistoryEntry>> history(UUID account, int page);   // zero-based page; ledger then legacy_history, newest first
    public CompletableFuture<Void> refreshCache();   // queued write: reloads all accounts, swaps the cache in afterCommit (after raw-SQL imports)
}
public record AccountResult(TransactionResult.Status status, Optional<AccountSnapshot> account)
public record HistoryEntry(Optional<UUID> transactionId, String kind, long delta, OptionalLong balanceAfter, String reason,
        Optional<UUID> counterparty, long occurredAt)        // kind = TransactionType name or legacy kind
public final class LedgerVerifier { public static List<String> verify(Connection c) throws SQLException; }   // empty = consistent
public final class EconomyCache {
    public Optional<AccountSnapshot> get(UUID player);
    public Optional<AccountSnapshot> byName(String name);          // case-insensitive, last known names
    public List<AccountSnapshot> top(int limit);                    // balance desc, then accountId asc
    public long systemBalance(UUID systemAccount);
}
public final class Ledger {                                         // writer thread only, inside a Tx
    public PostResult post(Tx tx, LedgerRequest request) throws SQLException;
    public void ensureAccount(Tx tx, UUID player, Optional<String> name) throws SQLException;
    public long balance(Tx tx, UUID account) throws SQLException;
    public TransactionResult toResult(PostResult result, TransactionType type, long amount);
}
public record LedgerRequest(TransactionType type, String idempotencyKey, String reason, Optional<UUID> actor, List<Posting> postings)
public record Posting(UUID account, long delta)
public sealed interface PostResult {
    record Committed(UUID transactionId, long txSeq, Map<UUID, Long> balancesAfter, boolean replayed) implements PostResult {}
    record Rejected(TransactionResult.Status status, Optional<UUID> account) implements PostResult {}
}
```

`Ledger.post` contract:
- Postings are merged per account; non-zero sum or empty list (except `ADMIN_SET` no-op) → `IllegalArgumentException`.
- Existing `idempotency_key`: equal `request_hash` → `Committed(replayed=true)` rebuilt from stored entries; else
  `Rejected(IDEMPOTENCY_CONFLICT)`. `request_hash` = lowercase hex SHA-256 of
  `type + "\n" + sorted("<account>:<delta>\n")`.
- Debit of a missing account → `Rejected(ACCOUNT_NOT_FOUND)`; credit auto-creates a PLAYER account (`name NULL`).
- Player result < 0 → `INSUFFICIENT_FUNDS`; player credit making balance > `maxBalance` → `LIMIT_EXCEEDED`, except
  `COINFLIP_PAYOUT`, `COINFLIP_REFUND`, `BUY_ORDER_REFUND`, `GAME_PAYOUT`, `GAME_REFUND` whose only debit is ESCROW (escrowed money always returns);
  debits from a balance above `maxBalance` are allowed;
  ESCROW/SINK < 0 → `IllegalStateException` (bug). Overflow → `LIMIT_EXCEEDED`.
- A rejection writes nothing. On commit it inserts `ledger_tx`, `ledger_entry` rows, updates `accounts.balance/updated_at`,
  upserts `account_week_min` for player accounts (`iso_week` of `tx.now()` in UTC;
  `min_balance = MIN(existing, balance_before, balance_after)`, a new row starts at `MIN(before, after)`) and registers
  the cache publish hook.

Starting grant: in `ensureAccount`, if `starting_granted = 0`: post `STARTING_GRANT` MINT→player with
`startingBalance` (skipped when 0) and set `starting_granted = 1` in the same tx. Admin: `ADMIN_ADD` MINT→target,
`ADMIN_REMOVE` target→SINK (`INSUFFICIENT_FUNDS` if short), `ADMIN_SET` posts the difference against MINT/SINK. Because
that difference depends on the current balance, `ADMIN_SET` stores `request_hash` = SHA-256 of
`"ADMIN_SET\n<target>=<balance>\n"` (desired balance, not the postings). The same key with the same target and balance
replays (also after later writes or config changes); a different target or balance → `IDEMPOTENCY_CONFLICT`, including no-op sets.

## 8. Rewards — `com.simpleeconomy.rewards` (rewards lane)

```java
public final class InterestService {
    public InterestService(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config, Clock clock);
    public CompletableFuture<InterestRun> payCompletedWeek();      // previous ISO week (UTC); no back-pay of older weeks
}
public record InterestRun(String isoWeek, boolean alreadyCompleted, int paid, long totalPaid)
public final class DailyRewardService {
    public DailyRewardService(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config, Clock clock);
    public CompletableFuture<DailyClaim> claim(UUID player);
    public CompletableFuture<DailyStatus> status(UUID player);
    public static int nextStreak(DailyStatus status, DailySettings settings);
    public static boolean usesGrace(DailyStatus status, DailySettings settings);
    public static int graceAfterClaim(DailyStatus status, DailySettings settings, int streak);
    public static boolean shouldRemind(DailyStatus status, DailySettings settings);
    public static long rewardFor(int streak, DailySettings settings);   // cycleRewards[(streak - 1) % size]
}
public record DailyClaim(DailyClaim.Status status, int streak, long reward, long milestoneBonus, Optional<TransactionResult> ledger)
    enum Status { CLAIMED, ALREADY_CLAIMED, BUSY, UNAVAILABLE, FAILED }
public record DailyStatus(int streak, int bestStreak, Optional<LocalDate> lastClaimDay, LocalDate today, int graceDays)
    // legacy 4-argument constructor defaults graceDays to 0
public final class CoinflipService {
    public CoinflipService(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config, Clock clock,
                           RandomGenerator random, Consumer<CoinflipEvent> events);   // production: new SecureRandom()
    public void start() throws StorageException;     // blocking: expire+refund overdue OPEN, load cache
    public CompletableFuture<CoinflipResult> create(UUID creator, Optional<UUID> target, long stake, CoinSide side);
    public CompletableFuture<CoinflipResult> accept(UUID acceptor, UUID challengeId);
    public CompletableFuture<CoinflipResult> cancel(UUID creator, UUID challengeId);
    public CompletableFuture<Integer> expireDue();
    public List<CoinflipChallenge> openChallenges();
}
public enum CoinSide { HEADS, TAILS }
public enum CoinflipState { OPEN, SETTLED, CANCELLED, EXPIRED }
public record CoinflipChallenge(UUID challengeId, UUID creator, Optional<UUID> target, Optional<UUID> acceptor, long stake,
        CoinSide creatorSide, CoinflipState state, Optional<CoinSide> outcome, Optional<UUID> winner, long fee,
        long createdAt, long expiresAt, OptionalLong resolvedAt)
public record CoinflipResult(CoinflipResult.Status status, Optional<CoinflipChallenge> challenge, Optional<TransactionResult> ledger)
    enum Status { SUCCESS, DISABLED, INVALID_STAKE, INSUFFICIENT_FUNDS, TOO_MANY_OPEN, NOT_FOUND, NOT_OPEN,
                  NOT_ALLOWED, BUSY, UNAVAILABLE, FAILED }
public sealed interface CoinflipEvent {
    record Settled(CoinflipChallenge challenge) implements CoinflipEvent {}
    record Refunded(CoinflipChallenge challenge) implements CoinflipEvent {}
}
```

- **Interest**: for each PLAYER account, `min = account_week_min(W)` if present else balance at start of W+1
  (latest `balance_after` with `ledger_tx.created_at <` start of W+1, else 0). Skip if `min < minimumBalance` or
  disabled. Pay `min(maxPayout, basisPoints(min, rateBps, FLOOR))` MINT→player, `INTEREST`, key `interest:<player>:<W>`.
  Process in chunks of ≤ 200 accounts per write; `interest_runs` row marks start and completion. Triggered at startup and
  every 6000 ticks.
- **Daily**: day = `LocalDate.now(clock.withZone(daily.zone))`. Same day → `ALREADY_CLAIMED`; previous day →
  `streak + 1`; one missed day with `graceDays > 0` (and `resetOnMissedDay`) consumes a grace day and continues at
  `streak + 1`; otherwise `resetOnMissedDay ? 1 : streak + 1`. Every 7th streak day earns one grace day, capped at 1.
  One tx: upsert `daily_rewards`, post `DAILY_REWARD` MINT→player for `rewardFor(streak) +
  milestoneBonuses.getOrDefault(streak, 0)`, key `daily:<player>:<yyyy-MM-dd>`. If the ledger rejects the payout with
  `LIMIT_EXCEEDED` (balance at maximum), the streak and claim day are still recorded and the result is `FAILED` with the
  rejected ledger result.
- **Coinflip**: `create` = insert OPEN row + post `COINFLIP_ESCROW` creator→ESCROW in one tx.
  `accept` = one tx: `UPDATE ... SET state='SETTLED', acceptor_id, outcome, winner_id, fee, resolved_at WHERE
  challenge_id=? AND state='OPEN' AND expires_at>now` (0 rows → `NOT_OPEN`), outcome drawn from `random` inside the tx,
  post `COINFLIP_ESCROW` acceptor→ESCROW, then `COINFLIP_PAYOUT` ESCROW→winner `2*stake - fee`, ESCROW→SINK `fee`
  (`fee = basisPoints(2*stake, houseFeeBps, FLOOR)`). The creator cannot accept; a targeted challenge accepts only its
  target (`NOT_ALLOWED`). `cancel` (creator) and expiry: conditional OPEN→CANCELLED/EXPIRED + `COINFLIP_REFUND`
  ESCROW→creator. Events fire on the main thread after commit; the animation (§12.4) starts only from `Settled`, so
  the result is durable before anything is shown.

## 9. Legacy migration — `com.simpleeconomy.migration` (legacy lane, MC allowed)

```java
public final class LegacySavedDataImporter {
    public LegacySavedDataImporter(DbExecutor db, EconomyService economy, HolderLookup.Provider registries,
                                   Path worldDataDir, Supplier<EconomyConfig> config, Clock clock);
    public CompletableFuture<ImportReport> run(boolean dryRun);
}
public record ImportReport(boolean dryRun, List<ComponentReport> components, List<String> discrepancies)
public record ComponentReport(String component, boolean alreadyImported, int records, int imported, int skipped, long totalMinor)
```
Sources (`worldDataDir = <world>/data`): `simpleeconomy_economy.dat`, `simpleeconomy_shops.dat`,
`simpleeconomy_playerdata.dat`, `simpleeconomy_daily_rewards.dat`, `simpleeconomy_transactions.dat` (formats at
`git show 52a4995:src/main/java/com/simpleeconomy/data/*`). Rules: doubles → `BigDecimal.valueOf(d)` → `Money.fromDecimal`
exact, else `HALF_EVEN` with a discrepancy line; a component is skipped when its `legacy_imports` row exists; a real run
first calls `db.backup(<db>.pre-legacy-<timestamp>.bak)`; each component commits in one tx with its `legacy_imports` row.
Balances → `LEGACY_IMPORT` MINT→player, key `legacy:balance:<player>`, and `starting_granted = 1`. Shops/items → `shops`,
`listings` (ItemKey from the raw NBT via `InventoryItemCodec.encodeTag`, so stacks of missing mods are kept, never
dropped), favorites → `favorite_shops`. Daily streaks → `daily_rewards`. History → `legacy_history`.
`receivedStartingBalance` → `starting_granted = 1`. Offline-sale summaries are reported only.

## 10. Inventory handoff and inbox

### 10.1 Pure model — `com.simpleeconomy.inventory` (inventory lane)

```java
public record ItemKey(String itemId, String snbt, int dataVersion)          // opaque; equality = all fields
public record ItemLine(ItemKey item, long quantity)                        // quantity > 0
public record TakeRequest(ItemKey item, long quantity, OptionalInt preferredSlot)
public record HandoffMarker(UUID handoffId, HandoffDirection direction, List<ItemLine> lines)
public enum HandoffDirection { TO_PLAYER, FROM_PLAYER }
public enum HandoffState { PREPARED, COMMITTED, ABORTED, RETURNED_TO_INBOX }
public enum InboxSource { MARKET_PURCHASE, BUY_ORDER_FILL, LISTING_REMOVED, LISTING_WITHDRAW, HANDOFF_RETURN, LEGACY_IMPORT, ADMIN }
public enum InboxState { AVAILABLE, RESERVED, CLAIMED }
public record InboxEntry(UUID inboxId, UUID account, ItemKey item, long quantity, InboxSource source, String sourceRef,
        InboxState state, long createdAt)
public final class PersistException extends Exception

public interface PlayerInventoryPort {                    // main thread only; implemented by ui.InventoryPort
    UUID playerId();
    boolean isOnline();                                   // this instance is the live, connected player
    long count(ItemKey item);
    boolean takeAndPersist(UUID handoffId, List<TakeRequest> requests) throws PersistException;
    List<Long> giveAndPersist(UUID handoffId, List<ItemLine> lines) throws PersistException;
    List<HandoffMarker> markers();
    void clearMarker(UUID handoffId);
}

public final class HandoffService {
    public HandoffService(DbExecutor db, Executor mainThread, Clock clock, Consumer<InboxEvent> events);
    public UUID addToInbox(Tx tx, UUID account, ItemLine line, InboxSource source, String sourceRef) throws SQLException;
    public <R> CompletableFuture<DepositResult<R>> depositFromPlayer(PlayerInventoryPort player, String purpose,
            List<TakeRequest> takes, DepositEffect<R> effect);
    public <R> CompletableFuture<ExchangeResult<R>> exchange(UUID exchangeId, ExchangeSide first, ExchangeSide second,
            BooleanSupplier enterSettling, ExchangeWork<R> work);                                     // §10.7
    public CompletableFuture<ClaimResult> claim(PlayerInventoryPort player, List<UUID> inboxIds);   // empty = all AVAILABLE
    public CompletableFuture<List<InboxEntry>> inbox(UUID account);                                   // AVAILABLE, oldest first
    public CompletableFuture<RecoveryReport> recover(PlayerInventoryPort player);                     // login, inbox open
}
@FunctionalInterface public interface DepositEffect<R> {
    DepositDecision<R> apply(Tx tx, UUID handoffId, List<ItemLine> taken) throws SQLException;
}
public record DepositDecision<R>(boolean accepted, Optional<R> value)
public record DepositResult<R>(DepositResult.Status status, Optional<R> value, List<ItemLine> returnedToInbox)
    enum Status { ACCEPTED, RETURNED_TO_INBOX, ITEMS_MISSING, TOO_MUCH_DATA, PLAYER_OFFLINE, IN_PROGRESS, PERSIST_FAILED, BUSY, UNAVAILABLE, FAILED }
public record ClaimResult(ClaimResult.Status status, List<ItemLine> delivered, List<ItemLine> remaining)
    enum Status { CLAIMED, PARTIAL, NOTHING_TO_CLAIM, NO_SPACE, PLAYER_OFFLINE, IN_PROGRESS, PERSIST_FAILED, BUSY, UNAVAILABLE, FAILED }
public record RecoveryReport(int committed, int aborted, int returnedToInbox, int markersCleared)
public sealed interface InboxEvent { record ItemsAdded(UUID account, int lines, InboxSource source) implements InboxEvent {} }
```

### 10.2 Invariant and principle
Every item unit is in exactly one place: a player file, a listing's `stock`, an `AVAILABLE`/`RESERVED` inbox row, or
consumed (admin unlimited sale/buyback). **The player file is written durably before the DB commit that depends on it**,
and the player file carries a marker naming the handoff, so recovery can always decide which side won. At most one
handoff per player is in flight (`IN_PROGRESS` otherwise); `recover` skips in-flight handoffs.

### 10.3 DB → player (`claim`; every delivery goes through the inbox)
1. Write A: mark requested `AVAILABLE` rows `RESERVED` with `handoff_id`; insert journal `TO_PLAYER/PREPARED` with payload.
2. Main thread: offline → write `ABORTED` (rows back to `AVAILABLE`). Else `applied = giveAndPersist(id, lines)`: inserts what
   fits (never drops), stores marker `{id, TO_PLAYER, applied}`, writes the player file durably. `PersistException` → adapter
   already rolled memory back → write `ABORTED`.
3. Write B (conditional `WHERE state='PREPARED'`): fully applied rows → `CLAIMED`; partly applied → `quantity -= applied`,
   `AVAILABLE`, `handoff_id NULL`; untouched → `AVAILABLE`; journal `COMMITTED`, `applied` stored. Then main thread
   `clearMarker(id)`.

### 10.4 Player → DB (`depositFromPlayer`: listing stock, restock, buy-order fill, buyback)
0. `ItemDataLimits.accepts` (2.4.0): at most 60,000 bytes of modified UTF-8 per item text and 256 KiB for all lines
   together. Over it: `TOO_MUCH_DATA`, with no journal and no item touched; the market passes it on as
   `MarketStatus.TOO_MUCH_DATA`. The marker stores the text as an NBT string, which ends at 65,535 bytes. Above that, a
   crash between the player file and write B could not bring the item back. Items already in shops or inboxes are not checked.
1. Write A: insert journal `FROM_PLAYER/PREPARED` with the requested lines.
2. Main thread: `takeAndPersist(id, takes)` removes exactly the requested items (never from the cursor stack), stores marker
   `{id, FROM_PLAYER, taken}`, writes the player file durably. `false` → write `ABORTED`, `ITEMS_MISSING`.
3. Write B (conditional on `PREPARED`): `effect.apply(tx, id, taken)`. Accepted → journal `COMMITTED`. Not accepted →
   `addToInbox(..., HANDOFF_RETURN, id)` for every line, journal `RETURNED_TO_INBOX`. An effect must decide rejection
   before writing anything. Then main thread `clearMarker(id)`. A `BUSY` B is retried on the next main-thread tick, up to
   5 times, then left to recovery.

### 10.5 Recovery (`recover`, called after login and when the inbox opens)
For each `PREPARED` journal row of the player not in flight, and each marker:

| journal | marker | action |
|---|---|---|
| TO_PLAYER PREPARED | present | B with marker's `applied` → `COMMITTED` |
| TO_PLAYER PREPARED | absent | → `ABORTED`, rows `AVAILABLE` |
| FROM_PLAYER PREPARED | present | marker lines → inbox `HANDOFF_RETURN`, → `RETURNED_TO_INBOX` (effect is never replayed) |
| FROM_PLAYER PREPARED | absent | → `ABORTED` |
| none | FROM_PLAYER present | insert journal `RETURNED_TO_INBOX` + inbox rows (PK makes it idempotent) |
| terminal | present | `clearMarker` |

### 10.6 MC adapter — `ui/Inventory*.java` (inventory lane)
```java
public final class InventoryPort implements PlayerInventoryPort { public static InventoryPort of(ServerPlayer player); }
public final class InventoryItemCodec {
    public static ItemKey encode(ItemStack stack, HolderLookup.Provider registries);   // count forced to 1
    public static ItemKey encodeTag(CompoundTag rawItemTag, int dataVersion);         // no registry decode; count forced to 1
    public static ItemStack decode(ItemKey key, HolderLookup.Provider registries, int count) throws ItemDecodeException; // DataFixer upgrade when dataVersion is older
    public static String displayName(ItemKey key, HolderLookup.Provider registries);
}
public final class ItemDecodeException extends Exception          // ui package; undecodable rows are kept, shown as "Unknown item"
public final class InventoryEvents {
    public static void onClone(PlayerEvent.Clone e);              // NeoForge only; copies marker tag, all clone reasons
    public static void initialize();                              // Fabric only; registers the marker data attachment
}
```
- `snbt` = `ItemStack.save(registries)` with `count` 1, rendered as compact SNBT with recursively sorted keys
  (deterministic for equal stacks); `itemId` = registry id; `dataVersion` = current world data version.
- Markers (`"simpleeconomy:handoffs"`, list of `{id, dir, lines}`) persist with the player data across saves and respawns.
  NeoForge: `player.getPersistentData()`, copied in `onClone`. Fabric: a persistent data attachment, copied on death.
- Durable save: `player.saveWithoutId(new CompoundTag())` → `NbtIo.writeCompressed` to
  `<world>/playerdata/<uuid>.dat.se-tmp`, `FileChannel.force(true)`, `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)` onto
  `<uuid>.dat` (`server.getWorldPath(LevelResource.PLAYER_DATA_DIR)`). On any failure undo the in-memory change exactly and
  throw `PersistException`. No access transformer or mixin is needed.

### 10.7 Exchange between two players (`exchange`, 2.4.0)
```java
public record ExchangeSide(PlayerInventoryPort player, List<TakeRequest> takes) {}              // takes may be empty
public interface ExchangeWork<R> {
    Optional<R> check(Tx tx) throws SQLException;                          // before anything is taken; a value rejects; no writes
    Optional<R> settle(Tx tx) throws SQLException;                         // moves the coins; must reject before it writes
}
public record ExchangeResult<R>(Outcome outcome, Cause cause, Optional<R> rejection, boolean deliverNow,
        List<UUID> firstInbox, List<UUID> secondInbox) {
    enum Outcome { DONE, NOTHING_MOVED, RETURNED, UNRESOLVED }
    enum Cause { NONE, REJECTED, GATE, IN_PROGRESS, ITEMS_MISSING, PERSIST_FAILED, BUSY, UNAVAILABLE, FAILED }
}
```
Two ordinary `FROM_PLAYER` journals and one transaction that settles both. The future never fails.

| Step | Thread | What happens |
|---|---|---|
| Lock | main | Both accounts in flight, else `NOTHING_MOVED/IN_PROGRESS`. An offer over the limits of §10.4 is `GATE` |
| A | DB | `work.check`, then always two `PREPARED` journals, purpose `trade:<exchangeId>`. No items on a side: payload `[]` |
| Take | main, one task | `enterSettling`, then `takeAndPersist` for each side with items. False: both `ABORTED`, `NOTHING_MOVED/GATE` |
| B | DB, one tx | Both journals must be `PREPARED`. `work.settle`, inbox rows for the other player, both `COMMITTED`. Rejected: each side's items to its own inbox and `RETURNED_TO_INBOX`; no items: `ABORTED` |
| Clean | main | Clear the markers, release the locks, complete the result |

- Received rows have source `HANDOFF_RETURN`, reference `trade:<exchangeId>` and a fixed id made from the exchange id, side
  and index. A normal return has a bare handoff id there; that is how `/inbox` shows `From: Trade`.
- `firstInbox` and `secondInbox` are the rows that now belong to that player: received after `DONE`, their own after
  `RETURNED`. The caller delivers them with `claim`, and only with `deliverNow`.
- A write without a sure answer is never called failed. The journals decide: both `COMMITTED` is `DONE` without
  `deliverNow`, both `PREPARED` is returned. In these cases the markers stay, because the commit may not be on disk yet.
- `UNRESOLVED`: items left an inventory and the end is not known yet. They are safe in journal and marker, and `recover`
  finishes it when the inbox opens or at the next login. Never tell a player that such a trade was cancelled.

### 10.8 Crash and rollback of an exchange
Recovery is the `recover` of §10.5, for each player separately; one may log in months before the other.

| Crash after | On disk | Recovery | Result |
|---|---|---|---|
| Lock, or while the offers are edited | nothing | none | Nothing moved |
| A | 2 `PREPARED`, no markers | both `ABORTED` | Nothing moved |
| First player file | first has a marker | first: own inbox; second: `ABORTED` | All back, no coins moved |
| Second player file | both markers | both to own inbox | All back, no coins moved |
| Take, a side without items | `PREPARED` with `[]`, no marker | that side `ABORTED` | No coins moved |
| B, also when it reported an error | both `COMMITTED`, markers | markers cleared | Done: items in inbox, coins moved |
| Clean, or during delivery | as after a purchase | `claim` recovery (§10.5) | Done: items in inventory or inbox |

One side can never be paid without the other: B is one transaction, and both player files are on disk before it.

**Old jar.** 2.3.0 recovers every row of this table: journals, markers and inbox rows are the old format. No database
restore. Run `scripts/rollback_games.py` first (§6.1): it undoes schema version 4 and removes `trade` and `games` from
`config.json`, or the economy stays off (§4). Received items show `From: Handoff return` there, and `request_mute:`
rows are ignored and kept.

**Not covered**, the same as for the market and vanilla:
- World and player files are saved at different times. After a crash an older chest can still hold an item that its owner
  already took out and traded.
- A backpack that keeps its content outside the item moves once, with its id. After a crash that content can be as old as
  the last world save.

## 11. Market — `com.simpleeconomy.market` (market lane)

```java
public final class MarketService {
    public MarketService(DbExecutor db, EconomyService economy, HandoffService handoffs, Supplier<EconomyConfig> config,
                         Clock clock, Consumer<MarketEvent> events, Predicate<ItemKey> singleStack);
    // The same without singleStack treats every item as stackable: nothing is a one-off.
    public void start() throws StorageException;          // closes exhausted one-offs, then loads
    public MarketView view();
    public boolean isOneOff(ListingRecord listing);       // 2.5.0
    public CompletableFuture<MarketResult<ShopRecord>> openShop(UUID owner, String name);          // idempotent create
    public CompletableFuture<MarketResult<ShopRecord>> renameShop(UUID owner, String name);
    public CompletableFuture<MarketResult<ShopRecord>> buyExtraSlot(UUID owner, UUID requestId);
    public CompletableFuture<MarketResult<ListingRecord>> createListing(PlayerInventoryPort seller, ItemKey item,
            String displayName, MarketCategory category, long quantity, long price, long bundleSize);
    public CompletableFuture<MarketResult<ListingRecord>> restock(PlayerInventoryPort seller, UUID listingId, long quantity);
    public CompletableFuture<MarketResult<ListingRecord>> changeTerms(UUID actor, UUID listingId, long expectedRevision,
            long price, long bundleSize);
    public CompletableFuture<MarketResult<ListingRecord>> withdrawStock(UUID actor, UUID listingId, long quantity);   // to inbox
    public CompletableFuture<MarketResult<ListingRecord>> removeListing(UUID actor, UUID listingId, long expectedRevision);
    public CompletableFuture<MarketResult<ListingRecord>> feature(UUID owner, UUID listingId, UUID requestId);
    public CompletableFuture<MarketResult<Purchase>> purchase(UUID buyer, UUID listingId, long expectedRevision,
            long expectedPrice, long expectedBundleSize, long purchases, UUID requestId);
    public CompletableFuture<MarketResult<List<SaleNotice>>> claimSaleNotices(UUID seller);       // read + delete, one tx
    public CompletableFuture<MarketResult<Boolean>> restoreSaleNotices(UUID seller, List<SaleNotice> notices);
    public CompletableFuture<MarketResult<Boolean>> setFavorite(UUID player, UUID shopId, boolean favorite);
    public CompletableFuture<MarketResult<BuyOrderRecord>> placeBuyOrder(UUID buyer, ItemKey item, String displayName,
            MarketCategory category, long quantity, long unitPrice);
    public CompletableFuture<MarketResult<BuyOrderRecord>> fillBuyOrder(PlayerInventoryPort seller, UUID orderId,
            long expectedRevision, long expectedUnitPrice, long quantity);
    public CompletableFuture<MarketResult<BuyOrderRecord>> cancelBuyOrder(UUID buyer, UUID orderId);
    public CompletableFuture<MarketResult<ShopRecord>> createAdminShop(UUID admin, String name);
    public CompletableFuture<MarketResult<ListingRecord>> upsertAdminListing(UUID admin, UUID shopId, Optional<UUID> listingId,
            long expectedRevision, ItemKey item, String displayName, MarketCategory category, OptionalLong stock,
            long price, long bundleSize, OptionalLong buybackUnitPrice, OptionalLong buybackBudget);   // expectedRevision ignored on create
    public CompletableFuture<MarketResult<Buyback>> sellToBuyback(PlayerInventoryPort seller, UUID listingId,
            long expectedRevision, long expectedBuybackUnitPrice, long quantity);
    public record SaleNotice(UUID listingId, String displayName, UUID buyerId, Optional<String> buyerName, long sales,
            long items, long income, long lastAt)
}
public interface MarketView {
    Page<ListingRecord> search(MarketQuery query);
    Page<ListingGroup> searchGroups(MarketQuery query, Predicate<ListingRecord> oneOff);   // 2.5.0
    Optional<ShopRecord> shop(UUID shopId);
    Optional<ShopRecord> shopOf(UUID owner);
    List<ShopRecord> shops();
    Optional<ListingRecord> listing(UUID listingId);
    List<ListingRecord> listingsOf(UUID shopId);          // ACTIVE
    List<ListingRecord> featured(long now);
    List<BuyOrderRecord> openBuyOrders();
    Set<UUID> favorites(UUID player);
}
public record MarketQuery(UUID viewer, Optional<MarketCategory> category, String search, MarketSort sort,
        Optional<UUID> shopId, boolean favoritesOnly, boolean featuredOnly, int page, int pageSize)   // without featuredOnly: false
public record ListingGroup(List<ListingRecord> listings) {   // never empty
    public ListingRecord lead();                          // first in search order
    public boolean hasVariants();                         // more than one listing
    public OptionalLong stock();                          // sum over the listings; empty = unlimited
}
public record Page<T>(List<T> items, int page, int pageCount)
public record ShopRecord(UUID shopId, ShopKind kind, Optional<UUID> owner, String name, String description, int extraSlots,
        long createdAt, long updatedAt)
public record ListingRecord(UUID listingId, UUID shopId, ItemKey item, String displayName, MarketCategory category,
        long price, long bundleSize, OptionalLong stock, OptionalLong buybackUnitPrice, OptionalLong buybackBudget,
        ListingState state, long revision, OptionalLong featuredUntil, long totalSold, long createdAt, long updatedAt) {
    public OptionalLong purchasesLeft();                  // stock / bundleSize; empty = unlimited
    public boolean soldOut();                             // purchasesLeft == 0
}
public record BuyOrderRecord(UUID orderId, UUID buyer, ItemKey item, String displayName, MarketCategory category,
        long unitPrice, long quantityTotal, long quantityFilled, long escrowRemaining, BuyOrderState state, long revision,
        long createdAt, long updatedAt)
public record Purchase(UUID listingId, long quantity, long totalPrice, long tax, List<UUID> inboxIds, TransactionResult ledger)
public record Buyback(UUID listingId, long quantity, long totalPaid, TransactionResult ledger)
public record MarketResult<T>(MarketStatus status, Optional<T> value)   // on STALE_TERMS/OUT_OF_STOCK value = current record
public enum MarketStatus { SUCCESS, NOT_FOUND, NOT_OWNER, STALE_TERMS, OUT_OF_STOCK, INSUFFICIENT_FUNDS, LIMIT_EXCEEDED,
    NO_FREE_SLOT, FEATURE_LIMIT, BUDGET_EXHAUSTED, ITEMS_MISSING, TOO_MUCH_DATA, INVALID, DISABLED, IN_PROGRESS, BUSY, UNAVAILABLE, FAILED }
public enum ShopKind { PLAYER, ADMIN }
public enum ListingState { ACTIVE, REMOVED }
public enum BuyOrderState { OPEN, FILLED, CANCELLED }
public enum MarketSort { NEWEST, PRICE_LOW, PRICE_HIGH, NAME, BEST_SELLING }
public enum MarketCategory { BUILDING, NATURE, REDSTONE, TOOLS, COMBAT, FOOD, BREWING, ENCHANTING, INGREDIENTS, MISC }
public sealed interface MarketEvent {
    record Sale(UUID seller, UUID buyer, UUID listingId, String displayName, long quantity, long netIncome) implements MarketEvent {}
    record BuyOrderFilled(UUID buyer, UUID orderId, String displayName, long quantity) implements MarketEvent {}
}
```

Rules:
- Listing IDs are stable. `revision` increments on price, bundle size, buyback, stock-mode, item or state changes, **not**
  on stock or `total_sold` changes, except in admin shops, where a sale or buyback that moves limited stock or budget does
  too. `purchase`/`fillBuyOrder`/`sellToBuyback` succeed only if revision, price and (purchase) bundle size equal the
  expected values (else `STALE_TERMS`). Stock is decremented with `UPDATE ... SET stock = stock - ? WHERE listing_id = ?
  AND revision = ? AND unit_price = ? AND bundle_size = ? AND state = 'ACTIVE' AND (stock IS NULL OR stock >= ?)`.
- Bundles: a listing sells `bundleSize` items for `price`, and `purchases` counts how many times. `items = bundleSize *
  purchases`, `total = price * purchases`. Money is never calculated from a per-item price, so only the tax is rounded.
  `stock`, `totalSold`, `Purchase.quantity`, `MarketEvent.Sale.quantity`, inbox, restock and withdraw count **items**.
- Purchase, one tx: stock debit, `total_sold += items`, ledger, `addToInbox(buyer, MARKET_PURCHASE, listingId)`. Player
  shop: buyer −total, seller +(total − tax), SINK +tax, `tax = basisPoints(total, salesTaxBps, FLOOR)`, and the sale
  notice. Admin shop: buyer −total, SINK +total. Key `market:purchase:<requestId>`; the same call again is `SUCCESS` with
  empty `inboxIds` and no second charge, item or notice. Own listing → `INVALID`. The UI then calls `handoffs.claim` for
  the returned `inboxIds` when the buyer is online.
- Limits of listing calls:

  | Case | Status |
  |---|---|
  | `price`, `bundleSize`, `purchases` or `quantity` ≤ 0; `createListing` with `quantity < bundleSize` | `INVALID` |
  | `price > maxUnitPrice`; `bundleSize` or `items > maxListingStock`; `items` or `total` overflows | `LIMIT_EXCEEDED` |
  | `items > stock` (never a partial purchase) | `OUT_OF_STOCK` |
  | `buybackUnitPrice * bundleSize > price` or overflow, on admin save and on every buyback | `INVALID` |

- Stock need not be a multiple of `bundleSize`: 70 items of size 16 are 4 purchases. A rest below one purchase stays in
  stock, sold out until restocked, and can be withdrawn. A new size above the stock is allowed and is sold out too.
- `changeTerms` sets price and size together; equal terms are `SUCCESS` without a new revision.
- Size-one overloads without a bundle size (`createListing`, `changePrice`, `purchase`, `upsertAdminListing`) create size 1.
  On an existing listing of another size they change nothing and answer `STALE_TERMS`, so a per-item price never buys or
  reprices a bundle.
- `PRICE_LOW`/`PRICE_HIGH` sort by `price`, the number on the card, not by the price per item.
- Sale notices: one `sale_notices` row per seller, listing and buyer, added to in the purchase tx; player shops only.
  `sales` counts `purchase` calls, `items` items, `income` is after tax, `last_at` is the newest sale. A claim returns the
  rows by income, highest first, with the names of that moment; any status but `SUCCESS` leaves them stored. Restore a
  claimed list at most once, and only if the seller left before the message was sent: it adds to rows written since. A
  crash between claim and message loses the message, never money or items.
- Slots: `ACTIVE` player listings ≤ `baseSlots + extra_slots`, `extra_slots ≤ maxExtraSlots`; slot purchase player→SINK
  `extraSlotPrice`, key `shop:slot:<requestId>`. Featured: player→SINK `featuredPrice`, `featured_until = now +
  featuredDurationSeconds*1000`, at most `maxFeaturedListings` concurrently featured, key `shop:feature:<requestId>`.
- `createListing`/`restock`/`fillBuyOrder`/`sellToBuyback` use `depositFromPlayer`; the effect re-checks terms and stock
  limits (`maxListingStock`) in the tx and rejects (→ items to inbox) when stale.
- Remove listing: remaining stock → owner inbox `LISTING_REMOVED`, `stock = 0`, `REMOVED`. Withdraw: inbox `LISTING_WITHDRAW`.
- Buy orders: place = insert + `BUY_ORDER_ESCROW` buyer→ESCROW `unitPrice*quantity`, key `order:<orderId>:escrow`, at most
  `maxOpenBuyOrders` OPEN per buyer. Fill: ESCROW −`q*unitPrice`, seller +(that − tax), SINK +tax, items → buyer inbox
  `BUY_ORDER_FILL`, key `order:<orderId>:fill:<handoffId>`. Cancel: escrow remainder ESCROW→buyer, key `order:<orderId>:refund`.
- Buyback: MINT→seller `q*buybackUnitPrice`, budget −= paid (`BUDGET_EXHAUSTED` if short), limited stock += q, unlimited
  → items consumed. Key `market:buyback:<handoffId>`.
- Search: case-insensitive substring of `displayName` or `itemId`; favorites filter uses `favorite_shops`; featured first
  within `NEWEST`. Admin operations trust the caller to have checked `Permissions.ADMIN_SHOP`.
- Search order (2.5.0): sold out listings come last in every sort, except when `shopId` is the viewer's own shop.
  `featuredOnly` ignores `sort`: the longest featured first, then the sold out ones.

**One-offs (2.5.0).** A listing is a one-off when all of these hold: player shop, `bundleSize` 1, no buyback,
`stock + totalSold <= 1`, and `singleStack` matches its item. The rule reads only the current row; no column marks it.
- `singleStack` is `ui.SingleStackItems`: it decodes the item with the server's registries and compares the max stack size
  with 1. An item that cannot be decoded, such as one of a removed mod, does not match. It also runs on the writer thread.
- Buying or withdrawing the item sets `state = REMOVED` and raises `revision` in the same tx. The replay check of
  `purchase` comes first, so a repeated request still answers `SUCCESS`. A later buyer gets `STALE_TERMS`.
- `changeTerms` to `bundleSize` 1 closes a listing that is an exhausted one-off after it, in the same tx, and answers
  `SUCCESS` with the `REMOVED` record.
- `restock` and a `bundleSize` above 1 answer `INVALID`. A restock that finds a one-off only in the tx returns the taken
  items to the inbox. Price changes, featuring and removing work as before.
- Several identical unstackable items in one listing are an ordinary listing. Limit: because only the row counts, such a
  listing becomes a one-off when withdrawals bring `stock + totalSold` down to 1 or less.
- `start()` closes every `ACTIVE` one-off with stock 0 and logs how many. It changes only `state` and `revision` of those
  rows: no items, coins, inbox rows or stored item text. Running it again changes nothing. There is no migration.
- `searchGroups` filters and sorts first, then puts available one-offs with the same shop, item id and price in one group at
  the place of the first, and only then makes pages. Every listing keeps its own record, price and purchase. The viewer's
  own shop is never grouped, and `listingsOf` is unchanged.

## 12. UI — `com.simpleeconomy.ui` (MC; vanilla containers only, no client mod, no mixins)

### 12.1 Framework (menus lane)
```java
public interface MenuView {
    Component title();
    int rows();                                           // 1..6
    void draw(MenuCanvas canvas);                         // main thread
    default void clickPlayerInventory(MenuClick click) {}
    default void closed(ServerPlayer player) {}
}
public interface MenuCanvas {
    void set(int slot, ItemStack icon, Consumer<MenuClick> onClick);
    void set(int slot, ItemStack icon);
    void fill(ItemStack filler);
    ServerPlayer viewer();
}
public record MenuClick(ServerPlayer player, int slot, ClickKind kind)
public enum ClickKind { LEFT, RIGHT, SHIFT_LEFT, SHIFT_RIGHT }
public final class ServerMenu extends ChestMenu {
    public static void open(ServerPlayer player, MenuView view);   // redraws in place if same rows and title, else reopens
    public static void redraw(ServerPlayer player);                // no-op unless a ServerMenu is open
    public MenuView view();
}
public final class AnvilInputMenu {
    public static void open(ServerPlayer player, Component title, String initialText,
                            Function<String, Optional<Component>> validator,    // error text or empty when valid
                            Consumer<String> onSubmit, Runnable onCancel);      // zero XP cost
}
public final class Icons {
    public static ItemStack button(ItemLike item, Component name, List<Component> lore);
    public static ItemStack head(UUID owner, String name, Component title, List<Component> lore);   // cached ResolvableProfile
    public static ItemStack filler();
}
public final class Feedback {
    public static void success(ServerPlayer p, Component msg);
    public static void error(ServerPlayer p, Component msg);
    public static void info(ServerPlayer p, Component msg);
    public static void actionBar(ServerPlayer p, Component msg);
    public static void click(ServerPlayer p);
}
```
`ServerMenu.clicked` cancels everything except `PICKUP` mapped to `ClickKind.LEFT`/`RIGHT`; shift-click (`QUICK_MOVE`),
swap, clone, throw, quick-craft (drag) and pickup-all are refused and resynced. The one exception is a transaction button
(§12.5), registered with `ShopView.transactionButton(int slot, String action, List<Component> details, Runnable confirm)`:
it runs `confirm` on a left `QUICK_MOVE` and never on `PICKUP`. `stillValid` checks the player is alive and connected; the
carried stack is never touched. Async results re-enter through the main thread, check `player.hasDisconnected()` and the
open view, then `redraw`.

### 12.2 Entry points (static, main thread)
| Class | Method | Lane |
|---|---|---|
| `HubScreen` | `open(ServerPlayer)` — `/menu`, `/economy` | hub |
| `DailyScreen` | `open(ServerPlayer)` — `/daily` | hub |
| `CoinflipLobbyScreen` | `open(ServerPlayer)` — `/coinflip` | hub |
| `GamesLobbyScreen` | `open(ServerPlayer)` — `/games`, hub slot 16 | games |
| `FourInviteScreen` | `open(ServerPlayer)` — `/connect4` without a running game | games |
| `CoinflipAnimator` | `play(MinecraftServer, CoinflipChallenge)`, `tick(MinecraftServer)` | hub |
| `MarketScreen` | `open(ServerPlayer)` — `/shops`; `openShop(ServerPlayer, UUID shopId)` — `/shop <player>` | shopui |
| `ShopManageScreen` | `open(ServerPlayer)` — `/shop` | shopui |
| `InboxScreen` | `open(ServerPlayer)` — `/inbox` | shopui |
| `TradeSessions` | an instance, `EconomyRuntime.trades()`: `request(sender, target)`, `open(player)`, `cancel(player)` — `/trade` (§13.6) | trade |
| `MarketCategories` | `MarketCategory classify(ItemStack)` | shopui |

### 12.3 Screens
Shop UI: browse/featured/favorites/categories/sort, anvil search and rename, confirm buy preset/custom with stale-terms
re-confirm (show the new price; a new bundle size goes back to the listing), selling, slots, featuring, admin listings and
buyback, buy orders, inbox claim single/all. Each confirm screen creates one `requestId` reused on repeated clicks. Texts
and slots of the listing menus: §12.5.

### 12.4 Hub, daily, coinflip
Hub links all screens; slot 16 is `Games` (§16.4), which leads to the Coinflip lobby. Daily shows the cycle calendar from `DailySettings` + `DailyStatus`. Coinflip lobby lists
`openChallenges()`; `CoinflipAnimator.play` is invoked from `CoinflipEvent.Settled` only, animates over
`animationTicks` on the server tick, then shows the already-settled result with chat (clickable rematch) and ActionBar.

### 12.5 Listing menus on the wire (shared with Better-UI 3.5.0)
Better-UI reads titles, row counts, slots, names and lore; there is no hidden data tag. The same text must be clear in a
plain chest. Slots count from 0. Server strings come from `ui.ListingText`.

**Listing icon.** Every icon of a stored listing (market and shop grids, slot 4 of `Listing` and `Manage listing`, buy
confirm) has these lines after the item's own lore, in this order:

| Line | Size 1 | Size 16 |
|---|---|---|
| Price | `Price: 20 coins each` | `Price: 20 coins for 16 items, 1.25 coins each` |
| Marker, always sent | `Per purchase: 1 item` | `Per purchase: 16 items` |
| Stock, in items | `Stock: 28`, `Stock: 0`, `Stock: Unlimited` | the same |
| Only if 0 < stock < size | - | `Sold out: 12 left, a purchase needs 16` |
| Only with buyback | `Buys at: 1 coin` | `Buys at: 1 coin per item` |
| Only on a group (2.5.0) | `Variants: 3` | - |
| Only on a one-off (2.5.0), never in a buy confirm | `Sold one at a time` | - |
| Then as before | `Shop: `, `Sold: `, `Featured`, `Click to ...` | the same |

- Amount: the icon count is `bundleSize` if that fits the item's max stack size, else 1. It is never stock and never
  clamped (128 is not shown as 64); the marker has the real number.
- Money is `Money.format` with the server's currency (`20 coins`, `$20`, `1,250 coins`). The client shows it as it is and
  never calculates with it. Item and purchase counts are plain digits without grouping: `1 item`, `1250 items`.
- Price per item is display only: exact `1.25 coins each`; not exact, rounded half up to the smallest coin,
  `about 3.33 coins each`; rounded to zero `under 0.01 coins each`.
- Every price line matches `Price: (.+) each`: Better-UI 3.4.0 and older hide a listing without it.
- Better-UI reads `You get:`, `Total:`, `Cost:` and `Now:` as money and `4/16` as a progress bar, so an item count never
  uses those forms.

**Reading an icon**
1. Search the price line from the last lore line up; the item's own lore above it can look the same. The facts follow it.
2. With `Per purchase: N`, N = 1: the price is the text before ` each`. N > 1: the price is the text before the last
   ` for N items, `; the price per item is the text after it, without ` each`.
3. Without `Per purchase:` the server is 2.1.0 or older: the price is per item, the size is 1, and the icon count is
   **stock**, so do not draw it.
4. Sold out = numeric stock < N.

**`Listing`, 4 rows**

| Slot | Content |
|---|---|
| 4 | Listing icon. New buy view only with the marker |
| 10, 11, 12 | `Buy 16 items`, lore `Total: 20 coins`. Size 1: 1/16/64 purchases, else 1/2/4 |
| 13 | `Buy another amount`; the prompt counts purchases, up to what stock, balance and limits allow |
| 19-23 | Selling back, per item, as before |

An option that is not possible is gray dye with the same name, its `Total:` and one reason: `Unavailable: only 12 in stock`,
`none in stock`, `at most 64 items at once`, `you need 5 coins more` or `the total is too large`. The buy confirm adds
`Buying: 32 items (2 purchases)` (size 1: `Buying: 2 items`), `Total:` and `Balance:`.
Servers up to 2.1.0 send `Buy N` with `Total:`, `Not enough stock for N` and `Buy custom amount`; there N is items.

**One-offs, new in 2.5.0.** `Sold one at a time` after the price line of slot 4 marks a one-off in `Listing` and
`Manage listing`. A slot that is not named here is empty.

| Menu | Slots |
|---|---|
| Market and shop grids | One icon per group: the first listing's item, `Stock:` is the sum, `Featured` if one of them is |
| `Choose a variant`, 6 rows | 0-35 one listing icon each, 45 `Previous page`, 46 `Back`, 49 `Balance: `, 53 `Next page` |
| `Listing` | 10 `Buy 1 item` with `Total:`, or gray with its reason. No 11, 12, 13 |
| `Manage listing` | 16 `Change price`, 19 `Withdraw 1 item`, 25, 27 and 34 as before. No 10-14, 18, 20-23 |
| `Sell an item` | 13 `Items per purchase: 1` and 31 `Put in stock: 1 item`, both gray with `Unavailable: sold one at a time`. No 10, 11, 15, 16, 28, 29, 33-35 |

- The buy confirm leaves the line out: Better-UI, also 4.0.1 and older, shows a line it does not know there as a red warning.
- A click on a group opens `Choose a variant` if at least one of its listings still has the drawn id and revision. A click
  on a variant or a single one-off opens that listing only if both are unchanged. Otherwise the player gets
  `No longer available` in chat and the menu is drawn again. Other listings open with their current terms, as before.
- In `Choose a variant` a stale listing becomes a barrier named `No longer available` in its own slot, so no other item
  moves under the cursor.
- After the item is bought or withdrawn, the player goes back to the menu before the listing.
- `Sell an item` uses this layout when the chosen item does not stack and the player has at most one exact copy. Size and
  stock go back to 1. With more exact copies it is the ordinary layout.
- Better-UI 4.0.1 and older: the names above are ones it already reads, and it leaves out empty slots. The two new lines are
  only in the tooltip, and `Choose a variant` has the ordinary menu layout. Adding stock shows `Not possible right now`.
- An older server sends neither line nor `Choose a variant`; then every listing is ordinary.

**`Manage listing`, 4 rows:** 16 `Change price`, lore `Now: 20 coins for 16 items` (size 1: `Now: 20 coins each`);
18 `Items per purchase: 16`. Restock and withdraw count items.

**`New admin listing`, `Edit admin listing`, 5 rows:** 22 `Items per purchase: 16`. Buyback price stays per item.

**`Sell an item`, 6 rows** (4 rows up to 2.1.0; the client keeps both layouts)

| Slot | Content |
|---|---|
| 4 | Chosen item, count as on a listing icon, no listing lines |
| 10, 11, 13, 15, 16 | `-16`, `-1`, `Items per purchase: 16` (type), `+1`, `+16`; starts at 1 |
| 20, 22, 24 | Price down, `Price per purchase: 20 coins` (type; `not set` at first), price up |
| 28, 29, 31, 33, 34, 35 | `-10`, `-1`, `Put in stock: 64 items` (type), `+1`, `+10`, `All (64)`; steps are **items** |
| 40 | Category |
| 45 | Back |
| 49 | Transaction button (below), or gray `List for sale` with what is missing or too low |

Client table: `....C....`, `.CC.C.CC.`, `..C.C.C..`, `.CC.C.CCC`, `....C....`, `K...K....`. Stock keeps exactly the typed number;
listing needs at least one full purchase. Lore of 49 after the transaction marker: `Buyers pay 20 coins and get 16 items.`,
then `You put in 64 items = 4 purchases.` or `You put in 70 items = 4 purchases, 6 items left over.`, then gross, tax and
net of the whole purchases.

**Transaction buttons**, new in 2.2.0. The button that settles money or items needs an explicit left shift-click:

| Title | Rows | Slot | First lore line | Label in Better-UI 3.5.0 |
|---|---|---|---|---|
| `Confirm purchase` | 3 | 11 | `Shift-click to buy` | `Confirm` |
| `Confirm sale` | 3 | 11 | `Shift-click to sell` | `Confirm` |
| `Buy a slot?` | 3 | 11 | `Shift-click to buy a slot` | `Confirm` |
| `Feature listing?` | 3 | 11 | `Shift-click to feature listing` | `Confirm` |
| `Cancel buy order?` | 3 | 11 | `Shift-click to cancel buy order` | `Confirm` |
| `Remove listing?`, own listing | 3 | 11 | `Shift-click to remove listing` | `Confirm` |
| `Sell an item` | 6 | 49 | `Shift-click to list for sale` | `List for sale` |
| `New buy order` | 4 | 31 | `Shift-click to place buy order` | `Place buy order` |

- Marker: the button name is exactly `Shift-click` **and** the first lore line starts with the text above. Quantity and
  price may follow on that line, as in `Shift-click to place buy order: 5 items for 100 coins`. The usual summary lines
  come after it.
- Server: only a left `QUICK_MOVE` on a live, enabled button settles, once. Any other click changes nothing; an ordinary
  click shows the same instruction. The server decides by how the button is registered, never by its text.
- Only an enabled button has the marker. `Processing...`, gray buttons, `Cancel`, `Back`, the admin `Remove listing?` and
  every other button keep their own name and the ordinary click.
- Better-UI 3.5.0: with the marker in one of these titles and slots, a left click or Enter sends the left `QUICK_MOVE`; no
  Shift needed. Right click and the scroll wheel never do. It shows the label above, hides the marker line and keeps the
  other lore. Without the marker it sends the ordinary click, as for servers up to 2.1.0.

**Prompt titles** new in 2.2.0: `Items per purchase`, `Items for <money>` (size, once a price is set), `Price for 1 item`,
`Price for <N> items`, `How many times <N> items?`. Size 1 keeps `Buy how many?`. Older titles stay valid for older servers.

| Pair | Result |
|---|---|
| Better-UI 3.4.0, server 2.2.0 | Right amount and price text; a rest below one purchase still shows Buy, the next menu refuses; `Sell an item` is a plain chest; transaction buttons read `Shift-click` and need Shift |
| Better-UI 3.5.0, server 2.1.0 or older | Size 1, price per item, no stock on the icon, old layouts, ordinary click to confirm |
| No Better-UI | Everything is in names and lore; transaction buttons need Shift |

### 12.6 Trade menus on the wire (2.4.0, shared with Better-UI 3.9.0)
Two chest menus of 6 rows, titled exactly `Trade` and `Confirm trade`. You are on the left, the other player (`Jade` below)
on the right. No own packets. An older Better-UI shows the plain chest.

| Slots | `Trade` | `Confirm trade` (frozen terms) |
|---|---|---|
| 0, 8 | Heads: `You: ready` or `You: not ready`; `Jade: ready` or `Jade: not ready` | `You: your turn` or `You: confirmed`, lore balance before `->` after; `Jade: confirmed` or `Jade: not confirmed` |
| 1 | `You add 50 coins`; left types an amount, right clears | `You give 50 coins` |
| 7 | `Jade adds 100 coins` | `You get 95 coins`, lore `Tax: 5 coins` if there is tax |
| 9-11, 18-20, 27-29 | Your offer; a click takes the line back | The same places, no clicks |
| 15-17, 24-26, 33-35 | Their offer | The same places, no clicks |
| 12, 21, 30 and 14, 23, 32 | Panes per row, yours and theirs: `Not ready`, `This row changed`, `Ready` | `Not confirmed`, `Confirmed` |
| 22 | Bell `Jade changed the offer` with one line per change (`Diamond: 32 -> 16`) and `Ready is off for both`; else clock `Waiting for Jade` or `Jade is typing an amount`; else filler | filler |
| 45 | filler | `Back to the offers`, until both have confirmed |
| 48 | `Nothing offered yet`; clock `Ready in 2`, count = seconds; `Ready`; `Not ready` | filler |
| 49 | Book `How to trade` | Clock `Read it first` for 1 second; transaction button, first lore line `Shift-click to trade`; clock `Waiting for Jade`; clock `Trading...` |
| 50 | `Cancel trade` | `Cancel trade`; gray and without effect once items are being moved |
| Own inventory | Left offers the stack, right one more | no clicks |

- With fewer `itemPlaces` the last places of both sides are filler.
- After an item's own lore come the server's lines, in this order: `Real item: minecraft:paper` (renamed item or written
  book), `Changed`, `Click to take it back`. Read them from the end: players control everything above them.
- Marks and bell stay until that viewer presses Ready. A changed icon may also blink; use the `Changed` line, not the glint.
- Offered icons are display copies with a readable name and tooltip. They are never handed out.
- `Confirm trade` always gets a new container id, so a late click can never confirm other terms.
- Coin prompt: anvil titled `Your coins`.

## 13. Commands and lifecycle — `com.simpleeconomy.command` (commands lane)

### 13.1 Runtime
```java
public final class EconomyRuntime {
    public static Optional<EconomyRuntime> current();
    public static EconomyRuntime require();              // IllegalStateException
    static EconomyRuntime start(MinecraftServer server) throws Exception;
    void stop();
    public MinecraftServer server();
    public Executor mainThread();
    public Clock clock();
    public ConfigService config();
    public DbExecutor db();
    public EconomyService economy();
    public HandoffService handoffs();
    public MarketService market();
    public DailyRewardService daily();
    public CoinflipService coinflip();
    public InterestService interest();
    public LegacySavedDataImporter legacyImporter();
    public ChatRequests requests();                      // §13.5
    public TradeSessions trades();                       // §13.6
    public GameInvites gameInvites();                    // §16.3
    public GameSessions games();                         // §16.2
}
public final class Permissions {
    public static final Node USE, PAY, BALANCE_OTHERS, SHOP, TRADE, COINFLIP, GAMES, DAILY, ADMIN, ADMIN_SHOP, RELOAD, IMPORT;
    public static final class Node {}                    // opaque
    public static boolean check(ServerPlayer player, Node node);
}
```
Player nodes are open to everyone; `ADMIN*`, `RELOAD`, `IMPORT` need operator level 2, as do non-player command sources.
NeoForge: nodes are PermissionAPI nodes registered in `PermissionGatherEvent.Nodes`, so permission mods can override them.
Fabric: vanilla operator levels only; no permission nodes and no permissions-mod dependency.

### 13.2 Startup (NeoForge `ServerStartingEvent`, Fabric `SERVER_STARTED`), fail closed
1. `ConfigService.load(<server dir>/config/simpleeconomy/config.json)`
2. `DbExecutor.open(server.getWorldPath(LevelResource.ROOT).resolve("data/simpleeconomy/economy.sqlite"), cfg.storage(), mainThread, Clock.systemUTC())`
3. `economy.start()`, `handoffs`, `market.start()`, `coinflip.start()`, `GameRoundService.start()` (refunds every unfinished
   round, also when both games are off), then `new ChatRequests(runtime)`, which loads the mutes. After it `TradeSessions`
   (registers the request type `trade`), `GameInvites` (registers `connect4`) and last `GameSessions`
4. `interest.payCompletedWeek()` (async), then `ApiInstaller.install(economy)`.

Any exception: log ERROR, close what opened, no runtime. Commands still register and reply "Economy unavailable".

### 13.3 Events and ticks
- `mainThread`: `server.execute(r)` while running; after server stopping begins runs `r` inline on the calling thread
  (game-facing callbacks must check `player.hasDisconnected()`).
- Events below are named NeoForge / Fabric.
- `PlayerLoggedInEvent` / `ServerPlayConnectionEvents.JOIN`: `economy.ensureAccount(id, name)` →
  `handoffs.recover(InventoryPort.of(player))` → inbox notice. `games.joined` runs on its own chain after `ensureAccount`.
- `PlayerEvent.Clone` (NeoForge only): `InventoryEvents.onClone`.
- `ServerTickEvent.Post` / `END_SERVER_TICK`: `CoinflipAnimator.tick` every tick; `coinflip.expireDue()` every 20 ticks;
  the daily reminder 40 ticks after a join, when `shouldRemind` and the player has `DAILY`;
  `interest.payCompletedWeek()` every 6000 ticks; `requests.tick()`, `trades.tick()` and `games.tick()` every tick.
- `PlayerLoggedOutEvent` / `ServerPlayConnectionEvents.DISCONNECT`: on the main thread, `daily.disconnected`,
  `requests.disconnected` and `games.left`, all skipped when a quick rejoin already put a new player object in place.
  `trades.disconnected` always runs and compares the player object, so a quick rejoin still ends the trade of the old connection.
- Events from services (`CoinflipEvent`, `MarketEvent`, `InboxEvent`) are wired to chat/ActionBar/animator here.
- `InboxEvent.ItemsAdded` is announced only when nothing else tells the player: not for `MARKET_PURCHASE`,
  `LISTING_WITHDRAW` and `HANDOFF_RETURN`, and for `BUY_ORDER_FILL` only when the player switched `shop.orders` off.
- Sale notices (§11) have one path, claim then chat. `MarketEvent.Sale` only marks an online seller as due: now, or 5
  seconds after their last sale message. A join marks them due after 40 ticks. The server tick claims and sends; if the
  seller is gone by then, the claimed list is restored.
  - Online, one row: `Alex bought 16x Oak Log from your shop: +19 coins`. More rows are combined into one message where
    possible, never more than 3 lines and `and 4 more sales: +120 coins`.
  - After a join, exactly one message for everything: `While you were away: 12 sales, 340 items, +1,250 coins`.
  - Counts are items, coins are after tax.
- `ServerStoppingEvent` / `SERVER_STOPPING`: `ApiInstaller.uninstall(economy)`, `requests.stop()`, `trades.stop()`,
  `games.stop()`, close open `ServerMenu`s, stop accepting new UI actions.
- `ServerStoppedEvent` / `SERVER_STOPPED`: `db.shutdown(storage.shutdownTimeoutSeconds)`, clear runtime.

### 13.4 Commands
`/menu`, `/economy`, `/bal [player]`, `/pay <player> <amount>`, `/baltop`, `/transactions [page]`, `/shops`, `/shop [player]`,
`/inbox`, `/daily`, `/coinflip [<amount> [heads|tails] [player]] | accept <id> | cancel <id>`,
`/trade <player> | accept <player> | decline <player> | open | cancel`,
`/games`, `/race [<pig> <amount> | leave]`, `/connect4 [<player> [stake] | accept <player> | decline <player> | cancel]`,
`/requests accept|decline <id>`, `/requests mute|unmute <type>`,
`/eco add|remove|set <player> <amount>`, `/eco import-legacy [--dry-run]`, `/simpleeconomy reload`. Amounts parse with
`Money.parse`; offline players resolve through `EconomyCache.byName`. Each command execution uses a fresh `requestId`.

### 13.5 Chat requests — `com.simpleeconomy.request` (requests lane, no MC types)
One player asks another in chat and nothing opens until the other accepts. The types are `trade` (§13.6) and `connect4` (§16.3).
```java
public record RequestType(String id, String noticeKind, Supplier<RequestLimits> limits, boolean autoMatch)
    public RequestType(String id, String noticeKind, Supplier<RequestLimits> limits);          // autoMatch = false
public record RequestLimits(boolean enabled, Duration expiry, Duration cooldown)
public record ChatRequest(UUID id, String type, UUID sender, UUID target, String terms, String phrase, long expiresAtMillis)
public interface RequestHandler {
    void onAccept(ChatRequest request);                                                         // once, both online
    default Optional<String> refusal(ChatRequest request);                                      // keeps the request open
    default void onEnd(ChatRequest request, EndReason reason);
}
public enum EndReason { DECLINED, EXPIRED, WITHDRAWN, DISCONNECTED, STOPPED }
public enum SendStatus { SENT, MATCHED, REVERSE_OPEN, ALREADY_OPEN, DISABLED, SELF, OFFLINE, NOT_TAKING, COOLDOWN, TOO_MANY }
public record SendResult(SendStatus status, Optional<ChatRequest> request, Duration retryAfter, Optional<AnswerResult> answer)
public enum AnswerStatus { DONE, GONE, NOT_YOURS, REFUSED, FAILED }
public record AnswerResult(AnswerStatus status, Optional<ChatRequest> request, String message)

public final class ChatRequestService {
    public ChatRequestService(LongSupplier monotonicMillis, Predicate<UUID> online, BiPredicate<UUID, String> wants);
    public void register(RequestType type, RequestHandler handler);
    public SendResult send(String type, UUID sender, UUID target, String terms, String phrase);
    public AnswerResult accept(UUID requestId, UUID actor);
    public AnswerResult decline(UUID requestId, UUID actor);
    public Optional<ChatRequest> find(String type, UUID sender, UUID target);
    public List<ChatRequest> open(UUID player);                                                 // a copy
    public void withdraw(String type, UUID sender);
    public void disconnected(UUID player);
    public void tick();
    public void stop();
}
```
- Main thread only. Requests live in memory, carry no value and are gone after a restart; a stake is taken in `onAccept`.
- `terms` (at most 1,024 characters) and `phrase` (1 to 200, one line, no control characters or `§`) never change. The
  service never reads `terms`; the caller builds the phrase from the same values, never from text a player typed.
- One open request per type and unordered pair, at most 3 per sender over all types. The same sender again gets
  `ALREADY_OPEN`. An invite back gets `REVERSE_OPEN` with the open request and accepts nothing, unless the type has
  `autoMatch` and both terms and phrase are equal: then `MATCHED`.
- Accept checks: open, not expired, actor is the target, both online, type enabled, `refusal`. The clock decides about
  expiry, not the last `tick`. The request is removed before `onAccept`, so a second click gets `GONE`. `DONE` means only
  that `onAccept` returned; `FAILED` means it threw, and the request stays closed.
- An exception in a callback is logged and never reaches the caller. Callbacks may call every method.
- The cooldown is per type, sender and target, starts at every end other than accept and survives a relog.
- Type ids match `[a-z][a-z0-9_]{0,31}`; notice kinds match `[a-z_]+\.[a-z_]+`, at most 32 characters, so no digits.
  Two types may share a kind.
- `ChatRequests` (`EconomyRuntime.requests()`) owns the service, the mutes and the chat line. Its buttons run `/requests`
  with the request id, so an old line never accepts a newer request.
- Mutes are `meta` rows `request_mute:<uuid>:<kind>`, loaded at start and written async. Where Better-UI knows the kind,
  it owns the switch and there is no own row. `NoticePreferences.notices` includes the kinds of registered types.
- `coinflip.invite` uses the same mutes although it is not a request type, so it also works without Better-UI. It has no
  `/requests mute` name; the switch in the games lobby sets it (§16.3).

### 13.6 Trade — `com.simpleeconomy.trade` (rules, no MC types) and `ui.TradeSessions` (trade lane)
Request type `trade`, notice kind `trade.request`, terms empty, phrase `wants to trade with you.`, `autoMatch` off.

`WAITING -> EDITING -> CONFIRMING -> EXCHANGING -> SETTLING -> CLOSED`

- An offer points at a slot, an exact item and a count in the owner's 36 main slots. Nothing leaves an inventory before
  both have confirmed. A player is in at most one trade until its result is in, also after a disconnect.
- `/trade <player>` and accepting need for both players: trading on, permission `TRADE`, not in creative or spectator, no
  other trade. This is checked again right before items are taken.
- Accepting opens the menu only for a player without another menu and with an empty cursor. Otherwise: chat line with
  `[Open trade]`, which runs `/trade open`. Not opened by both within `requestSeconds`: cancelled.
- Every change of an offer clears both Ready marks and blocks Ready for 60 ticks. Every 5 ticks, and before each step, the
  offers are compared with the live slots; a missing item is removed or lowered, which counts as a change.
- Both ready: `TradeTerms` freezes offers and tax, and both get `Confirm trade`. Confirm counts after 20 ticks, once per
  player. `Back to the offers` returns both to editing.
- Before `SETTLING` these cancel: closing the menu, another menu, disconnect, death, a changed game mode, lost permission,
  `/trade cancel`, `enabled: false`, server stop. From `SETTLING` on nothing cancels.
- Refused items: ones that change when they are saved and loaded, and ones over the limits of §10.4.
- `TradeMoney`: tax is `basisPoints(coins, taxBps, FLOOR)` on what each side receives. Both must own the full amount they
  give; coins from the same trade do not count. Checked in `check` and again in `settle`, like `maxBalance`. One netted
  posting of type `TRADE` with reason `trade`: A `-a + b - tb`, B `-b + a - ta`, SINK `ta + tb`. All zero: no posting.

| Result | What the players read |
|---|---|
| Cancelled | `Trade cancelled. Nothing was moved.` |
| `NOTHING_MOVED`, both still there, cause `REJECTED`, `IN_PROGRESS`, `BUSY` or `ITEMS_MISSING` | Back to editing: `The trade did not go through: <reason>. Nothing was moved.` |
| `NOTHING_MOVED`, else | `Trade cancelled. Nothing was moved.` |
| `RETURNED` | `The trade did not go through: <reason>.` and `Your items are back.`, `Your items are in your /inbox.` or `Nothing of yours moved.` |
| `DONE` | `Trade done with Jade.`, `You gave: ...`, `You got: ...`; if not delivered `Your items are waiting in /inbox.` |
| `UNRESOLVED` | `The trade could not be finished yet. Your items are safe, see /inbox. If something is missing there, join again after the next restart.` |

Audit: the ledger entry and `/transactions`, two journals and the inbox rows with the same `trade:<exchangeId>`, and one
server log line per finished trade with both UUIDs, items, coins and tax. A trade without coins has no ledger entry.

## 14. Idempotency key registry

| Type | Key |
|---|---|
| API calls | `api:<callerKey>` |
| STARTING_GRANT | `start:<player>` |
| TRANSFER (`/pay`) | `pay:<requestId>` |
| ADMIN_ADD / REMOVE / SET | `admin:<requestId>` |
| DAILY_REWARD | `daily:<player>:<yyyy-MM-dd>` |
| INTEREST | `interest:<player>:<yyyy-Www>` |
| COINFLIP_ESCROW | `coinflip:<id>:escrow:creator`, `coinflip:<id>:escrow:acceptor` |
| COINFLIP_PAYOUT / REFUND | `coinflip:<id>:payout`, `coinflip:<id>:refund` |
| GAME_ESCROW (stake, top-up) | `game:<round>:<account>:stake:<moves>` |
| GAME_REFUND | one seat `game:<round>:<account>:refund:<moves>`, whole round `game:<round>:refund` |
| GAME_PAYOUT | `game:<round>:payout` |
| MARKET_PURCHASE | `market:purchase:<requestId>` |
| MARKET_BUYBACK | `market:buyback:<handoffId>` |
| BUY_ORDER_ESCROW / FILL / REFUND | `order:<orderId>:escrow`, `order:<orderId>:fill:<handoffId>`, `order:<orderId>:refund` |
| SHOP_SLOT / FEATURE_PURCHASE | `shop:slot:<requestId>`, `shop:feature:<requestId>` |
| LEGACY_IMPORT | `legacy:balance:<player>` |
| TRADE | `trade:<exchangeId>` |

## 15. Testing conventions
Pure lanes test against a real SQLite file in a JUnit `@TempDir` with `DbExecutor.open(..., Runnable::run,
Clock.fixed(...))`, assert `LedgerVerifier.verify` is empty after every scenario, and use a fake `PlayerInventoryPort`
that can "crash" between steps (drop in-memory state, keep the last persisted state) for handoff tests.

## 16. Games — `com.simpleeconomy.games` (games lane)

### 16.1 Rounds (no MC types)
```java
public final class GameRoundService {
    public GameRoundService(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config);
    public Set<Game> start();                            // blocking, never throws; returns the games that stay closed
    public CompletableFuture<RoundResult> raceEnter(UUID player, RaceTarget target, int pig, long amount);
    public CompletableFuture<RoundResult> raceLeave(UUID player, UUID round, EndReason reason);      // TOOK_BACK or LEFT
    public CompletableFuture<RoundResult> raceLock(UUID round);
    public CompletableFuture<RoundResult> raceSettle(UUID round, int winner);
    public CompletableFuture<RoundResult> raceRefund(UUID round, EndReason reason);
    public CompletableFuture<RoundResult> fourStart(UUID newRound, UUID first, UUID second, long stake);
    public CompletableFuture<RoundResult> fourSettle(UUID round, OptionalInt winnerSeat, EndReason reason);
    public CompletableFuture<RoundResult> fourRefund(UUID round, EndReason reason);
    public CompletableFuture<RoundResult> read(UUID round);
    public CompletableFuture<List<Untold>> untold(UUID player);                                      // newest first, at most 3
    public CompletableFuture<Void> markTold(UUID round, UUID player);
}
public enum Game { PIG_RACE, CONNECT_FOUR }
public enum RoundState { OPEN, RUNNING, SETTLED, REFUNDED }
public enum SeatState { HELD, PAID, LOST, REFUNDED }
public enum EndReason { FINISHED, TOO_FEW_PIGS, NOBODY_BACKED_WINNER, DRAW, GAVE_UP, OUT_OF_TIME, TOOK_BACK, LEFT,
    EVERYONE_LEFT, NOT_SAVED, RESTART }
```
- Pigs are 1..4 (Truffle, Biscuit, Hamlet, Turbo) and seats 1..2, in Java, in the database and in the item tags.
- A round, its seats and its ledger post change in one transaction. Stakes go player→ESCROW, payouts and refunds
  ESCROW→player, a fee ESCROW→SINK. Nothing posts from MINT.
- Results never fail as a future: storage errors become `BUSY`, `UNAVAILABLE` or `FAILED`. `FAILED` does not prove that
  nothing was saved, so callers repeat a safe write or `read` the round. Lock, settle and refund return the stored round
  when it was already further. `untold` and `markTold` futures can fail.
- Race payout: `fee = min(floor(pot * feeBps / 10000), pot - winning stakes)`, then `floor((pot - fee) * stake / winning
  stakes)` each. Units left over go to the largest remainders, equal ones in entry order. Connect four: both stakes minus
  `floor(2 * stake * feeBps / 10000)`, at most one stake.
- One race at a time, at most 100 backers, one pig per player. `minStake` and `maxStake` count for the player's total.

**Refunds** are always the full stake, without a fee:

| When | Reason |
|---|---|
| Player takes the stake back, or leaves the server, before the lock | `TOOK_BACK`, `LEFT` |
| Fewer than two different pigs backed at the lock | `TOO_FEW_PIGS` |
| Nobody backed the winner | `NOBODY_BACKED_WINNER`, the winner stays in `result` |
| Full Connect four board without a line | `DRAW` |
| A result could not be saved | `NOT_SAVED` |
| Round still `OPEN` or `RUNNING` at the next start | `RESTART` |

- After the lock, leaving changes nothing in a race. In Connect four, giving up or running out of time loses the stake.
- `start()` tries each refund at most 3 times. A game with a round that cannot be refunded stays closed until a later start;
  its stakes stay in ESCROW as `HELD` seats, so the ledger check still matches.

### 16.2 Sessions
- `ui.GameSessions` (`EconomyRuntime.games()`) owns the running race and all Connect four games and is the only caller of
  `GameRoundService`. Server thread only. It stores UUIDs, never a `ServerPlayer`. Closing a menu never ends a game.
- The race winner is drawn after the lock and is independent of the course. It appears in packets, balance and logs only
  after the settle has committed. The last course frame shows no winner.

### 16.3 Requests and invites
- Request type `connect4`, notice kind `games.invite`, no `autoMatch`; expiry and cooldown come from
  `games.connectFour`. `terms` is `stake=<smallest coin units>`, `stake=0` for a free game. No coins move before Accept.
- The chat line about a new race uses `games.invite` too, so `/requests mute connect4` stops both.
- `NoticePreferences.setGameInvites` is the lobby switch. It sets `games.invite` and `coinflip.invite` together;
  `wantsGameInvites` is true only when both are on. If one cannot be changed, the menu shows what is really set.

### 16.4 Game menus on the wire (shared with Better-UI)
Four 6-row chests with fixed titles: `Games`, `Play Connect four`, `Pig race`, `Connect four`. They are complete without
Better-UI. Items that carry meaning have one compound `simpleeconomy_game` in `minecraft:custom_data`. Better-UI finds items
by tag. The server never reads a tag back; a click counts by slot, as in any menu.

| Menu | Info item | Clock item |
|---|---|---|
| `Games` | 4 | none, the info item has the race time |
| `Play Connect four` | 4 | none |
| `Pig race` | 36, in every phase | 44, also in DONE; absent in HALTED |
| `Connect four` | 8, the viewer's own head | 18 (opponent) or 26 (viewer), the side whose turn it is; only in PLAYING |

Every info tag includes the integer `decimals` from the currency settings. Amounts are in the smallest unit. For example, 10000 with two decimals means 100 coins.

| Tag on | Fields |
|---|---|
| Info, `Games` | `v:1`, `game:lobby`, `invites`, `racePhase`, `raceTicks`, `playing` |
| Info, `Play Connect four` | `v:1`, `game:picker`, `target` (`id`, `name`), `stake` (0 is free), `page` (from 0), `pages` |
| Info, `Pig race` | `v:1`, `game:race`, `phase`, `round`, `pot`, `you` (pig), `stake`, `would`; in DONE `won` and `result` instead of `would` |
| Info, `Connect four` | `v:1`, `game:connect4`, `phase`, `round`, `you` (colour), with a stake also `pot`, `stake`, `would` or `won`; in DONE `result` |
| Clock | `ticks`, `of`; race also `pos`, four numbers 0..1000 of this frame; Connect four also `grace` while that player is offline |
| Pig | `pig`, `total`, `count`, `top` (at most 3: `id`, `name`, `stake`, in DONE `payout`), `would`; in DONE `rank` |
| Board cell | `col` 0..6, `row` 0..5 from the top, `piece`, `last`, `win` |
| Player head, board | `id`, `name`, `piece`, `turn`; never `ticks` or `grace` |
| Player head, choice | `id`, `name`, `picked`, `busy` |
| Anything clickable | `act` |

| Menu | `act` |
|---|---|
| `Games` | `coinflip`, `race`, `connect4`, `invites`, `back` |
| `Play Connect four` | `player:<uuid>`, `free`, `stake:<amount>`, `other`, `prev`, `next`, `send`, `back` |
| `Pig race` | `pick:<1-4>`, `stake:<amount>`, `other`, `enter`, `leave`, `new`, `back` |
| `Connect four` | `drop:<0-6>`, `giveup`, `rematch`, `back` |

- Amounts are in the smallest coin unit. A field that does not apply is absent, and an item without a use now has no `act`.
- `pos` is only on the clock, so a frame sends one small item. In DONE the winner is at 1000; no 1000 when the race was not
  finished, four times 0 when it never ran.
- `rank`, `won`, `result` and `payout` exist only after the commit.
- A changed meaning needs a new `v`; new fields do not.

package com.simpleeconomy.storage;

import java.util.List;

public final class Migrations {
    private static final String V1_INITIAL = """
            CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, applied_at INTEGER NOT NULL) STRICT;
            CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) STRICT;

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
              stock INTEGER CHECK (stock IS NULL OR stock >= 0),
              buyback_unit_price INTEGER CHECK (buyback_unit_price IS NULL OR buyback_unit_price > 0),
              buyback_budget INTEGER CHECK (buyback_budget IS NULL OR buyback_budget >= 0),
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
              payload TEXT NOT NULL,
              applied TEXT,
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
            """;

    private static final String V2_DAILY_GRACE = """
            ALTER TABLE daily_rewards ADD COLUMN grace_days INTEGER NOT NULL DEFAULT 0 CHECK (grace_days >= 0);
            """;

    private static final String V3_LISTING_BUNDLES = """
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
            """;

    private static final String V4_GAME_ROUNDS = """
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
            """;

    public static final List<Migration> ALL = checked(List.of(
            new Migration(1, "initial", V1_INITIAL),
            new Migration(2, "daily grace days", V2_DAILY_GRACE),
            new Migration(3, "listing bundles and sale notices", V3_LISTING_BUNDLES),
            new Migration(4, "game rounds and seats", V4_GAME_ROUNDS)));

    private Migrations() {
    }

    static List<Migration> checked(List<Migration> migrations) {
        List<Migration> copy = List.copyOf(migrations);
        for (int i = 0; i < copy.size(); i++) {
            if (copy.get(i).version() != i + 1) {
                throw new IllegalArgumentException("migrations must be numbered 1..n without gaps, found v"
                        + copy.get(i).version() + " at position " + (i + 1));
            }
        }
        return copy;
    }
}

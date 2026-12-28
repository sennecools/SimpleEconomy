#!/usr/bin/env python3
"""Move all data of SimpleEconomy 2.3.0 (database schema 3) to 2.4.0 (schema 4) and prove that every row is still there.

  upgrade_data.py --database <world>/data/simpleeconomy/economy.sqlite [--apply]

Without --apply it upgrades a temporary copy, also while the server runs, and changes nothing. With --apply the server must
be stopped: it first makes a copy beside the database, then upgrades and compares every row of every table with that copy.
One difference takes everything back. The server does the same upgrade by itself, so this script is only for certainty.
"""

import argparse
import sqlite3
import sys
import tempfile
import time
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path

from rollback_games import (GAME_TABLES, GAMES_MIGRATION, GAMES_VERSION, Refused, check_ledger, has_games, match_owner,
                            open_stopped, single, sync, sync_directory)

EARLIER = {1: "initial", 2: "daily grace days", 3: "listing bundles and sale notices"}

# The same as V4_GAME_ROUNDS in Migrations.java; UpgradeDataScriptTest compares the two databases.
GAME_ROUNDS = """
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
"""


def quoted(name):
    return '"' + name.replace('"', '""') + '"'


def tables(db, schema):
    return sorted(name for (name,) in db.execute(f"SELECT name FROM {schema}.sqlite_schema WHERE type = 'table'")
                  if not name.startswith("sqlite_") or name == "sqlite_sequence")


def statements(script):
    waiting = ""
    for line in script.splitlines():
        waiting += line + "\n"
        if sqlite3.complete_statement(waiting):
            yield waiting.strip()
            waiting = ""


def compare(db):
    """Every row that was there must still be there, and nothing may have been added."""
    before = tables(db, "earlier")
    if tables(db, "main") != sorted(before + GAME_TABLES):
        raise Refused("the upgraded database has other tables than expected")
    counts = {}
    for table in before:
        old, new = f"earlier.{quoted(table)}", f"main.{quoted(table)}"
        rows = single(db, f"SELECT COUNT(*) FROM {old}")
        added = 1 if table == "schema_migrations" else 0
        lost = single(db, f"SELECT COUNT(*) FROM (SELECT * FROM {old} EXCEPT SELECT * FROM {new})")
        extra = single(db, f"SELECT COUNT(*) FROM (SELECT * FROM {new} EXCEPT SELECT * FROM {old})")
        if lost or extra != added or single(db, f"SELECT COUNT(*) FROM {new}") != rows + added:
            raise Refused(f"{table} is not the same after the upgrade: {lost} rows lost or changed, {extra} rows new")
        counts[table] = rows
    return counts


def check_before(db):
    if has_games(db):
        return False
    applied = dict(db.execute("SELECT version, name FROM schema_migrations"))
    if applied != EARLIER:
        raise Refused(f"unexpected schema versions {applied}")
    check_ledger(db)
    return True


def upgrade(db, copy):
    db.execute("ATTACH DATABASE ? AS earlier", (f"{copy.as_uri()}?mode=ro",))
    try:
        db.execute("BEGIN IMMEDIATE")
        try:
            for statement in statements(GAME_ROUNDS):
                db.execute(statement)
            db.execute("INSERT INTO schema_migrations(version, name, applied_at) VALUES (?, ?, ?)",
                       (GAMES_VERSION, GAMES_MIGRATION, int(time.time() * 1000)))
            counts = compare(db)
            if not has_games(db) or db.execute("PRAGMA foreign_key_check").fetchone():
                raise Refused("the upgraded database is not valid")
            check_ledger(db)
            db.execute("COMMIT")
            return counts
        except BaseException:
            if db.in_transaction:
                db.execute("ROLLBACK")
            raise
    finally:
        db.execute("DETACH DATABASE earlier")


def report(counts):
    for table, rows in counts.items():
        print(f"  {table}: {rows} rows, all the same")
    print(f"All {sum(counts.values())} rows of {len(counts)} tables are there. The sum of all balances is right.")


def rehearse(database):
    with tempfile.TemporaryDirectory(prefix="simpleeconomy-upgrade-") as folder:
        earlier, upgraded = Path(folder, "earlier.sqlite"), Path(folder, "upgraded.sqlite")
        with closing(sqlite3.connect(f"{database.as_uri()}?mode=ro", uri=True, timeout=10)) as live:
            with closing(sqlite3.connect(earlier)) as copy:
                live.backup(copy)
                # Read-only access to a database in WAL mode needs files beside it, which this copy doesn't have.
                copy.execute("PRAGMA journal_mode = DELETE").fetchone()
        with closing(sqlite3.connect(earlier)) as source, closing(sqlite3.connect(upgraded)) as copy:
            source.backup(copy)
        with closing(open_stopped(upgraded)) as db:
            if not check_before(db):
                print("Already upgraded. Nothing to do.")
                return
            report(upgrade(db, earlier))
    print("This was a copy: nothing was changed. Stop the server and run again with --apply, or let the server upgrade.")


def apply(database):
    with closing(open_stopped(database)) as db:
        if not check_before(db):
            print("Already upgraded. Nothing to do.")
            return
        stamp = datetime.now(timezone.utc).strftime("%Y%m%d%H%M%S")
        # Not the name of an automatic migration backup: the server deletes old ones of those.
        copy = database.with_name(f"{database.name}.before-upgrade-{stamp}.bak")
        if copy.exists():
            raise Refused(f"{copy} already exists")
        db.execute("VACUUM INTO ?", (str(copy),))
        match_owner(database, copy)
        sync(copy)
        sync_directory(copy.parent)
        print(f"Copied the database to {copy}")
        report(upgrade(db, copy))
    print("Done. Put the 2.4.0 jar in place before you start the server.")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--database", type=Path, required=True)
    parser.add_argument("--apply", action="store_true", help="upgrade the database itself; without it only a copy")
    arguments = parser.parse_args()
    if sqlite3.sqlite_version_info < (3, 37):
        sys.exit(f"Refused: this Python has SQLite {sqlite3.sqlite_version}, 3.37 or newer is needed")
    try:
        (apply if arguments.apply else rehearse)(arguments.database.resolve(strict=True))
    except (Refused, OSError, sqlite3.Error) as error:
        sys.exit(f"Refused: {error}")


if __name__ == "__main__":
    main()

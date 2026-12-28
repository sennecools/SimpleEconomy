#!/usr/bin/env python3
"""Prepare the database and config for a SimpleEconomy jar without games (database schema 3).

  rollback_games.py --database <world>/data/simpleeconomy/economy.sqlite \\
                    --config <server>/config/simpleeconomy/config.json [--apply]

First start the new jar once with both games off, so that every open stake is refunded, and stop the server.
Without --apply this only checks. With --apply it copies both files first, and it is safe to run again.
"""

import argparse
import json
import os
import shutil
import sqlite3
import sys
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path

GAMES_VERSION = 4
GAMES_MIGRATION = "game rounds and seats"
GAME_TABLES = ["game_seats", "game_rounds"]
ESCROW_ACCOUNT = "00000000-0000-0000-0000-000000000003"


class Refused(Exception):
    pass


def single(db, sql, *values):
    return db.execute(sql, values).fetchone()[0]


def open_stopped(path):
    db = sqlite3.connect(f"{path.as_uri()}?mode=rw", uri=True, timeout=1, isolation_level=None)
    try:
        db.execute("PRAGMA foreign_keys = ON")
        db.execute("PRAGMA synchronous = FULL")
        # Exclusive mode keeps the lock until close, so no server can start between the check and the change.
        db.execute("PRAGMA locking_mode = EXCLUSIVE").fetchone()
        db.execute("BEGIN EXCLUSIVE")
        db.execute("COMMIT")
        return db
    except sqlite3.OperationalError as error:
        db.close()
        if "locked" in str(error):
            raise Refused("the database is in use; stop the server first") from error
        raise


def check_ledger(db):
    supply = single(db, "SELECT COALESCE(SUM(balance), 0) FROM accounts")
    escrow = single(db, "SELECT COALESCE((SELECT balance FROM accounts WHERE account_id = ?), 0)", ESCROW_ACCOUNT)
    held = single(db, "SELECT (SELECT COALESCE(SUM(stake), 0) FROM coinflip_challenges WHERE state = 'OPEN') "
                      "+ (SELECT COALESCE(SUM(escrow_remaining), 0) FROM buy_orders WHERE state = 'OPEN')")
    if supply != 0:
        raise Refused(f"the sum of all balances is {supply}, expected 0")
    if escrow != held:
        raise Refused(f"escrow is {escrow}, but open coinflips and buy orders hold {held}")


def has_games(db):
    if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
        raise Refused("the database is damaged (integrity_check failed)")
    if not single(db, "SELECT COUNT(*) FROM sqlite_schema WHERE type = 'table' AND name = 'schema_migrations'"):
        raise Refused("this is not a SimpleEconomy database")
    applied = dict(db.execute("SELECT version, name FROM schema_migrations"))
    tables = {name for (name,) in db.execute(
        "SELECT name FROM sqlite_schema WHERE type = 'table' AND name LIKE 'game\\_%' ESCAPE '\\'")}
    if sorted(applied) == list(range(1, GAMES_VERSION)) and not tables:
        return False
    if sorted(applied) != list(range(1, GAMES_VERSION + 1)) or applied[GAMES_VERSION] != GAMES_MIGRATION \
            or tables != set(GAME_TABLES):
        raise Refused(f"unexpected schema: versions {applied}, game tables {sorted(tables)}")
    return True


def check_finished(db):
    held = single(db, "SELECT COUNT(*) FROM game_seats WHERE state = 'HELD'")
    unfinished = single(db, "SELECT COUNT(*) FROM game_rounds WHERE state IN ('OPEN', 'RUNNING')")
    if held or unfinished:
        raise Refused(f"{held} stakes are still held and {unfinished} rounds are not finished; start the new jar once "
                      "with both games off, stop the server and try again")


def sync(path):
    with open(path, "rb+") as file:
        os.fsync(file.fileno())


def sync_directory(directory):
    if os.name == "posix":
        handle = os.open(directory, os.O_RDONLY)
        try:
            os.fsync(handle)
        finally:
            os.close(handle)


def match_owner(source, target):
    shutil.copymode(source, target)
    if os.name == "posix":
        status = source.stat()
        os.chown(target, status.st_uid, status.st_gid)


def backup_path(path, stamp):
    # Not the name of an automatic migration backup: the server deletes old ones of those.
    backup = path.with_name(f"{path.name}.before-games-rollback-{stamp}.bak")
    if backup.exists():
        raise Refused(f"{backup} already exists")
    return backup


def part_path(path):
    # One fixed name, so a run after a crash replaces what that crash left.
    return path.with_name(f"{path.name}.games-rollback.part")


def copy_database(db, path, stamp):
    backup = backup_path(path, stamp)
    part = part_path(path)
    part.unlink(missing_ok=True)
    try:
        db.execute("VACUUM INTO ?", (str(part),))
        match_owner(path, part)
        with closing(sqlite3.connect(f"{part.as_uri()}?mode=ro", uri=True)) as copy:
            if not has_games(copy):
                raise Refused("the copy of the database is not complete")
            for table in ("ledger_tx", "ledger_entry", "accounts", *GAME_TABLES):
                if single(copy, f"SELECT COUNT(*) FROM {table}") != single(db, f"SELECT COUNT(*) FROM {table}"):
                    raise Refused(f"the copy of the database has a different number of rows in {table}")
        sync(part)
        os.replace(part, backup)
    finally:
        part.unlink(missing_ok=True)
    sync_directory(path.parent)
    return backup


def drop_games(db):
    db.execute("BEGIN IMMEDIATE")
    try:
        check_finished(db)
        for table in GAME_TABLES:
            db.execute(f"DROP TABLE {table}")
        db.execute("DELETE FROM schema_migrations WHERE version = ?", (GAMES_VERSION,))
        if has_games(db) or db.execute("PRAGMA foreign_key_check").fetchone():
            raise Refused("the database would not be valid without the game tables")
        check_ledger(db)
        db.execute("COMMIT")
    except BaseException:
        if db.in_transaction:
            db.execute("ROLLBACK")
        raise


def without_duplicates(pairs):
    keys = [key for key, _ in pairs]
    if len(keys) != len(set(keys)):
        raise ValueError("duplicate key")
    return dict(pairs)


def read_config(path):
    try:
        config = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=without_duplicates)
    except ValueError as error:
        raise Refused(f"{path} is not valid JSON: {error}") from error
    if not isinstance(config, dict) or "configVersion" not in config:
        raise Refused(f"{path} is not a SimpleEconomy config")
    return config


def write_config_part(path, config):
    part = part_path(path)
    part.write_text(json.dumps(config, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    match_owner(path, part)
    sync(part)
    return part


def run(database, config_file, apply):
    config = read_config(config_file)
    config_games = "games" in config
    config.pop("games", None)
    with closing(open_stopped(database)) as db:
        database_games = has_games(db)
        if database_games:
            check_finished(db)
            untold = single(db, "SELECT COUNT(*) FROM game_seats WHERE told = 0 AND reason IS NOT NULL")
            print(f"Database: {single(db, 'SELECT COUNT(*) FROM game_rounds')} finished rounds, no stakes held.")
            if untold:
                print(f"{untold} results were not shown to their players yet. Their coins are booked; only the message is lost.")
        else:
            print("Database: already without games.")
        check_ledger(db)
        print("Config: " + ("the games section will be removed." if config_games else "already without games."))
        if "trade" in config:
            print("Note: 2.3.0 also refuses the trade section. Remove that by hand if you go back to 2.3.0.")
        if not (database_games or config_games):
            print("Nothing to do.")
            return
        if not apply:
            print("Ready. Nothing was changed. Run again with --apply.")
            return

        stamp = datetime.now(timezone.utc).strftime("%Y%m%d%H%M%S")
        part = write_config_part(config_file, config) if config_games else None
        try:
            if config_games:
                config_backup = backup_path(config_file, stamp)
                shutil.copy2(config_file, config_backup)
                match_owner(config_file, config_backup)
                sync(config_backup)
                print(f"Copied the config to {config_backup}")
            if database_games:
                print(f"Copied the database to {copy_database(db, database, stamp)}")
                drop_games(db)
                print("Removed the game tables and schema version 4.")
            if config_games:
                os.replace(part, config_file)
                sync_directory(config_file.parent)
                print("Removed the games section from the config.")
        finally:
            if part:
                part.unlink(missing_ok=True)
    print("Done. Put the old jar in place before you start the server.")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--database", type=Path, required=True)
    parser.add_argument("--config", type=Path, required=True)
    parser.add_argument("--apply", action="store_true", help="make the change; without it this only checks")
    arguments = parser.parse_args()
    if sqlite3.sqlite_version_info < (3, 37):
        sys.exit(f"Refused: this Python has SQLite {sqlite3.sqlite_version}, 3.37 or newer is needed")
    try:
        run(arguments.database.resolve(strict=True), arguments.config.resolve(strict=True), arguments.apply)
    except (Refused, OSError, sqlite3.Error) as error:
        sys.exit(f"Refused: {error}")


if __name__ == "__main__":
    main()

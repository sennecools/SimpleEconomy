# SimpleEconomy

A server-side economy with player shops for Minecraft 1.21 through 1.21.11 on NeoForge and Fabric. Vanilla clients
can join: every screen is a vanilla chest or anvil menu, and the mod uses no mixins.

Version 2 is a rewrite. Balances live in an append-only SQLite ledger instead of NBT files, and shops are
managed through menus instead of commands. Read [Upgrading from 1.x](#upgrading-from-1x) before updating a server.

## Requirements and installation

- Minecraft 1.21 through 1.21.11, Java 21
- One of these loaders:
  - **NeoForge** for your Minecraft version (21.0.x for 1.21, 21.1.x for 1.21.1, and so on up to 21.11.x)
  - **Fabric Loader** 0.16.9 or newer, with [Fabric API](https://modrinth.com/mod/fabric-api)
- Put the jar for your loader and Minecraft version in the server's `mods` folder. SQLite is bundled.
- Clients need nothing.
- **Dedicated servers only.** Singleplayer and LAN hosting are not supported: the mod does nothing when the jar is
  installed on a game client. A LAN host's inventory is loaded from `level.dat` instead of their player data file,
  which the item handoff between database and inventory cannot work with.

## Features

- **Money** is stored as whole minor units (no floating point), with a configurable currency name, symbol and
  number of decimals.
- **Marketplace:** browse, search, sort and filter listings by category, favorite shops, and buy 1, 16, 64 or a
  custom amount. If the terms changed while you were looking, you have to confirm again.
- **Player shops:** list items from your inventory, restock, reprice, withdraw, buy extra slots and pay to
  feature a listing. Sales tax applies. Sellers are paid even when offline.
- **Buy orders:** offer a price for an item. The money is held in escrow until others fill the order or you
  cancel it.
- **Admin shops:** server-owned shops with limited or unlimited stock, and an optional buyback price with a budget.
- **Inbox:** bought, returned and withdrawn items go here. Items that do not fit stay until you claim them.
- **Daily rewards:** a repeating 7, 14 or 30 day cycle with streak bonuses. Players who have not claimed today get a
  clickable reminder shortly after joining (`daily.remindOnJoin`).
- **Coinflip:** open or targeted challenges with the stake held in escrow. The result is saved before the
  animation plays.
- **Weekly interest** on the lowest balance held during the previous week.

## Commands

| Command | Description | Permission node |
|---|---|---|
| `/menu`, `/economy` | Main menu | `simpleeconomy.use` |
| `/bal` | Your balance | `simpleeconomy.use` |
| `/bal <player>` | Another player's balance | `simpleeconomy.balance.others` |
| `/pay <player> <amount>` | Send money | `simpleeconomy.pay` |
| `/baltop` | Richest players | `simpleeconomy.use` |
| `/transactions [page]` | Your history | `simpleeconomy.use` |
| `/shops` | Marketplace | `simpleeconomy.shop` |
| `/shop` | Manage your shop | `simpleeconomy.shop` |
| `/shop <player>` | Visit a player's shop | `simpleeconomy.shop` |
| `/inbox` | Claim waiting items | `simpleeconomy.use` |
| `/daily` | Daily reward and streak | `simpleeconomy.daily` |
| `/coinflip` | Coinflip lobby | `simpleeconomy.coinflip` |
| `/coinflip <amount> [heads\|tails] [player]` | Open or targeted challenge (default `heads`) | `simpleeconomy.coinflip` |
| `/coinflip accept <id>`, `/coinflip cancel <id>` | Usually clicked from chat | `simpleeconomy.coinflip` |
| `/eco add\|remove\|set <player> <amount>` | Change a balance | `simpleeconomy.admin` |
| `/eco import-legacy [--dry-run]` | Import 1.x data | `simpleeconomy.admin.import` |
| `/simpleeconomy reload` | Reload the config | `simpleeconomy.admin.reload` |

Admin shops are managed from a button in `/shops`, visible with `simpleeconomy.admin.shop`.

Player nodes are granted to everyone by default. `simpleeconomy.admin*` nodes default to operator level 2. Console
and command blocks need level 2.

- **NeoForge:** these are NeoForge permission nodes, so a permission mod can override them.
- **Fabric:** there are no permission nodes. Player commands are open to everyone, admin commands and admin shop
  management need operator level 2, and permission mods cannot change this.

Amounts are written like `250`, `1,234.50` or `0.01`. `<player>` is an online player's name or the last known
name of an offline player with an account. Target selectors such as `@p` are not accepted.

## Upgrading from 1.x

1. Stop the server and back up the whole world folder and `config/simpleeconomy/`.
2. Replace the jar and start the server with players kept out (for example with a whitelist). A 1.x config is
   converted automatically; the original is kept as `config.v1.json.bak`.
3. Run `/eco import-legacy --dry-run` and read the report and the server log.
4. Run `/eco import-legacy`, check some balances and shops, then let players back in.

Import **before** players join: a player who logs in first receives the starting balance, and the imported
balance is then added on top of it.

The import reads balances, shops, favorites, daily streaks and history from the `simpleeconomy_*.dat` files in
`<world>/data`. It backs up the database first, and a part that was already imported is skipped on a second run.

Changes to expect:

- All `/shop` subcommands are gone. Players use the `/shop` menu, and admins use the admin shops button in
  `/shops` instead of `/shop feature|setinfinite|admindelete|listall`.
- These aliases are gone: `/balance` (use `/bal`), `/bal top`, `/leaderboard` and `/richest` (use `/baltop`),
  `/history` (use `/transactions`), `/marketplace` (use `/shops`), `/claim` and `/streak` (use `/daily`), and
  `/cf` (use `/coinflip`).
- Mob coin drops and PvP kill bounties are removed, and `killRewardPercent` is dropped from the config.
- Daily rewards reset at midnight UTC. 1.x used the server's local time zone, and a converted config is set to
  `UTC` too, so set `daily.zone` (for example `Europe/Brussels`) to keep local midnight.
- Coinflips are no longer accepted with a bare `/coinflip accept`, and there is no `deny`.
- A converted config keeps your 1.x interest rate, not the 2.0 default.
- Quest rewards using `/eco add @p 100` must pass a player name instead.

### What the import changes

Check the config before importing: `currency.decimals`, `accounts.maxBalance` and the `market` slot settings
all affect the result, and each part is imported only once.

- If any 1.x balance is above `accounts.maxBalance`, no balances are imported: the report and the dry run say
  `NOT imported` and name each player over the limit. Raise the limit and run the import again.
- Prices become per item. A 1.x price for a stack of 64 is divided by 64 and rounded to the currency's
  decimals, so some bundle prices change slightly. A price that rounds to zero sends the stock to the owner's inbox.
- A player with several shops gets one merged shop.
- Infinite-stock items move to a new admin shop, so their former owner no longer earns from them.
- Slots needed beyond the base number are granted free, up to `baseSlots + maxExtraSlots`. Listings past that
  limit send their stock to the owner's inbox.
- Featured status and unsent offline-sale summaries are not carried over.
- Items from mods that are no longer installed are kept.

Rounding, skipped records and moved items are listed in the report and the server log.

## Configuration

`config/simpleeconomy/config.json` is created on first start. These are the defaults:

```json
{
  "configVersion": 2,
  "currency": {
    "singular": "coin",
    "plural": "coins",
    "symbol": "",
    "symbolFirst": true,
    "decimals": 2,
    "grouping": true,
    "hideZeroFraction": true
  },
  "accounts": {
    "startingBalance": "100",
    "maxBalance": "1000000000",
    "minPayAmount": "0.01",
    "baltopSize": 10,
    "historyPageSize": 10
  },
  "market": {
    "salesTaxBps": 500,
    "baseSlots": 9,
    "maxExtraSlots": 18,
    "extraSlotPrice": "1000",
    "featuredPrice": "500",
    "featuredDurationSeconds": 86400,
    "maxFeaturedListings": 7,
    "maxUnitPrice": "1000000",
    "maxListingStock": 100000,
    "maxShopNameLength": 32,
    "buyOrdersEnabled": true,
    "maxOpenBuyOrders": 5
  },
  "daily": {
    "zone": "UTC",
    "cycleRewards": ["100", "150", "200", "250", "300", "350", "400"],
    "milestoneBonuses": { "7": "500" },
    "resetOnMissedDay": true,
    "remindOnJoin": true
  },
  "coinflip": {
    "enabled": true,
    "minStake": "10",
    "maxStake": "100000",
    "houseFeeBps": 0,
    "challengeTimeoutSeconds": 120,
    "maxOpenChallengesPerPlayer": 3,
    "animationTicks": 60
  },
  "interest": {
    "enabled": true,
    "rateBps": 100,
    "maxPayout": "250",
    "minimumBalance": "0"
  },
  "storage": {
    "writerQueueCapacity": 1024,
    "readerQueueCapacity": 256,
    "busyTimeoutMillis": 5000,
    "slowOperationWarnMillis": 250,
    "shutdownTimeoutSeconds": 15,
    "backupsToKeep": 5
  }
}
```

- Money values are strings in whole currency units. Rates ending in `Bps` are basis points: `100` is 1%.
- Every key is required and unknown keys are errors.
- `cycleRewards` must have 7, 14 or 30 entries. `milestoneBonuses` keys are streak lengths in days.
- `daily.zone` sets when a new reward day starts. Interest weeks always run Monday to Sunday in UTC.
- Interest is paid for the previous week only; weeks missed while the server was off are not back-paid.

`/simpleeconomy reload` applies changes immediately, and an invalid file leaves the running config untouched.
`storage.*` changes need a restart. Choose `currency.decimals` before the first start: it is recorded in the
database and cannot be changed afterwards.

## Operations

**Data** is in `<world>/data/simpleeconomy/economy.sqlite` (plus `-wal` and `-shm` files while running).

**Backups.** Stop the server and copy the whole world folder. Items move between the database and player data
files, so restoring one without the other can duplicate or lose items. The mod's own `.bak` files next to the
database are taken only before a schema migration or a legacy import; they are not a backup schedule.

**Restoring.** With the server stopped, restore the world folder from a single backup. Downgrading the mod
against a newer database is refused.

**If something fails.** If the config or database cannot be opened at startup, the server still runs but economy
commands answer "Economy unavailable"; the reason is logged as an error. A disk-full, I/O or corruption error
while running stops all writes until restart. Check the log, fix the cause and restart.

**Shutdown.** Queued writes are finished first, up to `storage.shutdownTimeoutSeconds`. Warnings about slow
operations usually point at slow storage.

## For modpack makers

Give quest rewards from the console or a command block, using a player name:

```
/eco add Steve 100
```

## Developer API

Other mods use `com.simpleeconomy.api.SimpleEconomyAPI`. Amounts are minor units (`100` is one coin with two
decimals).

```java
SimpleEconomyAPI.getIfAvailable().ifPresent(economy ->
        economy.deposit(playerId, 500, "Quest reward", "mymod:quest42:" + playerId)
                .thenAccept(result -> {
                    if (result.status() != TransactionResult.Status.SUCCESS) {
                        LOGGER.warn("Reward not paid: {}", result.status());
                    }
                }));
```

- Calls are thread-safe. Write futures complete on the server thread, so never `join()` them there.
- Failures such as insufficient funds are reported in `status()`, not as exceptions.
- The last argument is an idempotency key (1 to 128 characters of `A-Z a-z 0-9 . _ : / -`). Repeating a
  request with the same key does not pay twice, so build it from the event being rewarded.

The full contract is in [docs/contracts.md](docs/contracts.md).

## Building

Requires Java 21. [Stonecutter](https://stonecutter.kikugie.dev/) builds every loader and Minecraft version from
one source tree. Each target is a Gradle project named `<minecraft-version>-<loader>`:

```bash
./gradlew :1.21.1-neoforge:build
./gradlew :1.21.11-fabric:build
```

The jar is written to `versions/<minecraft-version>-<loader>/build/libs/` as
`simpleeconomy-<loader>-<minecraft-version>-<mod-version>.jar`. `build` includes the tests.

The packaged jars can be checked with a script (Python 3.11 or newer). It verifies the nested SQLite jar, the loader
metadata, and that neither SLF4J nor mixins are shipped. Name the targets you built, or none to check all 24:

```bash
python3 scripts/verify_jars.py 1.21.1-neoforge 1.21.11-fabric
```

CI builds and verifies all 24 targets on every push and pull request.

Minecraft and loader types are confined to the adapter code; a test enforces this and the absence of mixins.

## License

[MIT License](LICENSE)

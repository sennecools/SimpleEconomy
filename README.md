<!-- github-only -->
<div align="center">

# SimpleEconomy

**Economy, player shops and daily rewards for NeoForge and Fabric servers.**

[![Modrinth downloads](https://img.shields.io/modrinth/dt/simple-economies?logo=modrinth&label=downloads&color=00AF5C)](https://modrinth.com/mod/simple-economies)
[![Minecraft versions](https://img.shields.io/badge/minecraft-1.21%20--%201.21.11-62B47A)](https://modrinth.com/mod/simple-economies/versions)
[![Loaders](https://img.shields.io/badge/loader-NeoForge%20%7C%20Fabric-F16436)](https://modrinth.com/mod/simple-economies/versions)
![Side](https://img.shields.io/badge/side-server--side-4FACFE)
[![License](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)
[![Build](https://github.com/sennecools/SimpleEconomy/actions/workflows/build.yml/badge.svg)](https://github.com/sennecools/SimpleEconomy/actions/workflows/build.yml)

</div>

<!-- /github-only -->
SimpleEconomy gives your server money, player shops, daily rewards and coinflip. Players do everything from chest
menus.

**Minecraft 1.21 to 1.21.11** · **NeoForge and Fabric** · **Java 21** · Server-side, no client install needed

## Features

- **Balances:** pay other players, check the richest list and browse your transaction history.
- **Player shops:** list items straight from your inventory and get paid even while you are offline.
- **Marketplace:** search, sort and filter every shop. Sales tax and paid featured listings are optional.
- **Buy orders:** offer a price for an item and let other players fill it.
- **Admin shops:** server-owned stock, limited or unlimited, with optional buyback.
- **Daily rewards:** a 7, 14 or 30 day cycle with streak bonuses, escalating milestone bonuses on days 7, 14 and 28, a weekly grace day that protects one missed day, and a clickable reminder when you join.
- **Coinflip:** challenge everyone or one player.
- **Weekly interest** on savings, with a rate and a payout cap you set.

## Screenshots

| Main menu | Balance |
|:-:|:-:|
| ![SimpleEconomy main menu](docs/screenshots/economy-menu.png) | ![Balance tooltip on the player head](docs/screenshots/economy-balance.png) |

![Marketplace with a price, stock and shop tooltip](docs/screenshots/economy-marketplace.png)

![Shop list with a shop tooltip showing its owner and listing count](docs/screenshots/economy-shops.png)

## Commands

| Command | What it does |
|---|---|
| `/menu`, `/economy` | Open the main menu |
| `/bal [player]` | Show a balance |
| `/pay <player> <amount>` | Send money |
| `/baltop` | Richest players |
| `/transactions [page]` | Your history |
| `/shops` | Browse the marketplace |
| `/shop [player]` | Manage your shop, or visit someone else's |
| `/inbox` | Claim bought or returned items |
| `/daily` | Claim your daily reward |
| `/coinflip` | Open the coinflip lobby |
| `/coinflip <amount> [heads\|tails] [player]` | Start a challenge |
| `/eco add\|remove\|set <player> <amount>` | **Admin:** change a balance |
| `/eco import-legacy [--dry-run]` | **Admin:** import data from 1.x |
| `/simpleeconomy reload` | **Admin:** reload the config |

Admin shops are managed from a button inside `/shops`. Admin commands need operator level 2. On NeoForge, LuckPerms and
similar mods can control the `simpleeconomy.*` permission nodes. Fabric has none.

## Installation

1. Put the JAR for your loader and Minecraft version in `mods/`. Fabric also needs [Fabric API](https://modrinth.com/mod/fabric-api).
2. Start the server once to create `config/simpleeconomy/config.json`.
3. Set `currency.decimals` now. It cannot be changed after the first start.
4. Apply other changes with `/simpleeconomy reload`. Changes to `storage` need a restart.

The currency and account settings look like this:

```json
{
  "currency": { "singular": "coin", "plural": "coins", "symbol": "", "symbolFirst": true, "decimals": 2 },
  "accounts": { "startingBalance": "100.00", "maxBalance": "1000000000.00" }
}
```

SimpleEconomy is for dedicated servers. It does nothing in singleplayer or on LAN worlds.

Data lives in `<world>/data/simpleeconomy/`. To back it up or restore it, stop the server and copy the **whole world
folder**. Restoring the data folder alone can lose or duplicate items.

## Optional Integrations

- **[Better Leveling](https://github.com/sennecools/Better-Leveling):** coin rewards, a cosmetic shop and paid daily rerolls.
- **[Better TabList](https://modrinth.com/mod/better-tablist):** show balances in the tab list.
- **[Better-RTP](https://github.com/sennecools/Better-RTP):** charge coins for random teleports.
- **Quest rewards:** run `/eco add Steve 100` from the console or a command block. Selectors like `@p` do not work.
- **Developers:** the [API contract](https://github.com/sennecools/SimpleEconomy/blob/master/docs/contracts.md) describes what other mods can call.

## Upgrading from 1.x

Version 2 is a rewrite. Do this before players join:

1. Stop the server and back up the world folder and `config/simpleeconomy/`.
2. Replace the JAR and start the server with the whitelist on. Your config is converted automatically.
3. Check `accounts.maxBalance` and the `market` slot settings, then run `/eco import-legacy --dry-run`.
4. Read the report, run `/eco import-legacy`, then let players back in.

The import runs once and may merge shops, round bundle prices or move stock to inboxes. The old `/shop` subcommands,
aliases such as `/balance` and `/cf`, mob coin drops and PvP bounties are gone. Daily rewards reset at midnight UTC
unless you change `daily.zone`.

## Support

Bug reports and ideas go to the [issue tracker](https://github.com/sennecools/SimpleEconomy/issues). Please include your
Minecraft version, loader and `latest.log`.

## Related Mods

Part of a small set of server-side mods that work alone and pick each other up when installed together:
[Better Leveling](https://github.com/sennecools/Better-Leveling) for levels and daily challenges,
[Better-RTP](https://github.com/sennecools/Better-RTP) for random teleports,
[Better Discord Link](https://github.com/sennecools/Better-Discord-Link) for the Discord bridge and
[Better TabList](https://modrinth.com/mod/better-tablist) for the tab list.

<!-- modrinth-end -->

## Building

With Java 21, run `./gradlew :1.21.1-neoforge:build` (or any `<version>-<loader>` target). JARs end up in
`versions/<target>/build/libs/`.

## License

[MIT](LICENSE)

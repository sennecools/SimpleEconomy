<div align="center">

# SimpleEconomy

**Server-side economy and player shops for NeoForge and Fabric.**

![Minecraft versions](https://img.shields.io/badge/minecraft-1.21%20--%201.21.11-62B47A)
![Loaders](https://img.shields.io/badge/loader-NeoForge%20%7C%20Fabric-F16436)
![Server-side](https://img.shields.io/badge/side-server--side-4FACFE)
[![License](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)
[![Build](https://github.com/sennecools/SimpleEconomy/actions/workflows/build.yml/badge.svg)](https://github.com/sennecools/SimpleEconomy/actions/workflows/build.yml)

</div>

Money, player shops, daily rewards and coinflip for your Minecraft server. Everything runs through simple chest menus.

**Minecraft 1.21 to 1.21.11** · **NeoForge and Fabric** · **Java 21** · Server-only (no client install needed)

## Features

- **Balances:** pay other players, check the richest list and browse your transaction history.
- **Player shops:** list items straight from your inventory and get paid even while offline.
- **Marketplace:** search, sort and filter every shop, with sales tax and paid featured listings.
- **Buy orders:** offer a price for an item and let other players fill it.
- **Admin shops:** server-owned shops with limited or unlimited stock and optional buyback.
- **Daily rewards:** a 7, 14 or 30 day reward cycle with streak bonuses and a clickable join reminder.
- **Coinflip:** open a challenge to everyone or to one player.
- **Weekly interest** on savings, with a configurable rate and payout cap.

## Commands

| Command | What it does |
|---|---|
| `/menu`, `/economy` | Open the main menu |
| `/bal [player]` | Show a balance |
| `/pay <player> <amount>` | Send money |
| `/baltop` | Richest players |
| `/transactions [page]` | Your history |
| `/shops` | Browse the marketplace |
| `/shop [player]` | Manage your shop, or visit another player's |
| `/inbox` | Claim bought or returned items |
| `/daily` | Claim your daily reward |
| `/coinflip` | Open the coinflip lobby |
| `/coinflip <amount> [heads\|tails] [player]` | Start a challenge |
| `/eco add\|remove\|set <player> <amount>` | **Admin:** change a balance |
| `/eco import-legacy [--dry-run]` | **Admin:** import data from 1.x |
| `/simpleeconomy reload` | **Admin:** reload the config |

Admin shops are managed from a button inside `/shops`. Admin commands need operator level 2.

## Optional Integrations

- **LuckPerms** and other permission mods can control the `simpleeconomy.*` nodes on NeoForge. Fabric has no nodes.
- **[Better Leveling](https://github.com/sennecools/Better-Leveling):** coin rewards, a cosmetic shop and paid daily rerolls.
- **[Better TabList](https://github.com/sennecools/Better-TabList):** show balances in the tab list.
- **[Better-RTP](https://github.com/sennecools/Better-RTP):** charge coins for random teleports.
- **Quest rewards:** run `/eco add Steve 100` from the console or a command block. Selectors like `@p` do not work.
- **Developers:** see the [API contract](https://github.com/sennecools/SimpleEconomy/blob/master/docs/contracts.md).

## Installation & Configuration

1. Put the JAR for your loader and Minecraft version in `mods/`. Fabric also needs [Fabric API](https://modrinth.com/mod/fabric-api).
2. Start the server once to create `config/simpleeconomy/config.json`.
3. Set `currency.decimals` before real use: it cannot be changed after the first start.
4. Apply other changes with `/simpleeconomy reload` (`storage` settings need a restart).

SimpleEconomy is for dedicated servers. It does nothing in singleplayer or on LAN worlds.

Data lives in `<world>/data/simpleeconomy/`. To back up or restore, stop the server and copy the **whole world folder**,
otherwise items can be lost or duplicated.

## Upgrading from 1.x

Version 2 is a rewrite, so follow these steps before players join:

1. Stop the server and back up the world folder and `config/simpleeconomy/`.
2. Replace the JAR and start the server with a whitelist on. Your config is converted automatically.
3. Check `accounts.maxBalance` and the `market` slot settings, then run `/eco import-legacy --dry-run`.
4. Read the report, run `/eco import-legacy`, then let players back in.

The import is one-time and may merge shops, round bundle prices or move stock to inboxes. The `/shop` subcommands,
old aliases such as `/balance` and `/cf`, mob coin drops and PvP bounties are gone. Daily rewards reset at midnight
UTC unless you change `daily.zone`.

## Building

With Java 21, run `./gradlew :1.21.1-neoforge:build` (or any `<version>-<loader>` target). JARs end up in
`versions/<target>/build/libs/`.

## License

[MIT](LICENSE)

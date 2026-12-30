<!-- github-only -->
<div align="center">

# SimpleEconomy

**Economy, player shops and daily rewards for NeoForge and Fabric servers.**

[![CI](https://github.com/sennecools/SimpleEconomy/actions/workflows/ci.yml/badge.svg)](https://github.com/sennecools/SimpleEconomy/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/sennecools/SimpleEconomy?label=version&color=blue)](https://github.com/sennecools/SimpleEconomy/releases)
[![Modrinth downloads](https://img.shields.io/modrinth/dt/simple-economies?logo=modrinth&label=downloads&color=00AF5C)](https://modrinth.com/mod/simple-economies)
[![Minecraft versions](https://img.shields.io/badge/minecraft-1.21%20--%201.21.11-62B47A)](https://modrinth.com/mod/simple-economies/versions)
[![Loaders](https://img.shields.io/badge/loader-NeoForge%20%7C%20Fabric-F16436)](https://modrinth.com/mod/simple-economies/versions)
![Side](https://img.shields.io/badge/side-server--side-4FACFE)
[![License](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)

</div>

<!-- /github-only -->
SimpleEconomy gives your server money, player shops, safe trading, daily rewards and games. Players do everything from chest
menus.

## Screenshots

| Main menu | Marketplace |
|:-:|:-:|
| ![Main menu with the balance tooltip on the player head](docs/screenshots/economy-menu.png) | ![Marketplace with a price, stock and shop tooltip](docs/screenshots/economy-marketplace.png) |
| **Shop list** | **Daily rewards** |
| ![Shop list with a tooltip showing the owner and listing count](docs/screenshots/economy-shops.png) | ![Daily rewards calendar with a milestone bonus on day 7](docs/screenshots/economy-daily.png) |

## Compatibility

| | |
|---|---|
| **Side** | Dedicated server only. Players join with a normal client and install nothing. |
| **Minecraft** | 1.21 to 1.21.11, with a separate JAR for each version |
| **Loader** | NeoForge, or Fabric Loader 0.16.9 or newer with [Fabric API](https://modrinth.com/mod/fabric-api) |
| **Java** | 21 |
| **Singleplayer and LAN** | Not supported, the mod does nothing there |

## Features

- **Balances:** pay other players, check the richest list and browse your transaction history.
- **Player shops:** list items straight from your inventory, choose how many a buyer gets per purchase and get paid even while you are offline.
- **Sale messages:** sellers see who bought what and what they earned, with one summary for sales made while they were away.
- **Trading:** swap items and coins with another player, at any distance. Both confirm the exact deal before anything moves.
- **Marketplace:** search, sort and filter every shop. Sales tax and paid featured listings are optional.
- **Buy orders:** offer a price for an item and let other players fill it.
- **Admin shops:** server-owned stock, limited or unlimited, with optional buyback.
- **Daily rewards:** a 7, 14 or 30 day cycle with streak bonuses, escalating milestone bonuses on days 7, 14 and 28, a weekly grace day that protects one missed day, and a clickable reminder when you join.
- **Coinflip:** challenge everyone or one player.
- **Pig race:** back one of four pigs. The backers of the winner share the pot.
- **Connect four:** play another player, for coins or for free.
- **Weekly interest** on savings, with a rate and a payout cap you set.

## Quick start

1. Download the JAR for your loader and Minecraft version from
   [Modrinth](https://modrinth.com/mod/simple-economies/versions) and put it in the server's `mods/` folder. On Fabric,
   add [Fabric API](https://modrinth.com/mod/fabric-api) too.
2. Start the server once. This creates `config/simpleeconomy/config.json` with working defaults.
3. Edit that file if you want other prices or names, then run `/simpleeconomy reload`. Players can open `/menu` right away.

> **Important:** `currency.decimals` is locked in when the economy starts for the first time. If you want something other
> than 2, create the config file from the [example below](#configuration) **before** step 2.

### Backups

Data lives in `<world>/data/simpleeconomy/`. To back it up or restore it, stop the server and copy the **whole world
folder**. Restoring the data folder alone can lose or duplicate items.

## Using shops

**Selling:** open `/shop`, choose **Sell an item** and click an item in your inventory. Then set:

1. **Items per purchase:** how many items a buyer gets each time. This starts at 1.
2. **Price per purchase:** what the buyer pays for that whole amount, not for each item.
3. **Stock:** how many items you put in the shop.

For example, 16 items per purchase, a price of 20 coins and 64 items in stock means buyers pay 20 coins for 16 items, and
you have 4 purchases to sell. To change the price or the amount later, click the listing in `/shop`.

**Buying** starts in `/shops`. Click a listing to see the price, items per purchase and stock. Choose a preset or
enter a custom amount, then check the item count and total before you pay. Items that don't fit in your inventory
wait in `/inbox`.

**Confirming:** the last button of a purchase, a sale, a new listing or a buy order works like this:

- **With [Better-UI](https://github.com/sennecools/Better-UI) 3.5.0 or newer:** click the button as usual, or press Enter.
- **With an older Better-UI, or without it:** hold **Shift** and left-click the button named **Shift-click**. A normal
  click only shows a reminder.

The same goes for buying a slot, featuring or removing your own listing and cancelling a buy order.

Good to know:

- A purchase is always the full amount. If 12 items are left and a purchase needs 16, the listing is sold out until the
  seller adds stock. The seller can still take the 12 items back.
- An item that doesn't stack, such as an enchanted sword, is sold **one at a time**. Its listing closes when the item is sold
  or taken back. In the marketplace, such items with the same price in one shop share one icon; click it to choose one.
  If you have several exact copies, you can still sell them in one listing.
- Buy orders and selling items back to an admin shop work **per item**, also when the listing sells 16 at a time.
- Online sellers get a coloured chat line when something sells; hover over it to see who bought. Quick sales in a row are
  combined. Sales made while the seller was offline are summed up in one message when they join.

## Trading with a player

![Steve and Mila offering items and coins in the trade menu](docs/screenshots/economy-trade.png)

1. Type `/trade <player>`. They get a chat line with **[Accept]** and **[Decline]**. Nothing opens until they accept.
2. Click items in your inventory to offer the stack, or right-click to offer one at a time. Click the coins to type an
   amount. Click an offered item to take it back.
3. Press **Ready** when you like both offers. If anything changes, Ready goes off for both players and is blocked for 3
   seconds, and the change is marked.
4. The last screen shows exactly what you give and what you get. Hold **Shift** and left-click to confirm. With
   Better-UI 3.9.0 or newer you click the button as usual.

Your items stay in your inventory until both players have confirmed. What happens when something goes wrong:

| What happens | Result |
|---|---|
| You close the menu, leave, die or use `/trade cancel` before both have confirmed | The trade is cancelled and nothing moves |
| You had another menu open when the request was accepted | It stays open. Click **[Open trade]** or type `/trade open` when you are ready |
| You use or drop an offered item | It leaves your offer, and both players have to press Ready again |
| Someone no longer has enough coins, or would go over the maximum balance | The trade does not go through and both keep their items and coins |
| Your inventory is full | The items wait in `/inbox` |
| Someone leaves while the trade is being finished | It still finishes. Their items wait in `/inbox` |
| The server crashes while the trade is being finished | It went through completely, or everyone gets their own items back in `/inbox` at the next join |

Good to know:

- An unanswered request ends after 60 seconds. You can have 3 open requests at a time, and after a request ends without a
  trade you wait 30 seconds before you ask the same player again.
- Trading works between dimensions, but not in creative or spectator mode. Worn armor and the offhand can't be offered.
- A renamed item shows its real item ID, so nobody can sell you paper as a diamond.
- Items with an extreme amount of data, or that would not save correctly, can't be traded.
- **No more requests?** Use `/requests mute trade`, or click **[Stop these requests]** after you decline one. The other
  player only reads that you are not taking requests right now. `/requests unmute trade` turns them on again. With
  Better-UI 3.9.0 or newer there is also a switch under **Notifications** in its options.

## Playing games

`/games` opens the lobby with Coinflip, Pig race and Connect four. The games never create coins: winners are paid from the
stakes of the players.

![Games lobby with Coinflip, Pig race and Connect four](docs/screenshots/economy-games.png)

**Pig race**

- There is one race at a time for the whole server. The first stake starts a countdown of 40 seconds to join.
- Back one of four pigs: Truffle, Biscuit, Hamlet or Turbo. Each wins one race in four on average. You can add coins to
  your pig until the start, but not switch. To switch, take your stake back first.
- The backers of the winner share the pot by stake. Example: you put 100 on the winner, someone else 50, and the other pigs
  got 450. You get 400 coins and they get 200.
- Anyone can watch without a stake.

**Connect four**

![Connect four board with red and gold pieces](docs/screenshots/economy-connect4.png)

- Ask a player with or without a stake. Nothing happens and no coins move until they accept in chat.
- Four in a row wins: across, up or diagonal. The winner gets both stakes.
- You have 30 seconds per turn. Out of time means you lose. So does giving up, which takes two clicks.
- Closing the screen does not stop the clock. `/connect4` brings you back.
- If you lose your connection on your turn, the clock stands still for up to 30 seconds per game.

**When you get your coins back**

| What happened | Coins |
|---|---|
| You take your stake back or leave the server before the race starts | You get your stake back |
| Fewer than two different pigs were backed | Everybody gets their stake back |
| Nobody backed the winner | Everybody gets their stake back |
| Connect four ends in a draw | Both players get their stake back |
| The server stops or crashes before the result is saved | Everybody gets their stake back at the next start |
| You leave the server during a race | The race goes on. A win is paid to your balance |

A refund is always the full stake, without a fee. If you were away, chat tells you the result when you join again.

**Turning invites off:** click `Chat invites` in `/games`. It covers all games, also coinflip challenges, and works without
Better-UI. `/requests mute connect4` stops only Connect four requests and pig race messages, and `/requests unmute connect4`
turns them back on.

## Commands and permissions

| Command | What it does | Permission node | Default |
|---|---|---|---|
| `/menu`, `/economy` | Open the main menu | `simpleeconomy.use` | Everyone |
| `/bal` | Show your balance | `simpleeconomy.use` | Everyone |
| `/bal <player>` | Show someone else's balance | `simpleeconomy.use` and `simpleeconomy.balance.others` | Everyone |
| `/baltop` | Richest players | `simpleeconomy.use` | Everyone |
| `/transactions [page]` | Your history | `simpleeconomy.use` | Everyone |
| `/inbox` | Claim bought or returned items | `simpleeconomy.use` | Everyone |
| `/pay <player> <amount>` | Send money | `simpleeconomy.pay` | Everyone |
| `/shops` | Browse the marketplace | `simpleeconomy.shop` | Everyone |
| `/shop [player]` | Manage your shop, or visit someone else's | `simpleeconomy.shop` | Everyone |
| `/trade <player>` | Ask a player to trade | `simpleeconomy.trade` | Everyone |
| `/trade accept\|decline <player>` | Answer a trade request | `simpleeconomy.trade` | Everyone |
| `/trade open` | Open a trade that waits for you | `simpleeconomy.trade` | Everyone |
| `/trade cancel` | Cancel your trade, or take back your requests | `simpleeconomy.trade` | Everyone |
| `/requests accept\|decline <id>` | Used by the chat buttons | None | Everyone |
| `/requests mute\|unmute <type>` | Stop or allow requests, for example `trade` | None | Everyone |
| `/daily` | Open the daily rewards calendar | `simpleeconomy.daily` | Everyone |
| `/coinflip` | Open the coinflip lobby | `simpleeconomy.coinflip` | Everyone |
| `/coinflip <amount> [heads\|tails] [player]` | Start a challenge, on heads if you don't pick a side | `simpleeconomy.coinflip` | Everyone |
| `/coinflip accept\|cancel <id>` | Accept a challenge, or cancel your own | `simpleeconomy.coinflip` | Everyone |
| `/games` | Open the games lobby | `simpleeconomy.games` | Everyone |
| `/race` | Join or watch the pig race | `simpleeconomy.games` | Everyone |
| `/race <pig> <amount>` | Back a pig, or add coins to it | `simpleeconomy.games` | Everyone |
| `/race leave` | Take your stake back before the start | `simpleeconomy.games` | Everyone |
| `/connect4` | Go back to your game, or choose a player | `simpleeconomy.games` | Everyone |
| `/connect4 <player> [stake]` | Ask a player to play, for free if you leave out the stake | `simpleeconomy.games` | Everyone |
| `/connect4 accept\|decline <player>` | Answer a request | `simpleeconomy.games` | Everyone |
| `/connect4 cancel` | Withdraw your request | `simpleeconomy.games` | Everyone |
| `/requests mute\|unmute <type>` | Stop or allow a type of request, such as `connect4` | None | Everyone |
| Admin shops button in `/shops` | Manage server-owned shops | `simpleeconomy.admin.shop` | Operator level 2 |
| `/eco add\|remove\|set <player> <amount>` | Change a balance | `simpleeconomy.admin` | Operator level 2 |
| `/eco import-legacy [--dry-run]` | Import data from 1.x | `simpleeconomy.admin.import` | Operator level 2 |
| `/simpleeconomy reload` | Reload the config | `simpleeconomy.admin.reload` | Operator level 2 |

On **NeoForge**, LuckPerms and similar mods can change who has each node. **Fabric** has no permission nodes: the defaults
in the table always apply. Both players need `simpleeconomy.trade` to trade.

## Configuration

This is the complete default `config/simpleeconomy/config.json`. You can copy it as is.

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
    "milestoneBonuses": { "7": "500", "14": "1500", "28": "5000" },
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
  },
  "trade": {
    "enabled": true,
    "requestSeconds": 60,
    "cooldownSeconds": 30,
    "itemPlaces": 9,
    "taxBps": 0
  },
  "games": {
    "pigRace": {
      "enabled": true,
      "minStake": "10",
      "maxStake": "100000",
      "houseFeeBps": 0,
      "joinSeconds": 40,
      "raceSeconds": 12,
      "announceEverySeconds": 120
    },
    "connectFour": {
      "enabled": true,
      "minStake": "10",
      "maxStake": "100000",
      "houseFeeBps": 0,
      "turnSeconds": 30,
      "warnSeconds": 10,
      "disconnectGraceSeconds": 30,
      "requestSeconds": 60,
      "cooldownSeconds": 30
    }
  }
}
```

For a dollar-style currency, change only the `currency` block. Amounts then look like `$1,250.50`:

```json
"currency": {
  "singular": "dollar",
  "plural": "dollars",
  "symbol": "$",
  "symbolFirst": true,
  "decimals": 2,
  "grouping": true,
  "hideZeroFraction": true
}
```

How to edit it:

- **Money goes in quotes**, with a dot for decimals and no currency symbol: `"250"` or `"12.50"`. Other numbers have no quotes.
- **`Bps` settings are percentages times 100:** `100` is 1%, `500` is 5%, `10000` is 100%.
- **Keep every key and add no comments.** Missing keys, unknown keys and comments are errors. Only the whole `trade` and
  `games` sections may be missing, as in configs from before 2.4.0. A missing section uses the defaults above.
- **Made a mistake?** `/simpleeconomy reload` tells you what is wrong and keeps the old settings. At server start, a broken
  config keeps the economy off until you fix it and restart. The reason is in the server log.

`configVersion` is the file format. Leave it at `2`.

**`currency`**: how money looks

| Key | Meaning |
|---|---|
| `singular`, `plural` | Currency name for one and for more, up to 32 characters each |
| `symbol` | Shown instead of the name, for example `"$"`. Leave empty to use the name. Up to 8 characters |
| `symbolFirst` | `true` shows `$100`, `false` shows `100 $` |
| `decimals` | Digits after the dot, 0 to 6. **Fixed after the first start.** With `0`, also set `minPayAmount` to `"1"` |
| `grouping` | `true` shows `1,000,000` instead of `1000000` |
| `hideZeroFraction` | `true` shows `100` instead of `100.00` |

**`accounts`**: balances and payments

| Key | Meaning |
|---|---|
| `startingBalance` | Money a new player gets |
| `maxBalance` | The most money one player can hold |
| `minPayAmount` | Smallest amount for `/pay` |
| `baltopSize` | Players shown in `/baltop`, 1 to 100 |
| `historyPageSize` | Entries per `/transactions` page, 1 to 100 |

**`market`**: player shops, marketplace and buy orders

| Key | Meaning |
|---|---|
| `salesTaxBps` | Tax taken from what the seller earns. `0` turns it off. Admin shops are not taxed |
| `baseSlots` | Free listing slots per shop |
| `maxExtraSlots` | Extra slots a player can buy |
| `extraSlotPrice` | Price of each extra slot |
| `featuredPrice` | Price to feature a listing in the marketplace |
| `featuredDurationSeconds` | How long it stays featured. `86400` is one day |
| `maxFeaturedListings` | Featured listings at the same time, for the whole server |
| `maxUnitPrice` | Highest price for one purchase in a shop. For buy orders and buyback: highest price for one item |
| `maxListingStock` | Most items in one listing, purchase or buy order |
| `maxShopNameLength` | Longest shop name, up to 64 |
| `buyOrdersEnabled` | Lets players create new buy orders |
| `maxOpenBuyOrders` | Open buy orders per player |

**`daily`**: daily rewards

| Key | Meaning |
|---|---|
| `zone` | Time zone that decides when a new day starts, for example `"Europe/London"` |
| `cycleRewards` | Reward for each day of the cycle, then it starts over. Must have 7, 14 or 30 amounts |
| `milestoneBonuses` | Extra money on a streak day, written as `"day": "amount"`. Use `{}` for none |
| `resetOnMissedDay` | `true` restarts the streak after a missed day, unless a grace day covers it |
| `remindOnJoin` | Sends a clickable reminder to players who have not claimed yet |

Every 7th streak day earns a grace day that covers one missed day. A player can hold one at a time.

**`coinflip`**

| Key | Meaning |
|---|---|
| `enabled` | Turns coinflip on or off |
| `minStake`, `maxStake` | Lowest and highest bet |
| `houseFeeBps` | Cut taken from the pot before the winner is paid |
| `challengeTimeoutSeconds` | An unanswered challenge expires and is refunded after this time |
| `maxOpenChallengesPerPlayer` | Open challenges per player |
| `animationTicks` | Length of the flip animation. `20` is one second |

**`trade`**: trading between players

| Key | Meaning |
|---|---|
| `enabled` | Turns trading on or off. Turning it off cancels trades that are still open |
| `requestSeconds` | How long a request stays open, 10 to 600. Also how long an accepted trade waits for both players to open it |
| `cooldownSeconds` | Wait before asking the same player again after a request ended without a trade, 0 to 3600 |
| `itemPlaces` | Stacks each player can offer, 1 to 9 |
| `taxBps` | Tax on the coins a player receives. `0` turns it off |

Configs from before 2.4.0 don't have this section and are not changed. Add it with all five keys if you want other values.

**`games.pigRace`**

| Key | Meaning |
|---|---|
| `enabled` | Turns the pig race on or off. A race that is already open still finishes |
| `minStake`, `maxStake` | Lowest and highest total stake of one player in a race |
| `houseFeeBps` | Cut taken from the pot. It is never more than the losing stakes, so a winner never loses coins |
| `joinSeconds` | Time to join after the first stake, 10 to 300 |
| `raceSeconds` | Length of the race, 10 to 15 |
| `announceEverySeconds` | Least time between two chat messages about a new race, 0 to 3600 |

**`games.connectFour`**

| Key | Meaning |
|---|---|
| `enabled` | Turns new games and requests on or off. Games that are already running still finish |
| `minStake`, `maxStake` | Lowest and highest stake per player. Free games are always possible |
| `houseFeeBps` | Cut taken from both stakes together, never more than one stake |
| `turnSeconds` | Time per turn, 10 to 300 |
| `warnSeconds` | The clock turns red for this many seconds at the end of a turn, 0 to `turnSeconds` |
| `disconnectGraceSeconds` | How long the clock can stand still per game for a player who lost connection, 0 to 300 |
| `requestSeconds` | An unanswered request ends after this time, 10 to 600 |
| `cooldownSeconds` | Wait before asking the same player again, 0 to 3600 |

A reload changes new races and games. One that is already running keeps its times.

**`interest`**: weekly interest on savings

| Key | Meaning |
|---|---|
| `enabled` | Turns interest on or off |
| `rateBps` | Interest per week. `100` is 1% |
| `maxPayout` | The most one player can get per week |
| `minimumBalance` | Players whose balance dropped below this during the week get nothing |

Interest is paid after each week ends (Monday 00:00 UTC), based on the player's lowest balance that week. Only players
with a payment, shop sale, trade with coins, coinflip, game stake or other real transaction that week get it. Daily rewards and
admin changes don't count.

**`storage`**: database. The defaults suit almost every server, and changes need a restart.

| Key | Meaning |
|---|---|
| `writerQueueCapacity`, `readerQueueCapacity` | How many database writes and reads can wait in line, at least 16 |
| `busyTimeoutMillis` | How long to wait for a locked database |
| `slowOperationWarnMillis` | Logs a warning when a database action takes longer than this |
| `shutdownTimeoutSeconds` | How long the server waits for unsaved changes when it stops |
| `backupsToKeep` | Automatic database backups to keep. They are made only when a mod update changes the database format |

## Optional Integrations

- **[Better UI](https://github.com/sennecools/Better-UI)** 4.2.0 or newer on server and client: news such as a sale, a
  filled buy order, your daily reward or a trade request also slides in at the top right. Players without it get chat lines.
- **[Better Leveling](https://github.com/sennecools/Better-Leveling):** coin rewards, a cosmetic shop and paid daily rerolls.
- **[Better TabList](https://modrinth.com/mod/better-tablist):** show balances in the tab list.
- **[Better-RTP](https://github.com/sennecools/Better-RTP):** charge coins for random teleports.
- **Quest rewards:** run `/eco add Steve 100` from the console or a command block. Selectors like `@p` do not work.
- **Developers:** the [API contract](https://github.com/sennecools/SimpleEconomy/blob/master/docs/contracts.md) describes what other mods can call.

## Upgrading from an older 2.x

Stop the server, back up the whole world folder, replace the JAR and start again. The database is updated on the first
start and older versions cannot open it afterwards. Your config keeps working. Coming from 2.0.0 or 2.1.0, existing
listings keep their price and sell 1 item per purchase. The [changelog](https://github.com/sennecools/SimpleEconomy/blob/master/CHANGELOG.md) lists what
changed.

### Checking the data before 2.4.0

The server moves all data by itself. To be sure beforehand, the
[upgrade script](https://github.com/sennecools/SimpleEconomy/blob/master/scripts/upgrade_data.py) does the same upgrade on a
temporary copy and compares every row of every table. It also works while the server runs and changes nothing. It needs
Python 3 and `rollback_games.py` in the same folder.

```sh
python3 upgrade_data.py --database <world>/data/simpleeconomy/economy.sqlite
```

With `--apply` and a stopped server it upgrades the database itself, after making a copy beside it. If one row is different,
it takes everything back.

### Going back from 2.5.0 to 2.4.0

Stop the server, put the 2.4.0 JAR back and start again. Both versions use the same database, so nothing is lost and you
need no script. The sold out listings that 2.5.0 closed stay closed. They held no items or coins, so sellers can simply list
again.

To undo those closed listings too, you need a copy of the **whole world folder** made with the server stopped, before the
update. Restoring it undoes everything players did since then, so only do this right after the update.

### Going back from 2.4.0 to 2.3.0

You often don't have to. To stop the games, set `enabled` to `false` for both under `games`. To stop trading, do the same
under `trade`. Then run `/simpleeconomy reload`. Open races and games still finish, and open trades are cancelled.

To really put 2.3.0 back, use the
[rollback script](https://github.com/sennecools/SimpleEconomy/blob/master/scripts/rollback_games.py). It needs Python 3 and
keeps every payment, sale and balance. **Do not restore a backup for this:** that undoes everything since the update.

1. Set both games to `"enabled": false`, restart the server once with the new JAR and stop it again. This refunds every open
   stake.
2. Copy the whole world folder and the config to a safe place.
3. Check first. This changes nothing:

   ```sh
   python3 rollback_games.py --database <world>/data/simpleeconomy/economy.sqlite --config <server>/config/simpleeconomy/config.json
   ```
4. If it says `Ready`, run the same command again with `--apply` at the end. It copies both files, then removes the game
   tables from the database and the `trade` and `games` sections from the config, because 2.3.0 refuses both.
   If it says `Refused`, nothing was changed and it tells you why.
5. Put the 2.3.0 JAR back and start the server.

Finished trades and games stay finished. If the server stopped halfway through a trade, 2.3.0 sorts it out when each player
joins. Traded items that still wait in `/inbox` are then marked `Handoff return` instead of `Trade`. Players who muted
requests stay muted if you update again. Your changes to the `trade` and `games` settings are only in the copy of the config.

### Going back to an older version

This is about going back to 2.2.0 or older, or when the script above cannot be used. If you put the old JAR back without
restoring the database, the economy stays off. Nothing is damaged, but you need the database from before the update. There
are two ways to get it. **Both lose data, so do this soon after the update.**

**Restore the whole world backup** you made before the update. This is the safe way, because items and money match again.
Everything players did in the world since then is gone.

**Restore only the database.** The mod saves a copy in `<world>/data/simpleeconomy/` right before it updates the database.
The file name tells you the old database format and when the copy was made, in UTC:

| Backup file | Database format | JAR you need |
|---|---|---|
| `economy.sqlite.v1-<yyyyMMddHHmmss>.bak` | 1 | One that supports format 1 or 2 |
| `economy.sqlite.v2-<yyyyMMddHHmmss>.bak` | 2 | One that supports format 2 |
| `economy.sqlite.v3-<yyyyMMddHHmmss>.bak` | 3 | One that supports format 3, such as 2.3.0 |

Choose the JAR by this format, **not by its version number**. Some builds labelled 2.0.0 support only format 1, others
support format 2, just like 2.1.0. The safest choice is the exact JAR file you ran right before the update, so keep it. A
JAR that is too old does not change the database. It keeps the economy off and logs
`database schema v2 is newer than supported v1`.

1. Stop the server and copy the whole world folder to a safe place.
2. In `<world>/data/simpleeconomy/`, delete `economy.sqlite`, `economy.sqlite-wal` and `economy.sqlite-shm`. The last two
   may not be there.
3. Copy the backup file from the time of the update and name the copy `economy.sqlite`.
4. Remove the `trade` and `games` sections from `config/simpleeconomy/config.json` if they are there. Older versions refuse
   them.
5. Put the matching JAR back and start the server.

> **Warning:** the database goes back to the moment of the update, but the world does not. Every payment, sale, daily
> reward, coinflip, game and new listing since then is undone. Items bought or taken out of a shop after the update stay
> with the player and are also back in the shop. Items put in a shop after the update are gone. Traded items stay with
> their new owner, but the coins of the trade go back.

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

## Building from source

You need Git and Java 21. The Gradle wrapper downloads everything else.

```sh
git clone https://github.com/sennecools/SimpleEconomy.git
cd SimpleEconomy
./gradlew :1.21.1-neoforge:build
```

This builds and tests one target. Targets are named `<minecraft version>-<loader>`, from `1.21-fabric` to
`1.21.11-neoforge`. The JAR ends up in `versions/<target>/build/libs/` as
`simpleeconomy-<loader>-<minecraft version>-<mod version>.jar`. The `-sources.jar` next to it is not for servers.

[CI](https://github.com/sennecools/SimpleEconomy/actions/workflows/ci.yml) builds and tests all 24 targets on every push
to `master` and every pull request, and keeps the JARs as a download on each run.

## License

[MIT](LICENSE)

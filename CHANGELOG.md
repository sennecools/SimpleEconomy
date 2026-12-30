# Changelog

## 2.6.0

**New notices**

- With Better-UI 4.2.0 or newer, news slides in at the top right: an item sold, a buy order filled, new items in your
  inbox, your daily reward, and trade, game and coinflip invitations. A chat line stays where you have to click it or may
  want to read it again.
- Notices can include stock remaining, progress on an order, waiting items, daily rewards and the time left to answer an
  invitation. Older clients can still read the original message.
- Invitation notices can be answered with **Y** to accept or **N** to decline, keys you can change in Controls. An answer
  that costs coins first opens the confirm screen.
- Sales now read `+ Sold 16x Ender Pearl for 180 coins` in colour. Hover over the line to see who bought it.
- Every filled buy order also keeps its own coloured chat line that opens your inbox when clicked.
- Without Better-UI, new inbox items are such a chat line too. Purchases, trades and withdrawals no longer add an extra
  inbox message, because they already tell you where your items are.
- Sales that happened while you were away are still summed up in one line when you join.
- Your config, database and older clients keep working.

## 2.5.0

**Unique items in shops**

- A sword, tool or other item that doesn't stack is now sold one at a time. When you have one of it, **Sell an item** only
  asks for a price and category, and buyers get one **Buy 1 item** button.
- The listing closes by itself when the item is sold or taken back, so it no longer uses a shop slot.
- Several of these items with the same price in one shop share one icon in the marketplace. Click it to choose the one
  you want. You see each item with its own enchantments and name.
- If somebody else was faster, you get "No longer available" and never another item.
- Do you have several exact copies? Then you can still sell them together in one listing and add more later.

**Marketplace**

- Sold out listings now come last in every sort order. In your own shop they stay in their normal place.

**For server owners**

- The first start closes old player listings of one unstackable item that are already sold out or empty. The log says how
  many. Coins, items and inboxes are not changed. Admin shops and items of removed mods are left alone.
- The database format is the same as in 2.4.0, so you can put the 2.4.0 JAR back. See
  [Going back from 2.5.0 to 2.4.0](https://github.com/sennecools/SimpleEconomy/blob/master/README.md#going-back-from-250-to-240).
- Your config keeps working and has no new settings.

## 2.4.0

**Back up your world first.** The first start updates the database, and 2.3.0 and older cannot open it afterwards. If you
want to go back, a script does that and keeps all payments and balances. See
[Going back from 2.4.0 to 2.3.0](https://github.com/sennecools/SimpleEconomy/blob/master/README.md#going-back-from-240-to-230).

Your config keeps working and is not changed. To change the settings of trading or the games, add the
[`trade` or `games` section](https://github.com/sennecools/SimpleEconomy/blob/master/README.md#configuration) yourself.

**Trading**

- New: `/trade <player>` lets two players swap items and coins. The other player gets one chat line with **[Accept]** and
  **[Decline]**. Nothing opens before they accept.
- Both players see both offers live. After every change both have to press Ready again, and Ready is blocked for 3
  seconds. A last screen then shows exactly what you give and what you get.
- Your items stay in your inventory until both players confirm. Then items and coins move together or not at all, also if
  the server crashes. Items that don't fit wait in `/inbox`.
- Don't want trade requests? Click **[Stop these requests]** after you decline one, or use `/requests mute trade`.
  `/requests unmute trade` turns them on again.
- New permission `simpleeconomy.trade`, for everyone by default. Server owners can turn trading off, add a tax and change
  the request time, the cooldown and the number of item places.

**Games**

- New: `/games` opens a lobby with Coinflip and two new games. The Coinflip button in the main menu is now **Games**, and
  `/coinflip` still works as before.
- **Pig race** (`/race`): back one of four pigs with coins. The backers of the winner share the pot. There is one race at a
  time for the whole server, and anyone can watch.
- **Connect four** (`/connect4`): ask another player, for coins or for free. The game starts only when they accept in chat.
- You get your full stake back when you leave a race before the start, when fewer than two pigs were backed, when nobody
  backed the winner, after a draw, and when the server stops before the result is saved.
- One switch in `/games` turns all game invites in chat off, including coinflip challenges. It works without Better-UI too.
- New permission `simpleeconomy.games`, for everyone by default. Both games are on by default. Server owners can turn each
  one off and change the stakes, the times and an optional house fee.

**Other changes**

- The spinning coin in Coinflip no longer gives the result away before it lands.
- Items with an extreme amount of data (over 60,000 bytes) can no longer be put in a shop, sold to a buy order or sold
  back to an admin shop. A server crash at the wrong moment could lose them. You keep the item and get a message.
- For developers: `TransactionType` has the new values `TRADE`, `GAME_ESCROW`, `GAME_PAYOUT` and `GAME_REFUND`.

## 2.3.0

- With Better-UI 3.6.0 or newer you can choose which messages you get, under **Notifications** in its options. There is
  a switch for shop sales, buy orders, new items in your inbox, the daily reward reminder and coinflip invites.
  Everything is on until you turn it off.
- Sales you were not told about are not lost. Your coins arrive as always, `/transactions` lists every sale, and after
  you turn the messages back on you get the total at your next sale or the next time you join.
- Items still go to your `/inbox`, and the message at login that items are waiting there always stays. So do messages
  about payments and refunds, and replies to your own commands and clicks.

## 2.2.0

**Back up your world first.** The first start updates the database, and 2.0.0 and 2.1.0 cannot open it afterwards. A copy
of the old database is saved next to it. See
[Going back to an older version](https://github.com/sennecools/SimpleEconomy/blob/master/README.md#going-back-to-an-older-version)
before you restore it: everything that happened in the economy after the update is lost.

Your config keeps working and is not changed. Existing listings keep their price and sell 1 item per purchase.

- Shop listings now have an amount per purchase. A seller can ask 20 coins for 16 items, and buyers pay that exact price
  for every 16 items they get.
- Listings show the price, how many items you get per purchase and the stock as separate lines. The number on the item
  is what you get per purchase (up to one stack), no longer the stock.
- The buy menu shows how many items you get and the total before you pay. Options you can't use say why.
- The sell menu has separate steps for items per purchase, price per purchase and stock, and sums up the deal before you
  list it. You can change the amount per purchase of an existing listing too.
- The last step of a purchase, sale, new listing or buy order is now a **shift-click**, so you don't confirm by accident.
  The same goes for buying a slot, featuring or removing your own listing and cancelling a buy order. With Better-UI
  3.5.0 or newer you click the button as usual.
- Admin shop listings can use an amount per purchase as well.
- Online sellers get a message with the buyer, the items and the coins they earned. Quick sales in a row are combined.
  After a join, one message gives the total sales, items and coins from while you were away.
- Buyback and buy orders still work per item. A listing can't buy items back for more than it sells them for.
- `market.maxUnitPrice` now limits the price of one purchase in a shop. For buy orders and buyback it is still the price
  of one item.
- Menu items can no longer be moved by other mods.

## 2.1.0

**Back up your world first.** The first start updates the database, and 2.0.0 cannot open it afterwards. A copy of the
old database is saved next to it, but going back to 2.0.0 safely needs a backup of the whole world folder.

Your config keeps working and is not changed. To get the new milestone bonuses, set `daily.milestoneBonuses` to
`{ "7": "500", "14": "1500", "28": "5000" }` yourself. New configs already have them.

- Every 7th daily streak day earns a grace day that covers one missed day. Players can hold one at a time, and the
  daily menu shows it.
- New configs pay milestone bonuses on streak days 7, 14 and 28 instead of only day 7.
- Claiming a daily reward at the maximum balance now keeps the streak going. The reward itself is still not paid.
- Weekly interest only goes to players with a payment, trade, coinflip or other real transaction that week. Daily
  rewards, interest and admin changes don't count.
- Admin shops can no longer buy items back for more than they sell them for. Existing listings that do refuse buyback
  until you fix the price.
- The sell screen shows the total, the tax and what you get if everything sells.
- The JAR now includes the MIT license.
- For developers: `DailyStatus` has a new `graceDays` field. The old constructor still works.

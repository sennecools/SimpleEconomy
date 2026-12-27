# Changelog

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

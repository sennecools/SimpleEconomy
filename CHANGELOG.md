# Changelog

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

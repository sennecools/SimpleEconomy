package com.simpleeconomy.ui;

import com.simpleeconomy.core.Money;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListingTextTest {
    private static final Money COINS = new Money(Money.DEFAULT_CURRENCY);
    private static final Money DOLLARS = new Money(new Money.Currency("dollar", "dollars", "$", true, 2, true, false));
    private static final Money WHOLE = new Money(new Money.Currency("gem", "gems", "", true, 0, true, true));
    private static final Pattern CLIENT_3_4_0 = Pattern.compile("Price: (.+) each");
    private static final long MAX_ITEMS = 10_000;
    private static final int MAX_LORE = 256;

    private static ListingText unlimited(Money money, long price, long bundleSize) {
        return new ListingText(money::format, price, bundleSize, OptionalLong.empty(), MAX_ITEMS);
    }

    private static ListingText stocked(long price, long bundleSize, long stock) {
        return new ListingText(COINS::format, price, bundleSize, OptionalLong.of(stock), MAX_ITEMS);
    }

    @Test
    void aSingleItemKeepsTheOldPriceLine() {
        ListingText text = stocked(2_000, 1, 28);

        assertEquals("Price: 20 coins each", text.priceLine());
        assertEquals("Per purchase: 1 item", text.perPurchaseLine());
        assertEquals("Stock: 28", text.stockLine());
        assertEquals("Buys at: 1 coin", text.buybackLine(100));
        assertEquals("Now: 20 coins each", text.nowLine());
    }

    @Test
    void aBundleShowsThePurchaseAndTheItemPrice() {
        ListingText text = stocked(2_000, 16, 28);

        assertEquals("Price: 20 coins for 16 items, 1.25 coins each", text.priceLine());
        assertEquals("Per purchase: 16 items", text.perPurchaseLine());
        assertEquals("Stock: 28", text.stockLine());
        assertEquals("Buys at: 1 coin per item", text.buybackLine(100));
        assertEquals("Now: 20 coins for 16 items", text.nowLine());
    }

    @Test
    void anInexactItemPriceSaysSo() {
        assertEquals("Price: 10 coins for 3 items, about 3.33 coins each", unlimited(COINS, 1_000, 3).priceLine());
        assertEquals("Price: 20 coins for 3 items, about 6.67 coins each", unlimited(COINS, 2_000, 3).priceLine());
        assertEquals("Price: $10.00 for 3 items, about $3.33 each", unlimited(DOLLARS, 1_000, 3).priceLine());
        assertEquals("Price: 7 gems for 2 items, about 4 gems each", unlimited(WHOLE, 7, 2).priceLine());
        assertEquals("Price: 3 coins for 2 items, 1.50 coins each", unlimited(COINS, 300, 2).priceLine());
    }

    @Test
    void aTinyItemPriceIsNeverShownAsFree() {
        assertEquals("Price: 0.01 coins for 64 items, under 0.01 coins each", unlimited(COINS, 1, 64).priceLine());
        assertEquals("Price: $0.01 for 3 items, under $0.01 each", unlimited(DOLLARS, 1, 3).priceLine());
        assertEquals("Price: 1 gem for 16 items, under 1 gem each", unlimited(WHOLE, 1, 16).priceLine());
        assertEquals("Price: 0.01 coins for 2 items, about 0.01 coins each", unlimited(COINS, 1, 2).priceLine());
        assertEquals("Price: 0.02 coins for 2 items, 0.01 coins each", unlimited(COINS, 2, 2).priceLine());
    }

    @Test
    void hugeAmountsDoNotOverflowTheItemPrice() {
        assertEquals("Price: 92,233,720,368,547,758.07 coins for 2 items, about 46,116,860,184,273,879.04 coins each",
                unlimited(COINS, Long.MAX_VALUE, 2).priceLine());
        assertEquals("Price: 0.01 coins for 9223372036854775807 items, under 0.01 coins each",
                unlimited(COINS, 1, Long.MAX_VALUE).priceLine());
    }

    @Test
    void everyPriceLineIsReadableForClient340() {
        for (Money money : new Money[] {COINS, DOLLARS, WHOLE}) {
            for (long price : new long[] {1, 2, 99, 100, 2_000, 123_456_789}) {
                for (long size : new long[] {1, 2, 3, 16, 64, 1_000}) {
                    ListingText text = unlimited(money, price, size);
                    Matcher line = CLIENT_3_4_0.matcher(text.priceLine());
                    assertTrue(line.matches(), text.priceLine());
                    assertTrue(line.group(1).startsWith(money.format(price)), text.priceLine());
                    assertEquals(size == 1, line.group(1).equals(money.format(price)), text.priceLine());
                }
            }
        }
    }

    @Test
    void stockCountsItemsAndNamesTheRest() {
        assertEquals("Stock: Unlimited", unlimited(COINS, 100, 16).stockLine());
        assertEquals("Stock: 0", stocked(100, 16, 0).stockLine());
        assertEquals("Stock: 12", stocked(100, 16, 12).stockLine());
        assertEquals(Optional.of("Sold out: 12 left, a purchase needs 16"), stocked(100, 16, 12).restLine());
        assertEquals(Optional.empty(), stocked(100, 16, 0).restLine());
        assertEquals(Optional.empty(), stocked(100, 16, 16).restLine());
        assertEquals(Optional.empty(), unlimited(COINS, 100, 16).restLine());
    }

    @Test
    void onlyFullPurchasesCountAsAvailable() {
        assertEquals(OptionalLong.of(1), stocked(100, 16, 31).purchasesLeft());
        assertEquals(OptionalLong.of(2), stocked(100, 16, 32).purchasesLeft());
        assertEquals(OptionalLong.empty(), unlimited(COINS, 100, 16).purchasesLeft());
        assertTrue(stocked(100, 16, 15).soldOut());
        assertTrue(stocked(100, 1, 0).soldOut());
        assertFalse(stocked(100, 16, 16).soldOut());
        assertFalse(unlimited(COINS, 100, 16).soldOut());
    }

    @Test
    void theIconNeverShowsAWrongAmount() {
        assertEquals(16, unlimited(COINS, 100, 16).iconCount(64));
        assertEquals(64, unlimited(COINS, 100, 64).iconCount(64));
        assertEquals(1, unlimited(COINS, 100, 128).iconCount(64));
        assertEquals(1, unlimited(COINS, 100, 2).iconCount(1));
        assertEquals(1, unlimited(COINS, 100, 4_294_967_297L).iconCount(64));
    }

    @Test
    void buttonsNameItemsAndTheFullTotal() {
        ListingText bundle = stocked(2_000, 16, 64);
        assertArrayEquals(new long[] {1, 2, 4}, bundle.amounts());
        assertEquals("Buy 16 items", bundle.buyLabel(1));
        assertEquals("Total: 20 coins", bundle.totalLine(1));
        assertEquals("Buy 64 items", bundle.buyLabel(4));
        assertEquals("Total: 80 coins", bundle.totalLine(4));
        assertEquals("Buying: 32 items (2 purchases)", bundle.buyingLine(2));
        assertEquals("Buying: 16 items (1 purchase)", bundle.buyingLine(1));
        assertEquals("How many times 16 items?", bundle.amountPrompt());

        ListingText single = stocked(2_000, 1, 64);
        assertArrayEquals(new long[] {1, 16, 64}, single.amounts());
        assertEquals("Buy 1 item", single.buyLabel(1));
        assertEquals("Total: 320 coins", single.totalLine(16));
        assertEquals("Buying: 16 items", single.buyingLine(16));
        assertEquals("Buy how many?", single.amountPrompt());
        assertEquals("Total: too large", unlimited(COINS, Long.MAX_VALUE, 16).totalLine(2));
    }

    @Test
    void anImpossiblePurchaseSaysWhy() {
        ListingText text = stocked(2_000, 16, 40);
        assertEquals(Optional.empty(), text.unavailableLine(2, 4_000));
        assertEquals(Optional.of("Unavailable: you need 5 coins more"), text.unavailableLine(2, 3_500));
        assertEquals(Optional.of("Unavailable: only 40 in stock"), text.unavailableLine(4, 1_000_000));
        assertEquals(Optional.of("Unavailable: only 12 in stock"), stocked(2_000, 16, 12).unavailableLine(1, 0));
        assertEquals(Optional.of("Unavailable: none in stock"), stocked(2_000, 16, 0).unavailableLine(1, 0));
        assertEquals(Optional.of("Unavailable: at most 10000 items at once"),
                unlimited(COINS, 1, 5_000).unavailableLine(4, 1_000));
        assertEquals(Optional.of("Unavailable: the total is too large"),
                unlimited(COINS, Long.MAX_VALUE, 16).unavailableLine(2, Long.MAX_VALUE));
    }

    @Test
    void hugeBundlesNeverWrapOrThrow() {
        for (OptionalLong stock : new OptionalLong[] {OptionalLong.empty(), OptionalLong.of(Long.MAX_VALUE)}) {
            ListingText text = new ListingText(COINS::format, 2_000, Long.MAX_VALUE, stock, Long.MAX_VALUE);
            assertEquals("Buy 9223372036854775807 items", text.buyLabel(1));
            assertEquals("Buy 18446744073709551614 items", text.buyLabel(2));
            assertEquals("Buy 36893488147419103228 items", text.buyLabel(4));
            assertEquals("Buying: 36893488147419103228 items (4 purchases)", text.buyingLine(4));
            assertEquals("Total: 80 coins", text.totalLine(4));
            assertEquals(Optional.empty(), text.unavailableLine(1, 2_000));
            assertEquals(Optional.of(stock.isPresent() ? "Unavailable: only 9223372036854775807 in stock"
                    : "Unavailable: at most 9223372036854775807 items at once"), text.unavailableLine(2, Long.MAX_VALUE));
            assertEquals(1, text.maxPurchases(Long.MAX_VALUE));
        }
        ListingText dear = unlimited(COINS, Long.MAX_VALUE, 1);
        assertEquals("Total: too large", dear.totalLine(64));
        assertEquals(Optional.of("Unavailable: the total is too large"), dear.unavailableLine(64, 0));
    }

    @Test
    void theLargestPurchaseIsAlwaysPossible() {
        assertEquals(2, stocked(2_000, 16, 40).maxPurchases(1_000_000));
        assertEquals(1, stocked(2_000, 16, 40).maxPurchases(3_999));
        assertEquals(0, stocked(2_000, 16, 40).maxPurchases(1_999));
        assertEquals(0, stocked(2_000, 16, 40).maxPurchases(-5_000));
        assertEquals(0, stocked(2_000, 16, 15).maxPurchases(1_000_000));
        assertEquals(625, unlimited(COINS, 1, 16).maxPurchases(Long.MAX_VALUE));
        for (ListingText text : new ListingText[] {stocked(2_000, 16, 40), stocked(7, 1, 500), unlimited(COINS, 3, 7)}) {
            for (long balance : new long[] {0, 6, 7, 1_999, 2_000, 50_000}) {
                long most = text.maxPurchases(balance);
                assertTrue(most == 0 || text.unavailableLine(most, balance).isEmpty());
                assertTrue(text.unavailableLine(most + 1, balance).isPresent());
            }
        }
    }

    @Test
    void sellersReadWhatBuyersGet() {
        ListingText text = stocked(2_000, 16, 64);
        assertEquals("Items per purchase: 16", text.bundleLabel());
        assertEquals("Items for 20 coins", text.bundlePrompt());
        assertEquals("Price per purchase: 20 coins", text.priceLabel());
        assertEquals("Price for 16 items", text.pricePrompt());
        assertEquals("Put in stock: 64 items", text.stockLabel());
        assertEquals("Buyers pay 20 coins and get 16 items.", text.offerSentence());
        assertEquals("You put in 64 items = 4 purchases.", text.stockSentence());
        assertEquals("You put in 70 items = 4 purchases, 6 items left over.", stocked(2_000, 16, 70).stockSentence());
        assertEquals("You put in 17 items = 1 purchase, 1 item left over.", stocked(2_000, 16, 17).stockSentence());
        assertEquals("You put in 12 items, a purchase needs 16.", stocked(2_000, 16, 12).stockSentence());
    }

    @Test
    void aDraftWithoutAPriceSaysSo() {
        ListingText text = unlimited(COINS, 0, 1);
        assertEquals("Price per purchase: not set", text.priceLabel());
        assertEquals("Items per purchase", text.bundlePrompt());
        assertEquals("Price for 1 item", text.pricePrompt());
        assertEquals("Put in stock: Unlimited", text.stockLabel());
        assertEquals("The stock is unlimited.", text.stockSentence());
    }

    @Test
    void longItemLoreNeverPushesOutTheServerFacts() {
        ListingText text = stocked(2_000, 16, 28);
        List<String> facts = List.of(text.priceLine(), text.perPurchaseLine(), text.stockLine(), "Shop: Wood (Alex)", "Click to view");
        List<String> fake = List.of("Price: 1 coin for 64 items, under 0.02 coins each", "Per purchase: 64 items", "Stock: 999");
        int room = MAX_LORE - facts.size();
        for (int size : new int[] {0, 1, 3, room - 1, room, room + 1, MAX_LORE - 1, MAX_LORE}) {
            List<String> own = new ArrayList<>(Collections.nCopies(size, "A story about this item"));
            for (int i = 0; i < Math.min(size, fake.size()); i++) {
                own.set(size - 1 - i, fake.get(fake.size() - 1 - i));
                own.set(i, fake.get(i));
            }

            List<String> lore = ListingText.lore(own, facts, MAX_LORE);

            int kept = Math.min(size, room);
            assertEquals(kept + facts.size(), lore.size(), "own lines: " + size);
            assertEquals(own.subList(0, kept), lore.subList(0, kept), "own lines: " + size);
            assertEquals(facts, lore.subList(kept, lore.size()), "own lines: " + size);
            String shownPrice = lore.stream().filter(line -> CLIENT_3_4_0.matcher(line).matches()).reduce((a, b) -> b).orElseThrow();
            assertEquals(text.priceLine(), shownPrice, "own lines: " + size);
        }
    }

    @Test
    void rejectsImpossibleTerms() {
        assertThrows(IllegalArgumentException.class, () -> unlimited(COINS, 100, 0));
        assertThrows(IllegalArgumentException.class, () -> unlimited(COINS, -1, 1));
    }
}

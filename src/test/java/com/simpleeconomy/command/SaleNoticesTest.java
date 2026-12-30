package com.simpleeconomy.command;

import com.google.gson.JsonParser;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketResult;
import com.simpleeconomy.market.MarketService.SaleNotice;
import com.simpleeconomy.market.MarketStatus;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SaleNoticesTest {

    private static final LongFunction<String> MONEY = amount -> amount + " coins";
    private static final SaleNotice OAK = notice("Alex", "Oak Log", 1, 16, 19);
    private static final SaleNotice STONE = notice("Sam", "Stone", 2, 8, 10);
    private static final SaleNotice DIRT = notice("Kim", "Dirt", 1, 4, 5);
    private static final String OAK_NEWS = "+ Sold 16x Oak Log for 19 coins  hover for details";
    private static final String STONE_NEWS = "+ Sold 8x Stone for 10 coins  hover for details";
    private static final String DIRT_NEWS = "+ Sold 4x Dirt for 5 coins  hover for details";
    private static final String PLAIN_OAK_NEWS = "+ Sold 16x Oak Log for 19 coins  (hover for details)";

    private final UUID seller = UUID.randomUUID();
    private final FakeHost host = new FakeHost();
    private final Queue<Runnable> posted = new ArrayDeque<>();
    private final SaleNotices notices = new SaleNotices(host, posted::add, MONEY);

    private record Told(UUID seller, String message) {
    }

    /** Stored rows leave on a claim and return on a restore, as in the database. */
    private static final class FakeHost implements SaleNotices.Host {
        private final Set<UUID> online = new HashSet<>();
        private final Set<UUID> switchedOff = new HashSet<>();
        private final Map<UUID, List<SaleNotice>> stored = new HashMap<>();
        private final Queue<MarketStatus> claimProblems = new ArrayDeque<>();
        private final Queue<MarketStatus> restoreProblems = new ArrayDeque<>();
        private final List<Told> told = new ArrayList<>();
        private final List<UUID> claims = new ArrayList<>();
        private final List<List<SaleNotice>> restores = new ArrayList<>();
        private final List<SaleNotice> shown = new ArrayList<>();
        private final List<String> icons = new ArrayList<>();
        private final List<Component> lines = new ArrayList<>();
        private boolean draws = true;
        private RuntimeException iconFailure;
        private RuntimeException showFailure;
        private RuntimeException claimFailure;

        @Override
        public boolean online(UUID seller) {
            return online.contains(seller);
        }

        @Override
        public boolean wants(UUID seller) {
            if (!online(seller)) {
                throw new IllegalStateException("the choice of an offline seller is not known");
            }
            return !switchedOff.contains(seller);
        }

        @Override
        public void tell(UUID seller, Component message) {
            told.add(new Told(seller, message.getString()));
            lines.add(message);
        }

        @Override
        public boolean show(UUID seller, SaleNotice sale, String icon) {
            if (showFailure != null) {
                throw showFailure;
            }
            shown.add(sale);
            icons.add(icon);
            return draws;
        }

        @Override
        public String icon(ItemKey item) {
            if (iconFailure != null) {
                throw iconFailure;
            }
            return item.itemId();
        }

        @Override
        public CompletableFuture<MarketResult<List<SaleNotice>>> claim(UUID seller) {
            claims.add(seller);
            if (claimFailure != null) {
                return CompletableFuture.failedFuture(claimFailure);
            }
            MarketStatus problem = claimProblems.poll();
            if (problem != null) {
                return CompletableFuture.completedFuture(MarketResult.of(problem));
            }
            List<SaleNotice> rows = stored.remove(seller);
            return CompletableFuture.completedFuture(MarketResult.success(rows == null ? List.of() : List.copyOf(rows)));
        }

        @Override
        public CompletableFuture<MarketResult<Boolean>> restore(UUID seller, List<SaleNotice> notices) {
            restores.add(notices);
            MarketStatus problem = restoreProblems.poll();
            if (problem != null) {
                return CompletableFuture.completedFuture(MarketResult.of(problem));
            }
            stored.computeIfAbsent(seller, key -> new ArrayList<>()).addAll(notices);
            return CompletableFuture.completedFuture(MarketResult.success(true));
        }
    }

    private static SaleNotice notice(String buyer, String item, long sales, long items, long income) {
        return new SaleNotice(UUID.randomUUID(), item, new ItemKey("minecraft:stone", "{}", 1), UUID.randomUUID(), Optional.ofNullable(buyer), sales, items,
                income, 0);
    }

    private void sale(UUID account, SaleNotice notice) {
        host.stored.computeIfAbsent(account, key -> new ArrayList<>()).add(notice);
        notices.sold(account);
    }

    private void join(UUID account) {
        host.online.add(account);
        notices.joined(account);
    }

    private void runPosted() {
        for (Runnable task = posted.poll(); task != null; task = posted.poll()) {
            task.run();
        }
    }

    private void ticks(int count) {
        for (int i = 0; i < count; i++) {
            notices.tick();
            runPosted();
        }
    }

    private void assertTold(String... messages) {
        assertEquals(List.of(messages), host.told.stream().map(Told::message).toList());
    }

    private void assertStored(SaleNotice... rows) {
        assertEquals(List.of(rows), host.stored.getOrDefault(seller, List.of()));
    }

    @Test
    void anOnlineSellerHearsAboutTheFirstSaleInTheNextTick() {
        host.online.add(seller);
        sale(seller, OAK);
        assertTold();

        ticks(1);

        assertEquals(List.of(new Told(seller, OAK_NEWS)), host.told);
        assertStored();
        ticks(300);
        assertTold(OAK_NEWS);
        assertEquals(1, host.claims.size());
    }

    @Test
    void salesBeforeTheSameTickShareOneClaimAndOneMessage() {
        host.online.add(seller);
        sale(seller, OAK);
        sale(seller, STONE);

        ticks(1);

        assertTold(OAK_NEWS + "\n" + STONE_NEWS);
        assertEquals(1, host.claims.size());
    }

    @Test
    void aBurstAfterAMessageIsToldTogetherWhenThePauseEnds() {
        host.online.add(seller);
        sale(seller, OAK);
        ticks(1);
        sale(seller, STONE);
        ticks(50);
        sale(seller, DIRT);

        ticks(SaleNotices.PAUSE_TICKS - 51);
        assertTold(OAK_NEWS);
        assertEquals(1, host.claims.size());

        ticks(1);
        assertTold(OAK_NEWS, STONE_NEWS + "\n" + DIRT_NEWS);
        assertEquals(2, host.claims.size());
    }

    @Test
    void aSaleAfterThePauseIsToldAtOnceAgain() {
        host.online.add(seller);
        sale(seller, OAK);
        ticks(1 + SaleNotices.PAUSE_TICKS);
        sale(seller, STONE);

        ticks(1);

        assertTold(OAK_NEWS, STONE_NEWS);
    }

    @Test
    void aSaleDuringAClaimWaitsForThePauseInsteadOfClaimingTwice() {
        host.online.add(seller);
        sale(seller, OAK);
        notices.tick();
        sale(seller, STONE);
        notices.tick();
        assertEquals(1, host.claims.size());

        runPosted();
        assertTold(OAK_NEWS);
        ticks(SaleNotices.PAUSE_TICKS - 1);
        assertTold(OAK_NEWS);
        ticks(1);
        assertTold(OAK_NEWS, STONE_NEWS);
    }

    @Test
    void anEmptyClaimSaysNothingAndDoesNotDelayTheNextSale() {
        host.online.add(seller);
        notices.sold(seller);
        ticks(1);
        assertEquals(1, host.claims.size());
        assertTold();

        sale(seller, OAK);
        ticks(1);

        assertTold(OAK_NEWS);
    }

    @Test
    void offlineSalesWaitForTheJoinAndComeInOneSummary() {
        sale(seller, OAK);
        ticks(10);
        sale(seller, STONE);
        ticks(10);
        assertEquals(List.of(), host.claims);
        assertStored(OAK, STONE);

        join(seller);
        ticks(SaleNotices.JOIN_DELAY_TICKS - 1);
        assertEquals(List.of(), host.claims);

        ticks(1);
        assertTold("While you were away: 3 sales, 24 items, +29 coins");
        assertStored();
        ticks(300);
        assertEquals(1, host.told.size());
    }

    @Test
    void salesDuringTheJoinDelayAreInTheSameSummary() {
        host.stored.put(seller, new ArrayList<>(List.of(OAK)));
        join(seller);
        ticks(20);
        sale(seller, DIRT);

        ticks(SaleNotices.JOIN_DELAY_TICKS - 20);

        assertTold("While you were away: 2 sales, 20 items, +24 coins");
        assertEquals(1, host.claims.size());
    }

    @Test
    void aSaleAfterTheSummaryIsNewsAfterThePause() {
        host.stored.put(seller, new ArrayList<>(List.of(OAK)));
        join(seller);
        ticks(SaleNotices.JOIN_DELAY_TICKS);
        sale(seller, STONE);

        ticks(SaleNotices.PAUSE_TICKS - 1);
        assertEquals(1, host.told.size());
        ticks(1);

        assertTold("While you were away: 1 sale, 16 items, +19 coins", STONE_NEWS);
    }

    @Test
    void aJoinWithoutSalesSaysNothing() {
        join(seller);

        ticks(200);

        assertEquals(1, host.claims.size());
        assertTold();
    }

    @Test
    void leavingDuringThePauseKeepsTheSaleForTheNextJoin() {
        host.online.add(seller);
        sale(seller, OAK);
        ticks(1);
        sale(seller, STONE);
        host.online.remove(seller);

        ticks(200);
        assertStored(STONE);
        assertEquals(1, host.claims.size());

        join(seller);
        ticks(SaleNotices.JOIN_DELAY_TICKS);
        assertTold(OAK_NEWS, "While you were away: 2 sales, 8 items, +10 coins");
    }

    @Test
    void leavingDuringAClaimPutsTheSalesBackForTheNextJoin() {
        host.online.add(seller);
        sale(seller, OAK);
        notices.tick();
        assertStored();
        host.online.remove(seller);

        runPosted();
        assertTold();
        assertEquals(List.of(List.of(OAK)), host.restores);
        assertStored(OAK);

        join(seller);
        ticks(SaleNotices.JOIN_DELAY_TICKS);
        assertTold("While you were away: 1 sale, 16 items, +19 coins");
        assertStored();
        assertEquals(1, host.restores.size());
    }

    @Test
    void aReconnectDuringAClaimWaitsForTheRestoreAndTellsEverySaleOnce() {
        host.online.add(seller);
        sale(seller, OAK);
        notices.tick();
        host.online.remove(seller);
        join(seller);
        sale(seller, STONE);

        posted.remove().run();
        assertEquals(List.of(List.of(OAK)), host.restores);
        for (int i = 0; i < SaleNotices.JOIN_DELAY_TICKS + 10; i++) {
            notices.tick();
        }
        assertEquals(1, host.claims.size());
        assertTold();

        runPosted();
        ticks(1);
        assertEquals(2, host.claims.size());
        assertTold("While you were away: 3 sales, 24 items, +29 coins");
        assertStored();
        ticks(300);
        assertEquals(1, host.told.size());
        assertEquals(1, host.restores.size());
    }

    @Test
    void aSecondJoinStartsTheDelayAgain() {
        host.stored.put(seller, new ArrayList<>(List.of(OAK)));
        join(seller);
        ticks(30);
        join(seller);

        ticks(SaleNotices.JOIN_DELAY_TICKS - 1);
        assertTold();
        ticks(1);

        assertTold("While you were away: 1 sale, 16 items, +19 coins");
    }

    @Test
    void stoppingPutsClaimedSalesBackWithoutAMessage() {
        host.online.add(seller);
        sale(seller, OAK);
        notices.tick();

        notices.stop();
        runPosted();

        assertTold();
        assertEquals(List.of(List.of(OAK)), host.restores);
        assertStored(OAK);
    }

    @Test
    void aBusyRestoreIsTriedAgainUntilTheSalesAreStored() {
        host.restoreProblems.addAll(List.of(MarketStatus.BUSY, MarketStatus.BUSY));
        host.online.add(seller);
        sale(seller, OAK);
        notices.tick();
        host.online.remove(seller);

        runPosted();

        assertEquals(List.of(List.of(OAK), List.of(OAK), List.of(OAK)), host.restores);
        assertStored(OAK);
        assertTold();
    }

    @Test
    void aFailedRestoreIsNotRepeatedAndLaterSalesAreStillTold() {
        host.restoreProblems.add(MarketStatus.FAILED);
        host.online.add(seller);
        sale(seller, OAK);
        notices.tick();
        host.online.remove(seller);
        runPosted();
        assertEquals(1, host.restores.size());

        join(seller);
        sale(seller, STONE);
        ticks(SaleNotices.JOIN_DELAY_TICKS);

        assertTold("While you were away: 2 sales, 8 items, +10 coins");
        assertEquals(1, host.restores.size());
    }

    @Test
    void aBusyClaimIsTriedAgainAfterThePause() {
        host.claimProblems.add(MarketStatus.BUSY);
        host.online.add(seller);
        sale(seller, OAK);

        ticks(SaleNotices.PAUSE_TICKS);
        assertEquals(1, host.claims.size());
        assertTold();
        ticks(1);

        assertEquals(2, host.claims.size());
        assertTold(OAK_NEWS);
    }

    @Test
    void aBusyClaimAfterAJoinStillEndsInASummary() {
        host.claimProblems.add(MarketStatus.BUSY);
        host.stored.put(seller, new ArrayList<>(List.of(OAK)));
        join(seller);

        ticks(SaleNotices.JOIN_DELAY_TICKS + SaleNotices.PAUSE_TICKS);

        assertEquals(2, host.claims.size());
        assertTold("While you were away: 1 sale, 16 items, +19 coins");
    }

    @Test
    void aFailedClaimKeepsTheSalesUntilTheNextSale() {
        host.claimProblems.add(MarketStatus.FAILED);
        host.online.add(seller);
        sale(seller, OAK);

        ticks(300);
        assertEquals(1, host.claims.size());
        assertTold();
        assertStored(OAK);

        sale(seller, STONE);
        ticks(1);
        assertTold(OAK_NEWS + "\n" + STONE_NEWS);
    }

    @Test
    void aClaimThatThrowsKeepsTheSalesUntilTheNextJoin() {
        host.claimFailure = new IllegalStateException("closed");
        host.online.add(seller);
        sale(seller, OAK);
        ticks(300);
        assertEquals(1, host.claims.size());
        assertStored(OAK);

        host.claimFailure = null;
        join(seller);
        ticks(SaleNotices.JOIN_DELAY_TICKS);

        assertTold("While you were away: 1 sale, 16 items, +19 coins");
    }

    @Test
    void sellersDoNotWaitForEachOther() {
        UUID other = UUID.randomUUID();
        host.online.addAll(List.of(seller, other));
        sale(seller, OAK);
        ticks(1);
        sale(seller, DIRT);
        sale(other, STONE);

        ticks(1);

        assertEquals(List.of(new Told(seller, OAK_NEWS), new Told(other, STONE_NEWS)), host.told);
        assertStored(DIRT);
    }

    @Test
    void switchedOffSalesStayStoredUntilTheFirstSaleAfterSwitchingOn() {
        host.online.add(seller);
        host.switchedOff.add(seller);
        sale(seller, OAK);
        ticks(300);
        sale(seller, STONE);
        ticks(300);
        assertEquals(List.of(), host.claims);
        assertTold();
        assertStored(OAK, STONE);

        host.switchedOff.remove(seller);
        ticks(300);
        assertTold();
        sale(seller, DIRT);
        ticks(300);

        assertTold(OAK_NEWS + "\n" + STONE_NEWS + "\n" + DIRT_NEWS);
        assertStored();
        assertEquals(1, host.claims.size());
    }

    @Test
    void switchedOffSalesOfAnAbsenceComeWithTheFirstJoinAfterSwitchingOn() {
        host.switchedOff.add(seller);
        sale(seller, OAK);
        join(seller);
        ticks(300);
        assertEquals(List.of(), host.claims);
        assertStored(OAK);

        host.online.remove(seller);
        host.switchedOff.remove(seller);
        join(seller);
        ticks(300);

        assertTold("While you were away: 1 sale, 16 items, +19 coins");
        assertStored();
    }

    @Test
    void switchingOffDuringThePauseKeepsTheWaitingSale() {
        host.online.add(seller);
        sale(seller, OAK);
        ticks(1);
        sale(seller, STONE);
        host.switchedOff.add(seller);

        ticks(300);

        assertTold(OAK_NEWS);
        assertStored(STONE);
        assertEquals(1, host.claims.size());
    }

    @Test
    void switchingOffDuringAClaimPutsTheSalesBack() {
        host.online.add(seller);
        sale(seller, OAK);
        notices.tick();
        assertStored();
        host.switchedOff.add(seller);
        sale(seller, STONE);

        ticks(300);
        assertTold();
        assertEquals(List.of(List.of(OAK)), host.restores);
        assertStored(STONE, OAK);
        assertEquals(1, host.claims.size());

        host.switchedOff.remove(seller);
        sale(seller, DIRT);
        ticks(300);
        assertTold(STONE_NEWS + "\n" + OAK_NEWS + "\n" + DIRT_NEWS);
        assertStored();
        assertEquals(1, host.restores.size());
    }

    @Test
    void aBusyRestoreAfterSwitchingOffLosesNothing() {
        host.restoreProblems.addAll(List.of(MarketStatus.BUSY, MarketStatus.BUSY));
        host.online.add(seller);
        sale(seller, OAK);
        notices.tick();
        host.switchedOff.add(seller);

        ticks(300);

        assertTold();
        assertStored(OAK);
        assertEquals(3, host.restores.size());
    }

    @Test
    void switchingOffAndOnDuringAClaimStillTellsTheSaleOnce() {
        host.online.add(seller);
        sale(seller, OAK);
        notices.tick();
        host.switchedOff.add(seller);
        host.switchedOff.remove(seller);

        ticks(300);

        assertTold(OAK_NEWS);
        assertStored();
        assertEquals(List.of(), host.restores);
    }

    @Test
    void theChoiceOfOneSellerDoesNotSilenceAnother() {
        UUID other = UUID.randomUUID();
        host.online.addAll(List.of(seller, other));
        host.switchedOff.add(seller);
        sale(seller, OAK);
        sale(other, STONE);

        ticks(1);

        assertEquals(List.of(new Told(other, STONE_NEWS)), host.told);
        assertStored(OAK);
    }

    @Test
    void newsShowsThreeRowsAndAddsUpTheSalesOfTheRest() {
        SaleNotice sand = notice("Alex", "Sand", 3, 30, 4);
        SaleNotice clay = notice("Sam", "Clay", 4, 40, 3);
        String shown = OAK_NEWS + "\n" + STONE_NEWS + "\n" + DIRT_NEWS;

        assertEquals(shown, news(List.of(OAK, STONE, DIRT)));
        assertEquals(shown + "\nand 7 more sales: +7 coins",
                news(List.of(OAK, STONE, DIRT, sand, clay)));
        assertEquals(shown + "\nand 1 more sale: +2 coins",
                news(List.of(OAK, STONE, DIRT, notice("Kim", "Gravel", 1, 9, 2))));
    }

    @Test
    void aSaleLineMarksItsIconsAndKeepsTheBuyerInTheHover() {
        Component line = SaleNotices.news(List.of(notice(null, "Oak Log", 2, 16, 19)), MONEY,
                List.of(Optional.of("minecraft:stone")));

        assertEquals(List.of("betterui:icon-instead:{count:1,id:\"minecraft:emerald\"}|+ ",
                "betterui:icon:minecraft:stone|Oak Log", "betterui:icon:coin|19 coins"), insertions(line));
        assertTrue(line.getSiblings().get(0).getStyle().getHoverEvent().toString()
                .contains("Bought by someone in 2 purchases"));
    }

    @Test
    void onlyTheRowsInTheNewsAreShownAsNoticesAndASummaryShowsNone() {
        host.online.add(seller);
        for (SaleNotice row : List.of(OAK, STONE, DIRT, notice("Kim", "Gravel", 1, 9, 2))) {
            sale(seller, row);
        }
        ticks(1);
        assertEquals(List.of(OAK, STONE, DIRT), host.shown);

        host.shown.clear();
        UUID away = UUID.randomUUID();
        sale(away, OAK);
        join(away);
        ticks(SaleNotices.JOIN_DELAY_TICKS);

        assertEquals(2, host.told.size());
        assertEquals(List.of(), host.shown);
    }

    @Test
    void oneSaleCarriesItsBuyerAndRemainingStockButAGroupOfPurchasesDoesNot() {
        UUID buyer = new UUID(0, 7);
        ItemKey item = new ItemKey("minecraft:stone", "{}", 1);

        assertEquals(JsonParser.parseString("{\"text\":\"16x Stone to Kai\",\"money\":\"19 coins\",\"item\":\"icon\","
                        + "\"buyer\":\"Kai\",\"head\":\"" + buyer + "\",\"quantity\":16,\"stock\":48}"),
                SaleNotices.card(new SaleNotice(UUID.randomUUID(), "Stone", item, buyer, Optional.of("Kai"), 1, 16, 19, 0,
                        OptionalLong.of(48)), "icon", MONEY));
        assertEquals(JsonParser.parseString("{\"text\":\"16x Stone to someone\",\"money\":\"19 coins\","
                        + "\"item\":\"icon\",\"head\":\"" + buyer + "\",\"quantity\":16}"),
                SaleNotices.card(new SaleNotice(UUID.randomUUID(), "Stone", item, buyer, Optional.empty(), 1, 16, 19, 0),
                        "icon", MONEY));
        assertEquals(JsonParser.parseString("{\"text\":\"32x Stone to Kai\",\"money\":\"38 coins\",\"item\":\"icon\"}"),
                SaleNotices.card(new SaleNotice(UUID.randomUUID(), "Stone", item, buyer, Optional.of("Kai"), 2, 32, 38, 0,
                        OptionalLong.of(48)), "icon", MONEY));
    }

    private static String news(List<SaleNotice> rows) {
        return SaleNotices.news(rows, MONEY, rows.stream().map(row -> Optional.of("icon")).toList()).getString();
    }

    static List<String> insertions(Component line) {
        List<String> insertions = new ArrayList<>();
        line.visit((style, part) -> {
            if (style.getInsertion() != null) {
                insertions.add(style.getInsertion() + "|" + part);
            }
            return Optional.empty();
        }, Style.EMPTY);
        return insertions;
    }

    @Test
    void aClientThatShowsNoNoticeGetsTheSameLineWithoutMarkers() {
        host.draws = false;
        host.online.add(seller);
        sale(seller, OAK);

        ticks(1);

        assertTold(PLAIN_OAK_NEWS);
        assertEquals(List.of(), insertions(host.lines.getFirst()));
    }

    @Test
    void aBrokenIconStillTellsTheClaimedSaleWithThePlainItem() {
        host.iconFailure = new IllegalStateException("broken component");
        host.online.add(seller);
        sale(seller, OAK);

        ticks(1);

        assertTold(OAK_NEWS);
        assertEquals(List.of("{count:1,id:\"minecraft:stone\"}"), host.icons);
        assertStored();
    }

    @Test
    void aBrokenNoticeStillTellsTheClaimedSaleWithoutMarkers() {
        host.showFailure = new IllegalStateException("broken notice");
        host.online.add(seller);
        sale(seller, OAK);

        ticks(1);

        assertTold(PLAIN_OAK_NEWS);
        assertEquals(List.of(), insertions(host.lines.getFirst()));
    }

    @Test
    void summaryIsOneLineWithTheTotalsOfEveryRow() {
        assertEquals("While you were away: 1 sale, 1 item, +5 coins",
                SaleNotices.summary(List.of(notice("Alex", "Dirt", 1, 1, 5)), MONEY));
        assertEquals("While you were away: 12 sales, 340 items, +1250 coins",
                SaleNotices.summary(List.of(notice("Alex", "Oak Log", 5, 200, 1_000), notice("Sam", "Stone", 4, 100, 200),
                        notice("Kim", "Dirt", 1, 20, 50), notice(null, "Sand", 1, 10, 0),
                        notice("Alex", "Clay", 1, 10, 0)), MONEY));
    }

    @Test
    void totalsStopAtTheLargestNumber() {
        SaleNotice full = notice("Alex", "Oak Log", Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);
        long max = Long.MAX_VALUE;

        assertEquals("While you were away: " + max + " sales, " + max + " items, +" + max + " coins",
                SaleNotices.summary(List.of(OAK, full, full), MONEY));
        assertEquals(OAK_NEWS + "\n" + STONE_NEWS + "\n" + DIRT_NEWS + "\nand " + max + " more sales: +" + max + " coins",
                news(List.of(OAK, STONE, DIRT, full, full)));
    }
}

package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.simpleeconomy.inventory.InboxSource;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketEvent;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NotificationsTest {

    private static final ItemKey STONE = new ItemKey("minecraft:stone", "{}", 1);
    private static final String ICON = "{count:1,id:\"minecraft:stone\"}";
    private static final String LINE = "+ Buy order filled: 16x Stone  hover for details";
    private static final String PLAIN_LINE = "+ Buy order filled: 16x Stone  (hover for details)";

    private final List<JsonObject> cards = new ArrayList<>();
    private final List<Component> lines = new ArrayList<>();

    private void fill(boolean shown) {
        Notifications.orderFilled(new MarketEvent.BuyOrderFilled(new UUID(0, 1), new UUID(0, 2), STONE, "Stone", 16),
                ICON, card -> {
                    cards.add(card);
                    return shown;
                }, lines::add);
    }

    private static Set<InboxSource> announced(boolean ordersWanted) {
        Set<InboxSource> announced = EnumSet.noneOf(InboxSource.class);
        for (InboxSource source : InboxSource.values()) {
            if (Notifications.announced(source, ordersWanted)) {
                announced.add(source);
            }
        }
        return announced;
    }

    @Test
    void theInboxNoticeOnlyComesWhenNothingElseTellsAboutTheItems() {
        assertEquals(EnumSet.of(InboxSource.LISTING_REMOVED, InboxSource.LEGACY_IMPORT, InboxSource.ADMIN),
                announced(true));
    }

    @Test
    void aFilledOrderIsInboxNewsForAPlayerWhoSwitchedOrdersOff() {
        assertEquals(EnumSet.of(InboxSource.BUY_ORDER_FILL, InboxSource.LISTING_REMOVED, InboxSource.LEGACY_IMPORT,
                InboxSource.ADMIN), announced(false));
    }

    @Test
    void equalFillsThatShareOneNoticeEachKeepAChatLineWithTheirCount() {
        fill(true);
        fill(true);

        assertEquals(cards.get(0), cards.get(1));
        assertEquals("16x Stone", cards.get(0).get("text").getAsString());
        assertEquals(List.of(LINE, LINE), lines.stream().map(Component::getString).toList());
        assertEquals(List.of("betterui:icon-instead:{count:1,id:\"minecraft:emerald\"}|+ ", "betterui:icon:" + ICON + "|Stone"),
                SaleNoticesTest.insertions(lines.get(0)));
    }

    @Test
    void withoutANoticeTheChatLinesCarryNoMarkers() {
        fill(false);

        assertEquals(PLAIN_LINE, lines.get(0).getString());
        assertEquals(List.of(), SaleNoticesTest.insertions(lines.get(0)));
        assertEquals(List.of(), SaleNoticesTest.insertions(NoticeLines.inbox()));
    }

    @Test
    void anItemThatCannotBeReadGetsThePlainIcon() {
        // Without registries the codec fails with a RuntimeException instead of its own ItemDecodeException.
        assertEquals(ICON, NoticeLines.icon(STONE, null));
    }
}

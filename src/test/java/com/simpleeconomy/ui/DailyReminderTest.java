package com.simpleeconomy.ui;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DailyReminderTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void offersAClickableClaimWithTheStreakDay() {
        Component message = DailyReminder.message(4);

        assertEquals("✦ Your daily reward is ready! [Click to Claim]", message.getString());
        Component button = message.getSiblings().get(message.getSiblings().size() - 1);
        assertEquals("[Click to Claim]", button.getString());
        Style style = button.getStyle();
        //? if >=1.21.5 {
        /*assertEquals("/daily", ((ClickEvent.RunCommand) style.getClickEvent()).command());
        Component hover = ((HoverEvent.ShowText) style.getHoverEvent()).value();
        *///?} else {
        assertEquals(ClickEvent.Action.RUN_COMMAND, style.getClickEvent().getAction());
        assertEquals("/daily", style.getClickEvent().getValue());
        Component hover = style.getHoverEvent().getValue(HoverEvent.Action.SHOW_TEXT);
        //?}
        assertEquals("Streak day 4 is ready\nClick to open /daily", hover.getString());
    }
}

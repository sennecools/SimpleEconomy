package com.simpleeconomy.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

public final class DailyReminder {
    private DailyReminder() {
    }

    public static Component message(int streakDay) {
        return Component.empty()
                .append(Component.literal("✦ Your daily reward is ready! ").withStyle(ChatFormatting.GOLD))
                .append(Feedback.button("[Click to Claim]", "/daily",
                        "Streak day " + streakDay + " is ready\nClick to open /daily", ChatFormatting.GREEN));
    }
}

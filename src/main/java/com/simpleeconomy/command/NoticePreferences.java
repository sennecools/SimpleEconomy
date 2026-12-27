package com.simpleeconomy.command;

import com.simpleeconomy.SimpleEconomy;
import net.minecraft.server.level.ServerPlayer;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** The optional notices, which players switch off in Better-UI; without it all are on. Main thread only. */
public final class NoticePreferences {

    static final String SALES = "shop.sales";
    static final String ORDERS = "shop.orders";
    static final String INBOX = "inbox.items";
    static final String DAILY_REWARD = "daily_reward.reminder";
    static final String COINFLIP_INVITE = "coinflip.invite";

    private static final List<String> KINDS = List.of(SALES, ORDERS, INBOX, DAILY_REWARD, COINFLIP_INVITE);
    // Null when Better-UI is missing or older than its notice settings.
    private static final MethodHandle WANTS = find();
    private static boolean failureLogged;

    private NoticePreferences() {
    }

    /** Every kind that this version obeys and whether the player gets it now; Better-UI finds this by reflection. */
    public static Map<String, Boolean> notices(ServerPlayer player) {
        return KINDS.stream().collect(Collectors.toUnmodifiableMap(kind -> kind, kind -> wants(player, kind)));
    }

    static boolean wants(ServerPlayer player, String kind) {
        if (WANTS == null) {
            return true;
        }
        try {
            return (boolean) WANTS.invokeExact(player, kind, true);
        } catch (Throwable failure) {
            if (!failureLogged) {
                failureLogged = true;
                SimpleEconomy.LOGGER.warn("Better-UI could not tell which notices a player wants; all are sent", failure);
            }
            return true;
        }
    }

    private static MethodHandle find() {
        try {
            return MethodHandles.publicLookup().findStatic(Class.forName("com.senne.betterui.Notices"), "wants",
                    MethodType.methodType(boolean.class, ServerPlayer.class, String.class, boolean.class));
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | LinkageError incompatible) {
            SimpleEconomy.LOGGER.warn("Better-UI has an unsupported notice API; all notices are sent", incompatible);
            return null;
        }
    }
}

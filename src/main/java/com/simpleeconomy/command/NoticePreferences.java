package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.simpleeconomy.SimpleEconomy;
import net.minecraft.server.level.ServerPlayer;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The optional notices, which players switch off in Better-UI; without it all are on. Main thread only. */
public final class NoticePreferences {

    static final String SALES = "shop.sales";
    static final String ORDERS = "shop.orders";
    static final String INBOX = "inbox.items";
    static final String DAILY_REWARD = "daily_reward.reminder";
    static final String COINFLIP_INVITE = "coinflip.invite";
    public static final String GAMES_INVITE = "games.invite";

    private static final List<String> KINDS = List.of(SALES, ORDERS, INBOX, DAILY_REWARD, COINFLIP_INVITE);
    static final Set<String> GAME_INVITES = Set.of(COINFLIP_INVITE, GAMES_INVITE);
    // Null when Better-UI is missing or older than its notice settings.
    private static final MethodHandle WANTS =
            find("wants", boolean.class, ServerPlayer.class, String.class, boolean.class);
    private static final MethodHandle SET = find("set", void.class, ServerPlayer.class, String.class, boolean.class);
    private static final MethodHandle SHOW =
            find("show", boolean.class, ServerPlayer.class, String.class, String.class);
    private static boolean failureLogged;
    private static boolean showFailureLogged;
    private static boolean setFailureLogged;

    private NoticePreferences() {
    }

    /** Every kind that this version obeys and whether the player gets it now; Better-UI finds this by reflection. */
    public static Map<String, Boolean> notices(ServerPlayer player) {
        Map<String, Boolean> notices = new HashMap<>();
        KINDS.forEach(kind -> notices.put(kind, wants(player, kind)));
        EconomyRuntime.current().map(EconomyRuntime::requests).ifPresent(requests -> {
            notices.put(COINFLIP_INVITE, requests.mutes().wants(player.getUUID(), COINFLIP_INVITE));
            requests.noticeKinds().forEach(kind -> notices.put(kind, requests.mutes().wants(player.getUUID(), kind)));
        });
        return Map.copyOf(notices);
    }

    /** True only when the player gets both Coinflip and other game invites. */
    public static boolean wantsGameInvites(EconomyRuntime runtime, ServerPlayer player) {
        return runtime.requests().mutes().wantsAll(player.getUUID(), GAME_INVITES);
    }

    /** Switches both kinds and tells the player; read {@link #wantsGameInvites} again for what is really set. */
    public static void setGameInvites(EconomyRuntime runtime, ServerPlayer player, boolean on) {
        runtime.requests().mutes().set(player.getUUID(), GAME_INVITES, on);
    }

    static boolean wants(ServerPlayer player, String kind) {
        return wants(player, kind, true);
    }

    /** The fallback counts when Better-UI is missing or knows no choice for this kind. */
    static boolean wants(ServerPlayer player, String kind, boolean fallback) {
        if (WANTS == null) {
            return fallback;
        }
        try {
            return (boolean) WANTS.invokeExact(player, kind, fallback);
        } catch (Throwable failure) {
            if (!failureLogged) {
                failureLogged = true;
                SimpleEconomy.LOGGER.warn("Better-UI could not tell which notices a player wants; defaults are used", failure);
            }
            return fallback;
        }
    }

    /** True when the player's Better-UI draws this notice, so no other message has to carry the news. */
    static boolean show(ServerPlayer player, String kind, JsonObject card) {
        if (SHOW == null) {
            return false;
        }
        try {
            return (boolean) SHOW.invokeExact(player, kind, card.toString());
        } catch (Throwable failure) {
            if (!showFailureLogged) {
                showFailureLogged = true;
                SimpleEconomy.LOGGER.warn("Better-UI could not show a notice; chat is used", failure);
            }
            return false;
        }
    }

    /** Asks Better-UI to keep this choice; only a {@link #wants} afterwards tells whether it did. */
    static void set(ServerPlayer player, String kind, boolean on) {
        if (SET == null) {
            return;
        }
        try {
            SET.invokeExact(player, kind, on);
        } catch (Throwable failure) {
            if (!setFailureLogged) {
                setFailureLogged = true;
                SimpleEconomy.LOGGER.warn("Better-UI could not save which notices a player wants", failure);
            }
        }
    }

    private static MethodHandle find(String method, Class<?> result, Class<?>... parameters) {
        try {
            return MethodHandles.publicLookup().findStatic(Class.forName("com.senne.betterui.Notices"), method,
                    MethodType.methodType(result, parameters));
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | LinkageError incompatible) {
            SimpleEconomy.LOGGER.warn("Better-UI has an unsupported notice API: no usable {}", method, incompatible);
            return null;
        }
    }
}

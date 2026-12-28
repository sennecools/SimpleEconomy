package com.simpleeconomy.command;

import com.simpleeconomy.SimpleEconomy;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
//? if neoforge {
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;
//?}

import java.util.function.Predicate;

public final class Permissions {

    //? if <1.21.11 {
    private static final int OPERATOR_LEVEL = 2;
    //?}

    public static final Node USE = everyone("use");
    public static final Node PAY = everyone("pay");
    public static final Node BALANCE_OTHERS = everyone("balance.others");
    public static final Node SHOP = everyone("shop");
    public static final Node TRADE = everyone("trade");
    public static final Node COINFLIP = everyone("coinflip");
    public static final Node GAMES = everyone("games");
    public static final Node DAILY = everyone("daily");
    public static final Node ADMIN = operators("admin");
    public static final Node ADMIN_SHOP = operators("admin.shop");
    public static final Node RELOAD = operators("admin.reload");
    public static final Node IMPORT = operators("admin.import");

    public static final class Node {

        //? if neoforge {
        private final PermissionNode<Boolean> handle;
        //?} else {
        /*private final boolean operatorOnly;
        *///?}

        private Node(String path, boolean operatorOnly) {
            //? if neoforge {
            handle = new PermissionNode<>(SimpleEconomy.MOD_ID, path, PermissionTypes.BOOLEAN,
                    (player, id, context) -> !operatorOnly || player != null && isOperator(player));
            //?} else {
            /*this.operatorOnly = operatorOnly;
            *///?}
        }
    }

    private Permissions() {
    }

    public static boolean check(ServerPlayer player, Node node) {
        //? if neoforge {
        return PermissionAPI.getPermission(player, node.handle);
        //?} else {
        /*return !node.operatorOnly || isOperator(player);
        *///?}
    }

    /** Command requirement: players are checked against the node, other sources need operator level. */
    static Predicate<CommandSourceStack> require(Node node) {
        return source -> source.getEntity() instanceof ServerPlayer player
                ? check(player, node)
                : isOperator(source);
    }

    //? if neoforge {
    static void register(PermissionGatherEvent.Nodes event) {
        event.addNodes(USE.handle, PAY.handle, BALANCE_OTHERS.handle, SHOP.handle, TRADE.handle, COINFLIP.handle,
                GAMES.handle, DAILY.handle, ADMIN.handle, ADMIN_SHOP.handle, RELOAD.handle, IMPORT.handle);
    }
    //?}

    private static boolean isOperator(ServerPlayer player) {
        //? if >=1.21.11 {
        /*return player.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
        *///?} else {
        return player.hasPermissions(OPERATOR_LEVEL);
        //?}
    }

    private static boolean isOperator(CommandSourceStack source) {
        //? if >=1.21.11 {
        /*return source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
        *///?} else {
        return source.hasPermission(OPERATOR_LEVEL);
        //?}
    }

    private static Node everyone(String path) {
        return new Node(path, false);
    }

    private static Node operators(String path) {
        return new Node(path, true);
    }
}

package com.simpleeconomy.command;

import com.simpleeconomy.SimpleEconomy;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;

import java.util.function.Predicate;

public final class Permissions {

    private static final int OPERATOR_LEVEL = 2;

    public static final PermissionNode<Boolean> USE = everyone("use");
    public static final PermissionNode<Boolean> PAY = everyone("pay");
    public static final PermissionNode<Boolean> BALANCE_OTHERS = everyone("balance.others");
    public static final PermissionNode<Boolean> SHOP = everyone("shop");
    public static final PermissionNode<Boolean> COINFLIP = everyone("coinflip");
    public static final PermissionNode<Boolean> DAILY = everyone("daily");
    public static final PermissionNode<Boolean> ADMIN = operators("admin");
    public static final PermissionNode<Boolean> ADMIN_SHOP = operators("admin.shop");
    public static final PermissionNode<Boolean> RELOAD = operators("admin.reload");
    public static final PermissionNode<Boolean> IMPORT = operators("admin.import");

    private Permissions() {
    }

    public static boolean check(ServerPlayer player, PermissionNode<Boolean> node) {
        return PermissionAPI.getPermission(player, node);
    }

    /** Command requirement: players are checked against the node, other sources need operator level. */
    static Predicate<CommandSourceStack> require(PermissionNode<Boolean> node) {
        return source -> source.getEntity() instanceof ServerPlayer player
                ? check(player, node)
                : source.hasPermission(OPERATOR_LEVEL);
    }

    static void register(PermissionGatherEvent.Nodes event) {
        event.addNodes(USE, PAY, BALANCE_OTHERS, SHOP, COINFLIP, DAILY, ADMIN, ADMIN_SHOP, RELOAD, IMPORT);
    }

    private static PermissionNode<Boolean> everyone(String path) {
        return new PermissionNode<>(SimpleEconomy.MOD_ID, path, PermissionTypes.BOOLEAN, (player, id, context) -> true);
    }

    private static PermissionNode<Boolean> operators(String path) {
        return new PermissionNode<>(SimpleEconomy.MOD_ID, path, PermissionTypes.BOOLEAN,
                (player, id, context) -> player != null && player.hasPermissions(OPERATOR_LEVEL));
    }
}

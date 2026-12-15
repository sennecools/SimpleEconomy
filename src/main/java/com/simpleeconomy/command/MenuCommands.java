package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.simpleeconomy.ui.DailyScreen;
import com.simpleeconomy.ui.HubScreen;
import com.simpleeconomy.ui.InboxScreen;
import com.simpleeconomy.ui.MarketScreen;
import com.simpleeconomy.ui.ShopManageScreen;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;

import java.util.function.Consumer;

/** /menu, /economy, /shops, /shop, /inbox and /daily. */
final class MenuCommands {

    private MenuCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        screen(dispatcher, "menu", Permissions.USE, HubScreen::open);
        // Registered twice: Brigadier redirects cannot execute an argument-less command.
        screen(dispatcher, "economy", Permissions.USE, HubScreen::open);
        screen(dispatcher, "shops", Permissions.SHOP, MarketScreen::open);
        screen(dispatcher, "inbox", Permissions.USE, InboxScreen::open);
        screen(dispatcher, "daily", Permissions.DAILY, DailyScreen::open);

        dispatcher.register(Commands.literal("shop")
                .requires(Permissions.require(Permissions.SHOP))
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(),
                        (runtime, player) -> ShopManageScreen.open(player)))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests(CommandSupport.ONLINE_PLAYERS)
                        .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                visit(runtime, ctx.getSource(), player, StringArgumentType.getString(ctx, "player"))))));
    }

    private static void screen(CommandDispatcher<CommandSourceStack> dispatcher, String name,
            Permissions.Node permission, Consumer<ServerPlayer> open) {
        dispatcher.register(Commands.literal(name)
                .requires(Permissions.require(permission))
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) -> open.accept(player))));
    }

    private static void visit(EconomyRuntime runtime, CommandSourceStack source, ServerPlayer viewer, String name) {
        CommandSupport.resolve(runtime, source, name).ifPresent(owner -> runtime.market().view().shopOf(owner.id())
                .ifPresentOrElse(shop -> MarketScreen.openShop(viewer, shop.shopId()),
                        () -> CommandSupport.fail(source, owner.name() + " has no shop.")));
    }
}

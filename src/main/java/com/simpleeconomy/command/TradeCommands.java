package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.simpleeconomy.request.ChatRequest;
import com.simpleeconomy.ui.TradeSessions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.server.level.ServerPlayer;

import java.util.Optional;
import java.util.UUID;

/** /trade: ask a player, answer by name, cancel, and open a trade that waits. */
final class TradeCommands {

    private static final SuggestionProvider<CommandSourceStack> ASKING = (context, builder) -> {
        EconomyRuntime runtime = EconomyRuntime.current().orElse(null);
        if (runtime == null || !(context.getSource().getEntity() instanceof ServerPlayer player)) {
            return builder.buildFuture();
        }
        return SharedSuggestionProvider.suggest(runtime.requests().open(player.getUUID()).stream()
                .filter(request -> request.type().equals(TradeSessions.REQUEST_TYPE)
                        && request.target().equals(player.getUUID()))
                .map(request -> CommandSupport.nameOf(runtime, request.sender())), builder);
    };

    @FunctionalInterface
    private interface Answer {
        void give(ChatRequests requests, UUID requestId, ServerPlayer player);
    }

    private TradeCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("trade")
                .requires(Permissions.require(Permissions.TRADE))
                .then(answer("accept", ChatRequests::accept))
                .then(answer("decline", ChatRequests::decline))
                .then(Commands.literal("cancel").executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(),
                        (runtime, player) -> runtime.trades().cancel(player))))
                .then(Commands.literal("open").executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(),
                        (runtime, player) -> runtime.trades().open(player))))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests(CommandSupport.ONLINE_PLAYERS)
                        .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                online(runtime, ctx).ifPresent(target -> runtime.trades().request(player, target))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> answer(String name, Answer answer) {
        return Commands.literal(name).then(Commands.argument("player", StringArgumentType.word())
                .suggests(ASKING)
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                        online(runtime, ctx).ifPresent(sender -> {
                            Optional<ChatRequest> request = runtime.requests()
                                    .find(TradeSessions.REQUEST_TYPE, sender.getUUID(), player.getUUID());
                            if (request.isPresent()) {
                                answer.give(runtime.requests(), request.get().id(), player);
                            } else {
                                CommandSupport.fail(ctx.getSource(),
                                        sender.getScoreboardName() + " has no open trade request to you.");
                            }
                        }))));
    }

    private static Optional<ServerPlayer> online(EconomyRuntime runtime, CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "player");
        ServerPlayer player = runtime.server().getPlayerList().getPlayerByName(name);
        if (player == null) {
            CommandSupport.fail(ctx.getSource(), name + " is not online.");
        }
        return Optional.ofNullable(player);
    }
}

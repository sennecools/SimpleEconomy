package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** /requests: the buttons in request lines, and the switch per type; open to everyone. */
final class RequestCommands {

    private static final SuggestionProvider<CommandSourceStack> INCOMING = (context, builder) -> {
        EconomyRuntime runtime = EconomyRuntime.current().orElse(null);
        if (runtime == null || !(context.getSource().getEntity() instanceof ServerPlayer player)) {
            return builder.buildFuture();
        }
        return SharedSuggestionProvider.suggest(runtime.requests().open(player.getUUID()).stream()
                .filter(request -> request.target().equals(player.getUUID()))
                .map(request -> request.id().toString()), builder);
    };

    private static final SuggestionProvider<CommandSourceStack> TYPES = (context, builder) -> {
        EconomyRuntime runtime = EconomyRuntime.current().orElse(null);
        return runtime == null ? builder.buildFuture()
                : SharedSuggestionProvider.suggest(runtime.requests().typeIds(), builder);
    };

    @FunctionalInterface
    private interface Answer {
        void give(ChatRequests requests, UUID requestId, ServerPlayer player);
    }

    private RequestCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("requests")
                .then(answer("accept", ChatRequests::accept))
                .then(answer("review", ChatRequests::review))
                .then(answer("decline", ChatRequests::decline))
                .then(take("mute", false))
                .then(take("unmute", true)));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> answer(String name, Answer answer) {
        return Commands.literal(name).then(Commands.argument("id", StringArgumentType.word())
                .suggests(INCOMING)
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) -> {
                    String text = StringArgumentType.getString(ctx, "id");
                    UUID id;
                    try {
                        id = UUID.fromString(text);
                    } catch (IllegalArgumentException e) {
                        CommandSupport.fail(ctx.getSource(), "Unknown request: " + text);
                        return;
                    }
                    answer.give(runtime.requests(), id, player);
                })));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> take(String name, boolean on) {
        return Commands.literal(name).then(Commands.argument("type", StringArgumentType.word())
                .suggests(TYPES)
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) -> {
                    String type = StringArgumentType.getString(ctx, "type");
                    if (!runtime.requests().take(player, type, on)) {
                        CommandSupport.fail(ctx.getSource(), "Unknown request type: " + type);
                    }
                })));
    }
}

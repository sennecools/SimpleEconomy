package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.simpleeconomy.request.ChatRequest;
import com.simpleeconomy.ui.FourInviteScreen;
import com.simpleeconomy.ui.GamesLobbyScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;

/** /games, /race and /connect4. */
final class GameCommands {

    static final List<String> PIGS = List.of("truffle", "biscuit", "hamlet", "turbo");

    private static final SuggestionProvider<CommandSourceStack> PIG_NAMES =
            (context, builder) -> SharedSuggestionProvider.suggest(PIGS, builder);

    private static final SuggestionProvider<CommandSourceStack> ASKING = (context, builder) -> {
        EconomyRuntime runtime = EconomyRuntime.current().orElse(null);
        if (runtime == null || !(context.getSource().getEntity() instanceof ServerPlayer player)) {
            return builder.buildFuture();
        }
        return SharedSuggestionProvider.suggest(runtime.requests().open(player.getUUID()).stream()
                .filter(request -> request.type().equals(GameInvites.TYPE) && request.target().equals(player.getUUID()))
                .map(request -> CommandSupport.nameOf(runtime, request.sender())), builder);
    };

    @FunctionalInterface
    private interface Answer {
        void give(ChatRequests requests, UUID requestId, ServerPlayer player);
    }

    private GameCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("games")
                .requires(Permissions.require(Permissions.GAMES))
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(),
                        (runtime, player) -> GamesLobbyScreen.open(player))));

        dispatcher.register(Commands.literal("race")
                .requires(Permissions.require(Permissions.GAMES))
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(),
                        (runtime, player) -> runtime.games().openRace(player)))
                .then(Commands.literal("leave").executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(),
                        (runtime, player) -> runtime.games().leaveRace(player))))
                .then(Commands.argument("pig", StringArgumentType.word())
                        .suggests(PIG_NAMES)
                        .then(Commands.argument("amount", StringArgumentType.word())
                                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(),
                                        (runtime, player) -> back(runtime, ctx, player))))));

        dispatcher.register(Commands.literal("connect4")
                .requires(Permissions.require(Permissions.GAMES))
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) -> {
                    if (!runtime.games().openFour(player)) {
                        FourInviteScreen.open(player);
                    }
                }))
                .then(answer("accept", ChatRequests::accept))
                .then(answer("decline", ChatRequests::decline))
                .then(Commands.literal("cancel").executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(),
                        (runtime, player) -> cancel(runtime, ctx.getSource(), player))))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests(CommandSupport.ONLINE_PLAYERS)
                        .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                online(runtime, ctx).ifPresent(target ->
                                        runtime.gameInvites().ask(player, target.getUUID(), 0))))
                        .then(Commands.argument("stake", StringArgumentType.word())
                                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                        online(runtime, ctx).ifPresent(target -> ask(runtime, ctx, player, target)))))));
    }

    /** 1..4 as in the race itself; empty for an unknown name. */
    static OptionalInt pig(String name) {
        int index = PIGS.indexOf(name.toLowerCase(Locale.ROOT));
        return index < 0 ? OptionalInt.empty() : OptionalInt.of(index + 1);
    }

    private static void back(EconomyRuntime runtime, CommandContext<CommandSourceStack> ctx, ServerPlayer player) {
        String name = StringArgumentType.getString(ctx, "pig");
        OptionalInt pig = pig(name);
        if (pig.isEmpty()) {
            CommandSupport.fail(ctx.getSource(), "Unknown pig: " + name + ". Pick Truffle, Biscuit, Hamlet or Turbo.");
            return;
        }
        CommandSupport.amount(runtime, ctx.getSource(), StringArgumentType.getString(ctx, "amount"))
                .ifPresent(amount -> runtime.games().enterRace(player, pig.getAsInt(), amount));
    }

    private static void ask(EconomyRuntime runtime, CommandContext<CommandSourceStack> ctx, ServerPlayer player,
            ServerPlayer target) {
        OptionalLong stake = CommandSupport.amount(runtime, ctx.getSource(), StringArgumentType.getString(ctx, "stake"));
        stake.ifPresent(amount -> runtime.gameInvites().ask(player, target.getUUID(), amount));
    }

    private static void cancel(EconomyRuntime runtime, CommandSourceStack source, ServerPlayer player) {
        boolean asked = runtime.requests().open(player.getUUID()).stream().anyMatch(request ->
                request.type().equals(GameInvites.TYPE) && request.sender().equals(player.getUUID()));
        if (!asked) {
            CommandSupport.fail(source, "You have no open Connect four request.");
            return;
        }
        runtime.requests().withdraw(GameInvites.TYPE, player.getUUID());
        CommandSupport.reply(source, "Your Connect four request is withdrawn.", ChatFormatting.YELLOW);
    }

    private static LiteralArgumentBuilder<CommandSourceStack> answer(String name, Answer answer) {
        return Commands.literal(name).then(Commands.argument("player", StringArgumentType.word())
                .suggests(ASKING)
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                        online(runtime, ctx).ifPresent(sender -> {
                            Optional<ChatRequest> request = runtime.requests()
                                    .find(GameInvites.TYPE, sender.getUUID(), player.getUUID());
                            if (request.isPresent()) {
                                answer.give(runtime.requests(), request.get().id(), player);
                            } else {
                                CommandSupport.fail(ctx.getSource(),
                                        sender.getScoreboardName() + " has no open Connect four request to you.");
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

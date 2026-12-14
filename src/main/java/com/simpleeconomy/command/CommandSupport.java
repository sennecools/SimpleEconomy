package com.simpleeconomy.command;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.storage.StorageRejectedException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

final class CommandSupport {

    static final SuggestionProvider<CommandSourceStack> ONLINE_PLAYERS = (context, builder) ->
            SharedSuggestionProvider.suggest(context.getSource().getOnlinePlayerNames(), builder);

    record PlayerRef(UUID id, String name) {
    }

    @FunctionalInterface
    interface RuntimeAction {
        void run(EconomyRuntime runtime) throws CommandSyntaxException;
    }

    @FunctionalInterface
    interface PlayerAction {
        void run(EconomyRuntime runtime, ServerPlayer player) throws CommandSyntaxException;
    }

    private CommandSupport() {
    }

    static int run(CommandSourceStack source, RuntimeAction action) throws CommandSyntaxException {
        EconomyRuntime runtime = EconomyRuntime.current().orElse(null);
        if (runtime == null) {
            fail(source, "Economy unavailable");
            return 0;
        }
        action.run(runtime);
        return 1;
    }

    static int runAsPlayer(CommandSourceStack source, PlayerAction action) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        return run(source, runtime -> action.run(runtime, player));
    }

    /** Delivers a service result on the server thread; silent once the server is shutting down. */
    static <T> void then(EconomyRuntime runtime, CommandSourceStack source, CompletableFuture<T> future,
            Consumer<T> onResult) {
        future.whenCompleteAsync((result, failure) -> {
            if (failure != null) {
                Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
                if (!(cause instanceof StorageRejectedException)) {
                    SimpleEconomy.LOGGER.error("Economy command failed", cause);
                }
            }
            if (!runtime.server().isSameThread()) {
                return;
            }
            if (failure != null) {
                fail(source, "The economy could not complete that right now.");
            } else {
                onResult.accept(result);
            }
        }, runtime.mainThread());
    }

    static void reply(CommandSourceStack source, Component message) {
        source.sendSuccess(() -> message, false);
    }

    static void reply(CommandSourceStack source, String message, ChatFormatting color) {
        reply(source, Component.literal(message).withStyle(color));
    }

    static void fail(CommandSourceStack source, String message) {
        source.sendFailure(Component.literal(message));
    }

    static MutableComponent runLink(String text, String command) {
        return Component.literal(text).withStyle(style -> style.withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command)));
    }

    /** Online players first, then last known names of existing accounts; reports unknown names. */
    static Optional<PlayerRef> resolve(EconomyRuntime runtime, CommandSourceStack source, String name) {
        ServerPlayer online = runtime.server().getPlayerList().getPlayerByName(name);
        Optional<PlayerRef> player = online != null
                ? Optional.of(new PlayerRef(online.getUUID(), online.getGameProfile().getName()))
                : runtime.economy().cache().byName(name)
                        .map(account -> new PlayerRef(account.accountId(), account.lastKnownName().orElse(name)));
        if (player.isEmpty()) {
            fail(source, "Unknown player: " + name);
        }
        return player;
    }

    static String nameOf(EconomyRuntime runtime, UUID id) {
        ServerPlayer online = runtime.server().getPlayerList().getPlayer(id);
        if (online != null) {
            return online.getGameProfile().getName();
        }
        return runtime.economy().cache().get(id).flatMap(AccountSnapshot::lastKnownName)
                .or(() -> Optional.ofNullable(runtime.server().getProfileCache())
                        .flatMap(cache -> cache.get(id))
                        .map(GameProfile::getName))
                .orElseGet(() -> id.toString().substring(0, 8));
    }

    static OptionalLong amount(EconomyRuntime runtime, CommandSourceStack source, String text) {
        OptionalLong amount = new Money(runtime.config().current().currency()).parse(text);
        if (amount.isEmpty()) {
            fail(source, "Invalid amount: " + text);
        }
        return amount;
    }

    static String describe(TransactionResult.Status status) {
        return switch (status) {
            case SUCCESS -> "Done.";
            case INVALID_AMOUNT -> "That amount is not allowed.";
            case INVALID_REQUEST -> "That request is not allowed.";
            case ACCOUNT_NOT_FOUND -> "That account does not exist.";
            case INSUFFICIENT_FUNDS -> "Insufficient funds.";
            case LIMIT_EXCEEDED -> "That would exceed the maximum balance.";
            case IDEMPOTENCY_CONFLICT, FAILED -> "The transaction failed.";
            case BUSY -> "The economy is busy, try again.";
            case UNAVAILABLE -> "Economy unavailable";
        };
    }
}

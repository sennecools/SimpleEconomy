package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.google.gson.JsonObject;
import com.simpleeconomy.rewards.CoinSide;
import com.simpleeconomy.rewards.CoinflipChallenge;
import com.simpleeconomy.rewards.CoinflipResult;
import com.simpleeconomy.ui.CoinflipConfirmScreen;
import com.simpleeconomy.ui.CoinflipLobbyScreen;
import com.simpleeconomy.ui.Feedback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.LongFunction;

/** /coinflip: lobby, create, accept, review, decline and cancel. */
final class CoinflipCommands {

    private static final CoinSide DEFAULT_SIDE = CoinSide.HEADS;

    private CoinflipCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("coinflip")
                .requires(Permissions.require(Permissions.COINFLIP))
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(),
                        (runtime, player) -> CoinflipLobbyScreen.open(player)))
                .then(Commands.literal("accept")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .suggests(challenges((challenge, viewer) -> !challenge.creator().equals(viewer)
                                        && challenge.target().map(viewer::equals).orElse(true)))
                                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                        accept(runtime, ctx.getSource(), player, StringArgumentType.getString(ctx, "id"))))))
                .then(Commands.literal("review")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .suggests(challenges(CoinflipCommands::invited))
                                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                        review(runtime, ctx.getSource(), player, StringArgumentType.getString(ctx, "id"))))))
                .then(Commands.literal("decline")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .suggests(challenges(CoinflipCommands::invited))
                                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                        decline(runtime, ctx.getSource(), player, StringArgumentType.getString(ctx, "id"))))))
                .then(Commands.literal("cancel")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .suggests(challenges((challenge, viewer) -> challenge.creator().equals(viewer)))
                                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                        cancel(runtime, ctx.getSource(), player, StringArgumentType.getString(ctx, "id"))))))
                .then(Commands.argument("amount", StringArgumentType.word())
                        .executes(ctx -> create(ctx, DEFAULT_SIDE, false))
                        .then(side("heads", CoinSide.HEADS))
                        .then(side("tails", CoinSide.TAILS))
                        .then(target(DEFAULT_SIDE))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> side(String name, CoinSide side) {
        return Commands.literal(name)
                .executes(ctx -> create(ctx, side, false))
                .then(target(side));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> target(CoinSide side) {
        return Commands.argument("player", StringArgumentType.word())
                .suggests(CommandSupport.ONLINE_PLAYERS)
                .executes(ctx -> create(ctx, side, true));
    }

    private static SuggestionProvider<CommandSourceStack> challenges(BiPredicate<CoinflipChallenge, UUID> visible) {
        return (context, builder) -> {
            EconomyRuntime runtime = EconomyRuntime.current().orElse(null);
            if (runtime == null || !(context.getSource().getEntity() instanceof ServerPlayer player)) {
                return builder.buildFuture();
            }
            return SharedSuggestionProvider.suggest(runtime.coinflip().openChallenges().stream()
                    .filter(challenge -> visible.test(challenge, player.getUUID()))
                    .map(challenge -> challenge.challengeId().toString()), builder);
        };
    }

    private static boolean invited(CoinflipChallenge challenge, UUID viewer) {
        return challenge.target().filter(viewer::equals).isPresent();
    }

    private static int create(CommandContext<CommandSourceStack> ctx, CoinSide side, boolean targeted)
            throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        return CommandSupport.runAsPlayer(source, (runtime, player) -> {
            Optional<UUID> target = Optional.empty();
            if (targeted) {
                String name = StringArgumentType.getString(ctx, "player");
                target = CommandSupport.resolve(runtime, source, name).map(CommandSupport.PlayerRef::id);
                if (target.isEmpty()) {
                    return;
                }
                if (target.get().equals(player.getUUID())) {
                    CommandSupport.fail(source, "You cannot challenge yourself.");
                    return;
                }
            }
            OptionalLong stake = CommandSupport.amount(runtime, source, StringArgumentType.getString(ctx, "amount"));
            if (stake.isEmpty()) {
                return;
            }
            CommandSupport.then(runtime, source,
                    runtime.coinflip().create(player.getUUID(), target, stake.getAsLong(), side), result -> {
                        if (result.status() == CoinflipResult.Status.SUCCESS) {
                            announce(runtime, source, player, result.challenge().orElseThrow());
                        } else {
                            CommandSupport.fail(source, describe(runtime, result.status()));
                        }
                    });
        });
    }

    private static void announce(EconomyRuntime runtime, CommandSourceStack source, ServerPlayer creator,
            CoinflipChallenge challenge) {
        String stake = runtime.economy().format(challenge.stake());
        String side = challenge.creatorSide().name().toLowerCase(Locale.ROOT);
        CommandSupport.reply(source, Component.literal("Coinflip created: " + stake + " on " + side + ". ")
                .withStyle(ChatFormatting.GREEN)
                .append(CommandSupport.runLink("[Cancel]", "/coinflip cancel " + challenge.challengeId())
                        .withStyle(ChatFormatting.RED)));
        challenge.target()
                .map(id -> runtime.server().getPlayerList().getPlayer(id))
                .filter(target -> runtime.requests().mutes().wants(target.getUUID(), NoticePreferences.COINFLIP_INVITE))
                .ifPresent(target -> {
                    Feedback.info(target, Component.literal(creator.getScoreboardName()
                                        + " challenged you to a coinflip for " + stake + ". ")
                                .append(CommandSupport.runLink("[Accept]", "/coinflip accept " + challenge.challengeId())
                                        .withStyle(ChatFormatting.GREEN)));
                    JsonObject card = ChatRequests.invitation(creator, creator.getScoreboardName() + " wants a coinflip");
                    NoticePreferences.show(target, NoticePreferences.COINFLIP_INVITE,
                            details(card, challenge, runtime.clock().millis(), runtime.economy()::format));
                });
    }

    static JsonObject details(JsonObject card, CoinflipChallenge challenge, long sentAt, LongFunction<String> money) {
        card.addProperty("money", money.apply(challenge.stake()));
        card.addProperty("requestId", challenge.challengeId().toString());
        ChatRequests.game(card, "Coinflip", challenge.stake(), money);
        return ChatRequests.timed(card, challenge.createdAt(), sentAt, challenge.expiresAt());
    }

    private static void accept(EconomyRuntime runtime, CommandSourceStack source, ServerPlayer player, String text) {
        parseId(source, text).ifPresent(id -> CommandSupport.then(runtime, source,
                runtime.coinflip().accept(player.getUUID(), id), result -> {
                    // A successful flip is shown by the animator once the Settled event arrives.
                    if (result.status() != CoinflipResult.Status.SUCCESS) {
                        CommandSupport.fail(source, describe(runtime, result.status()));
                    }
                }));
    }

    /** Only opens the confirm screen; the stake is taken by its Accept button. */
    private static void review(EconomyRuntime runtime, CommandSourceStack source, ServerPlayer player, String text) {
        parseId(source, text).ifPresent(id -> runtime.coinflip().openInvitation(player.getUUID(), id).ifPresentOrElse(
                challenge -> CoinflipConfirmScreen.open(player, challenge.challengeId()),
                () -> CommandSupport.fail(source, "You have no open coinflip invitation like that.")));
    }

    private static void decline(EconomyRuntime runtime, CommandSourceStack source, ServerPlayer player, String text) {
        parseId(source, text).ifPresent(id -> CommandSupport.then(runtime, source,
                runtime.coinflip().decline(player.getUUID(), id), result -> {
                    if (result.status() != CoinflipResult.Status.SUCCESS) {
                        CommandSupport.fail(source, describe(runtime, result.status()));
                        return;
                    }
                    CommandSupport.reply(source, "Coinflip declined.", ChatFormatting.YELLOW);
                    CoinflipChallenge declined = result.challenge().orElseThrow();
                    ServerPlayer creator = runtime.server().getPlayerList().getPlayer(declined.creator());
                    if (creator != null) {
                        Feedback.info(creator, Component.literal(player.getScoreboardName() + " declined your coinflip; "
                                + runtime.economy().format(declined.stake()) + " refunded."));
                    }
                }));
    }

    private static void cancel(EconomyRuntime runtime, CommandSourceStack source, ServerPlayer player, String text) {
        parseId(source, text).ifPresent(id -> CommandSupport.then(runtime, source,
                runtime.coinflip().cancel(player.getUUID(), id), result -> {
                    if (result.status() == CoinflipResult.Status.SUCCESS) {
                        CommandSupport.reply(source, "Coinflip cancelled and stake refunded.", ChatFormatting.YELLOW);
                    } else {
                        CommandSupport.fail(source, describe(runtime, result.status()));
                    }
                }));
    }

    private static Optional<UUID> parseId(CommandSourceStack source, String text) {
        try {
            return Optional.of(UUID.fromString(text));
        } catch (IllegalArgumentException e) {
            CommandSupport.fail(source, "Unknown coinflip: " + text);
            return Optional.empty();
        }
    }

    private static String describe(EconomyRuntime runtime, CoinflipResult.Status status) {
        return switch (status) {
            case SUCCESS -> "Done.";
            case DISABLED -> "Coinflips are disabled.";
            case INVALID_STAKE -> "The stake must be between "
                    + runtime.economy().format(runtime.config().current().coinflip().minStake()) + " and "
                    + runtime.economy().format(runtime.config().current().coinflip().maxStake()) + ".";
            case INSUFFICIENT_FUNDS -> "Insufficient funds.";
            case TOO_MANY_OPEN -> "You have too many open coinflips.";
            case NOT_FOUND -> "That coinflip does not exist.";
            case NOT_OPEN -> "That coinflip is no longer open.";
            case NOT_ALLOWED -> "You cannot do that with this coinflip.";
            case BUSY -> "The economy is busy, try again.";
            case UNAVAILABLE -> "Economy unavailable";
            case FAILED -> "The coinflip failed.";
        };
    }
}

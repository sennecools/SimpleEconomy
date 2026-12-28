package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.config.ReloadResult;
import com.simpleeconomy.migration.ComponentReport;
import com.simpleeconomy.migration.ImportReport;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.ui.Feedback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** /eco and /simpleeconomy. */
final class AdminCommands {

    private static final int SHOWN_DISCREPANCIES = 20;

    private enum Change { ADD, REMOVE, SET }

    private AdminCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("eco")
                .requires(Permissions.require(Permissions.ADMIN).or(Permissions.require(Permissions.IMPORT)))
                .then(change("add", Change.ADD))
                .then(change("remove", Change.REMOVE))
                .then(change("set", Change.SET))
                .then(Commands.literal("import-legacy")
                        .requires(Permissions.require(Permissions.IMPORT))
                        .executes(ctx -> CommandSupport.run(ctx.getSource(),
                                runtime -> importLegacy(runtime, ctx.getSource(), false)))
                        .then(Commands.literal("--dry-run")
                                .executes(ctx -> CommandSupport.run(ctx.getSource(),
                                        runtime -> importLegacy(runtime, ctx.getSource(), true))))));

        dispatcher.register(Commands.literal("simpleeconomy")
                .requires(Permissions.require(Permissions.RELOAD))
                .then(Commands.literal("reload")
                        .executes(ctx -> CommandSupport.run(ctx.getSource(),
                                runtime -> reload(runtime, ctx.getSource())))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> change(String name, Change change) {
        return Commands.literal(name)
                .requires(Permissions.require(Permissions.ADMIN))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests(CommandSupport.ONLINE_PLAYERS)
                        .then(Commands.argument("amount", StringArgumentType.greedyString())
                                .executes(ctx -> CommandSupport.run(ctx.getSource(), runtime ->
                                        apply(runtime, ctx.getSource(), change,
                                                StringArgumentType.getString(ctx, "player"),
                                                StringArgumentType.getString(ctx, "amount"))))));
    }

    private static void apply(EconomyRuntime runtime, CommandSourceStack source, Change change, String name,
            String text) {
        CommandSupport.PlayerRef target = CommandSupport.resolve(runtime, source, name).orElse(null);
        if (target == null) {
            return;
        }
        OptionalLong parsed = CommandSupport.amount(runtime, source, text);
        if (parsed.isEmpty()) {
            return;
        }
        long amount = parsed.getAsLong();
        Optional<UUID> actor = Optional.ofNullable(source.getPlayer()).map(ServerPlayer::getUUID);
        UUID requestId = UUID.randomUUID();
        CompletableFuture<TransactionResult> future = switch (change) {
            case ADD -> runtime.economy().adminAdd(actor, target.id(), amount, requestId);
            case REMOVE -> runtime.economy().adminRemove(actor, target.id(), amount, requestId);
            case SET -> runtime.economy().adminSet(actor, target.id(), amount, requestId);
        };
        CommandSupport.then(runtime, source, future, result -> {
            if (result.status() != TransactionResult.Status.SUCCESS) {
                CommandSupport.fail(source, CommandSupport.describe(result.status()));
                return;
            }
            String formatted = runtime.economy().format(amount);
            String balance = runtime.economy().format(runtime.economy().getBalance(target.id()));
            String summary = switch (change) {
                case ADD -> "Added " + formatted + " to " + target.name() + ". New balance: " + balance;
                case REMOVE -> "Removed " + formatted + " from " + target.name() + ". New balance: " + balance;
                case SET -> "Set " + target.name() + "'s balance to " + balance;
            };
            source.sendSuccess(() -> Component.literal(summary).withStyle(ChatFormatting.GREEN), true);
            ServerPlayer player = runtime.server().getPlayerList().getPlayer(target.id());
            if (player != null) {
                Feedback.info(player, Component.literal(switch (change) {
                    case ADD -> "You received " + formatted + ".";
                    case REMOVE -> formatted + " was removed from your balance.";
                    case SET -> "Your balance was set to " + balance + ".";
                }));
            }
        });
    }

    private static void importLegacy(EconomyRuntime runtime, CommandSourceStack source, boolean dryRun) {
        CommandSupport.reply(source, dryRun ? "Checking legacy data..." : "Importing legacy data...", ChatFormatting.GRAY);
        CompletableFuture<ImportReport> future = runtime.legacyImporter().run(dryRun);
        if (!dryRun) {
            future = thenReload(runtime, source, future);
        }
        CommandSupport.then(runtime, source, future, report -> show(runtime, source, report));
    }

    private static CompletableFuture<ImportReport> thenReload(EconomyRuntime runtime, CommandSourceStack source,
            CompletableFuture<ImportReport> run) {
        // Components commit one by one, so reload even when a later component failed.
        return run.handle((report, failure) -> runtime.economy().refreshCache())
                .thenCompose(Function.identity())
                .whenCompleteAsync((ignored, failure) -> {
                    runtime.daily().forgetAll();
                    reloadMarket(runtime, source);
                }, runtime.mainThread())
                .thenCompose(ignored -> run);
    }

    private static void reloadMarket(EconomyRuntime runtime, CommandSourceStack source) {
        if (!runtime.server().isSameThread()) {
            return;
        }
        try {
            runtime.market().start();
        } catch (StorageException e) {
            SimpleEconomy.LOGGER.error("Could not reload after the legacy import", e);
            CommandSupport.fail(source, "Imported data could not be loaded; restart the server.");
        }
    }

    private static void show(EconomyRuntime runtime, CommandSourceStack source, ImportReport report) {
        CommandSupport.reply(source, report.dryRun() ? "Dry run, nothing was written:" : "Legacy import finished:",
                ChatFormatting.GOLD);
        for (ComponentReport component : report.components()) {
            String detail = component.alreadyImported()
                    ? "already imported"
                    : component.records() + " records, " + component.imported() + " imported, "
                            + component.skipped() + " skipped, total " + runtime.economy().format(component.totalMinor());
            CommandSupport.reply(source, component.component() + ": " + detail, ChatFormatting.WHITE);
        }
        report.discrepancies().forEach(line -> SimpleEconomy.LOGGER.warn("Legacy import: {}", line));
        report.discrepancies().stream().limit(SHOWN_DISCREPANCIES)
                .forEach(line -> CommandSupport.reply(source, line, ChatFormatting.YELLOW));
        int hidden = report.discrepancies().size() - SHOWN_DISCREPANCIES;
        if (hidden > 0) {
            CommandSupport.reply(source, hidden + " more discrepancies are in the server log.", ChatFormatting.YELLOW);
        }
    }

    private static void reload(EconomyRuntime runtime, CommandSourceStack source) {
        ReloadResult result = runtime.config().reload();
        if (!result.applied()) {
            CommandSupport.fail(source, "Config not reloaded:");
            result.errors().forEach(error -> CommandSupport.fail(source, error));
            return;
        }
        source.sendSuccess(() -> Component.literal("Config reloaded.").withStyle(ChatFormatting.GREEN), true);
        if (!result.restartRequired().isEmpty()) {
            CommandSupport.reply(source, "Restart required for: " + String.join(", ", result.restartRequired()),
                    ChatFormatting.YELLOW);
        }
    }
}

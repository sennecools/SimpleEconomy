package com.simpleeconomy.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.economy.HistoryEntry;
import com.simpleeconomy.economy.SystemAccounts;
import com.simpleeconomy.ui.Feedback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.UUID;

/** /bal, /pay, /baltop and /transactions. */
final class AccountCommands {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    private AccountCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("bal")
                .requires(Permissions.require(Permissions.USE))
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                        CommandSupport.reply(ctx.getSource(), "Your balance: "
                                + runtime.economy().format(runtime.economy().getBalance(player.getUUID())),
                                ChatFormatting.GOLD)))
                .then(Commands.argument("player", StringArgumentType.word())
                        .requires(Permissions.require(Permissions.BALANCE_OTHERS))
                        .suggests(CommandSupport.ONLINE_PLAYERS)
                        .executes(ctx -> CommandSupport.run(ctx.getSource(), runtime ->
                                showBalance(runtime, ctx.getSource(), StringArgumentType.getString(ctx, "player"))))));

        dispatcher.register(Commands.literal("pay")
                .requires(Permissions.require(Permissions.PAY))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests(CommandSupport.ONLINE_PLAYERS)
                        .then(Commands.argument("amount", StringArgumentType.greedyString())
                                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                        pay(runtime, ctx.getSource(), player,
                                                StringArgumentType.getString(ctx, "player"),
                                                StringArgumentType.getString(ctx, "amount")))))));

        dispatcher.register(Commands.literal("baltop")
                .requires(Permissions.require(Permissions.USE))
                .executes(ctx -> CommandSupport.run(ctx.getSource(), runtime -> top(runtime, ctx.getSource()))));

        dispatcher.register(Commands.literal("transactions")
                .requires(Permissions.require(Permissions.USE))
                .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                        history(runtime, ctx.getSource(), player.getUUID(), 1)))
                .then(Commands.argument("page", IntegerArgumentType.integer(1))
                        .executes(ctx -> CommandSupport.runAsPlayer(ctx.getSource(), (runtime, player) ->
                                history(runtime, ctx.getSource(), player.getUUID(),
                                        IntegerArgumentType.getInteger(ctx, "page"))))));
    }

    private static void showBalance(EconomyRuntime runtime, CommandSourceStack source, String name) {
        CommandSupport.resolve(runtime, source, name).ifPresent(target -> CommandSupport.reply(source,
                target.name() + "'s balance: " + runtime.economy().format(runtime.economy().getBalance(target.id())),
                ChatFormatting.GOLD));
    }

    private static void pay(EconomyRuntime runtime, CommandSourceStack source, ServerPlayer sender, String name,
            String text) {
        CommandSupport.PlayerRef target = CommandSupport.resolve(runtime, source, name).orElse(null);
        if (target == null) {
            return;
        }
        if (target.id().equals(sender.getUUID())) {
            CommandSupport.fail(source, "You cannot pay yourself.");
            return;
        }
        OptionalLong parsed = CommandSupport.amount(runtime, source, text);
        if (parsed.isEmpty()) {
            return;
        }
        long amount = parsed.getAsLong();
        CommandSupport.then(runtime, source,
                runtime.economy().pay(sender.getUUID(), target.id(), amount, UUID.randomUUID()), result -> {
                    if (result.status() == TransactionResult.Status.INVALID_AMOUNT) {
                        CommandSupport.fail(source, "The minimum payment is "
                                + runtime.economy().format(runtime.config().current().accounts().minPayAmount()) + ".");
                        return;
                    }
                    if (result.status() != TransactionResult.Status.SUCCESS) {
                        CommandSupport.fail(source, CommandSupport.describe(result.status()));
                        return;
                    }
                    CommandSupport.reply(source, "Sent " + runtime.economy().format(amount) + " to " + target.name(),
                            ChatFormatting.GREEN);
                    ServerPlayer receiver = runtime.server().getPlayerList().getPlayer(target.id());
                    if (receiver != null) {
                        Feedback.success(receiver, Component.literal("Received " + runtime.economy().format(amount)
                                + " from " + sender.getScoreboardName()));
                    }
                });
    }

    private static void top(EconomyRuntime runtime, CommandSourceStack source) {
        List<AccountSnapshot> top = runtime.economy().cache().top(runtime.config().current().accounts().baltopSize());
        if (top.isEmpty()) {
            CommandSupport.reply(source, "No balances yet.", ChatFormatting.GRAY);
            return;
        }
        CommandSupport.reply(source, "Richest players", ChatFormatting.GOLD);
        for (int i = 0; i < top.size(); i++) {
            AccountSnapshot account = top.get(i);
            CommandSupport.reply(source, Component.literal((i + 1) + ". ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(CommandSupport.nameOf(runtime, account.accountId()))
                            .withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(" - " + runtime.economy().format(account.balance()))
                            .withStyle(ChatFormatting.GREEN)));
        }
        if (source.getEntity() instanceof ServerPlayer player
                && top.stream().noneMatch(account -> account.accountId().equals(player.getUUID()))) {
            CommandSupport.reply(source, "Your balance: "
                    + runtime.economy().format(runtime.economy().getBalance(player.getUUID())), ChatFormatting.AQUA);
        }
    }

    private static void history(EconomyRuntime runtime, CommandSourceStack source, UUID account, int page) {
        CommandSupport.then(runtime, source, runtime.economy().history(account, page - 1), entries -> {
            if (entries.isEmpty()) {
                CommandSupport.reply(source, page == 1 ? "No transactions yet." : "No transactions on page " + page + ".",
                        ChatFormatting.GRAY);
                return;
            }
            CommandSupport.reply(source, "Transactions, page " + page, ChatFormatting.GOLD);
            entries.forEach(entry -> CommandSupport.reply(source, line(runtime, entry)));
            if (entries.size() >= runtime.config().current().accounts().historyPageSize()) {
                CommandSupport.reply(source, CommandSupport.runLink("Next page", "/transactions " + (page + 1))
                        .withStyle(ChatFormatting.GRAY));
            }
        });
    }

    private static Component line(EconomyRuntime runtime, HistoryEntry entry) {
        String when = TIMESTAMP.format(Instant.ofEpochMilli(entry.occurredAt())
                .atZone(runtime.config().current().daily().zone()));
        String delta = (entry.delta() > 0 ? "+" : "") + runtime.economy().format(entry.delta());
        String kind = entry.kind().toLowerCase(Locale.ROOT).replace('_', ' ');
        String counterparty = entry.counterparty()
                .filter(id -> !SystemAccounts.isSystem(id))
                .map(id -> (entry.delta() < 0 ? " to " : " from ") + CommandSupport.nameOf(runtime, id))
                .orElse("");
        String detail = entry.reason();
        if (entry.balanceAfter().isPresent()) {
            detail += "\nBalance after: " + runtime.economy().format(entry.balanceAfter().getAsLong());
        }
        Component hover = Component.literal(detail);
        MutableComponent line = Component.literal(when + "  ").withStyle(ChatFormatting.GRAY)
                .append(Component.literal(delta).withStyle(entry.delta() < 0 ? ChatFormatting.RED : ChatFormatting.GREEN))
                .append(Component.literal("  " + kind + counterparty).withStyle(ChatFormatting.WHITE));
        //? if >=1.21.5 {
        /*return line.withStyle(style -> style.withHoverEvent(new HoverEvent.ShowText(hover)));
        *///?} else {
        return line.withStyle(style -> style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover)));
        //?}
    }
}

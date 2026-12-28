package com.simpleeconomy.ui;

import com.simpleeconomy.api.TransactionResult;
import com.simpleeconomy.command.DailyRewardBridge;
import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.config.DailySettings;
import com.simpleeconomy.rewards.DailyClaim;
import com.simpleeconomy.rewards.DailyRewardService;
import com.simpleeconomy.rewards.DailyStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongFunction;

public final class DailyScreen implements MenuView {
    private static final Logger LOGGER = LoggerFactory.getLogger(DailyScreen.class);
    private static final int DAYS_PER_ROW = 7;
    private static final DateTimeFormatter RESET_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm '(UTC'xxx')'", Locale.ROOT);

    // Captured per view so the row count stays stable across a config reload.
    private final DailySettings settings;
    private DailyStatus status;
    private boolean loadFailed;
    private boolean claiming;

    DailyScreen(DailySettings settings) {
        this.settings = settings;
    }

    public static void open(ServerPlayer player) {
        HubSupport.runtime(player).ifPresent(runtime -> {
            DailyScreen screen = new DailyScreen(runtime.config().current().daily());
            ServerMenu.open(player, screen);
            screen.load(player, runtime);
        });
    }

    @Override
    public Component title() {
        return Component.literal("Daily Rewards");
    }

    @Override
    public int rows() {
        return Math.min(6, (settings.cycleRewards().size() + DAYS_PER_ROW - 1) / DAYS_PER_ROW + 2);
    }

    @Override
    public void draw(MenuCanvas canvas) {
        canvas.fill(Icons.filler());
        canvas.set(0, Icons.button(Items.ARROW, HubSupport.text("Back", ChatFormatting.YELLOW), List.of()), click -> {
            Feedback.click(click.player());
            HubScreen.open(click.player());
        });

        Optional<EconomyRuntime> runtime = EconomyRuntime.current();
        if (runtime.isEmpty()) {
            canvas.set(4, Icons.button(Items.BARRIER,
                    HubSupport.text("Economy unavailable", ChatFormatting.RED), List.of()));
            return;
        }
        if (loadFailed) {
            canvas.set(4, Icons.button(Items.BARRIER, HubSupport.text("Could not load your streak", ChatFormatting.RED),
                    List.of(HubSupport.text("Click to retry", ChatFormatting.GRAY))),
                    click -> EconomyRuntime.current().ifPresent(current -> {
                        Feedback.click(click.player());
                        loadFailed = false;
                        ServerMenu.redraw(click.player());
                        load(click.player(), current);
                    }));
            return;
        }
        if (status == null || claiming) {
            canvas.set(4, Icons.button(Items.CLOCK,
                    HubSupport.text(claiming ? "Claiming..." : "Loading...", ChatFormatting.GRAY), List.of()));
            return;
        }
        EconomyRuntime current = runtime.get();
        drawCalendar(canvas, status, current.economy()::format,
                DailyRewardBridge.payoutMayBeBlocked(current, canvas.viewer().getUUID(), status, settings).orElse(false));
    }

    void drawCalendar(MenuCanvas canvas, DailyStatus status, LongFunction<String> money, boolean payoutMayBeBlocked) {
        boolean claimedToday = claimedToday(status);
        // The streak day claimed today, or the one the next claim would produce.
        int focus = DailyRewardService.nextStreak(status, settings);
        int cycleLength = settings.cycleRewards().size();
        int firstDay = (Math.max(focus, 1) - 1) / cycleLength * cycleLength + 1;

        canvas.set(8, Icons.button(Items.BOOK, HubSupport.text("Your streak", ChatFormatting.YELLOW),
                streakLore(status, settings)));

        List<Component> claimLore = rewardLore(money, focus);
        if (claimedToday) {
            claimLore.add(HubSupport.text(claimedAhead(status) ? nextOpening(status, settings.zone())
                    : "Come back tomorrow", ChatFormatting.GRAY));
            canvas.set(4, Icons.button(Items.LIME_DYE,
                    HubSupport.text(claimedAhead(status) ? "Already claimed" : "Claimed today", ChatFormatting.GREEN), claimLore));
        } else {
            if (payoutMayBeBlocked) {
                claimLore.addAll(limitWarning());
            }
            claimLore.add(HubSupport.text("Click to claim", ChatFormatting.GREEN));
            canvas.set(4, glint(Icons.button(Items.GOLD_BLOCK,
                    HubSupport.text("Claim day " + focus, ChatFormatting.GOLD), claimLore)),
                    click -> claim(click.player()));
        }

        for (int i = 0; i < cycleLength; i++) {
            int day = firstDay + i;
            int slot = 9 + i / DAYS_PER_ROW * 9 + 1 + i % DAYS_PER_ROW;
            boolean claimed = day < focus || day == focus && claimedToday;
            boolean claimable = day == focus && !claimedToday;
            boolean milestone = settings.milestoneBonuses().containsKey(day);

            Item item;
            ChatFormatting color;
            String state;
            if (claimed) {
                item = Items.LIME_STAINED_GLASS_PANE;
                color = ChatFormatting.GREEN;
                state = "Claimed";
            } else if (claimable) {
                item = Items.CHEST;
                color = ChatFormatting.GOLD;
                state = "Click to claim";
            } else {
                item = milestone ? Items.DIAMOND : day == focus + 1 && claimedToday ? Items.CLOCK : Items.PAPER;
                color = milestone ? ChatFormatting.AQUA : ChatFormatting.GRAY;
                state = day == focus + 1 && claimedToday && !claimedAhead(status) ? "Tomorrow" : "Upcoming";
            }
            List<Component> lore = rewardLore(money, day);
            if (claimable && payoutMayBeBlocked) {
                lore.addAll(limitWarning());
            }
            lore.add(HubSupport.text(state, color));
            ItemStack icon = Icons.button(item, HubSupport.text("Day " + day, color), lore);
            icon.setCount(i + 1);
            if (claimable) {
                canvas.set(slot, glint(icon), click -> claim(click.player()));
            } else {
                canvas.set(slot, icon);
            }
        }
    }

    static List<Component> streakLore(DailyStatus status, DailySettings settings) {
        int next = DailyRewardService.nextStreak(status, settings);
        return List.of(
                HubSupport.text("Current: " + (claimedToday(status) ? next : next - 1), ChatFormatting.GRAY),
                HubSupport.text("Best: " + status.bestStreak(), ChatFormatting.GRAY),
                HubSupport.text("Grace days: " + status.graceDays(), ChatFormatting.GRAY),
                HubSupport.text("Time zone: " + settings.zone().getId(), ChatFormatting.DARK_GRAY),
                HubSupport.text(nextOpening(status, settings.zone()), ChatFormatting.GRAY),
                HubSupport.text(missRule(status, settings), ChatFormatting.GRAY));
    }

    private static String nextOpening(DailyStatus status, ZoneId zone) {
        return (claimedAhead(status) ? "Next claim: " : "Next reset: ") + RESET_TIME.format(nextReset(status, zone));
    }

    static ZonedDateTime nextReset(DailyStatus status, ZoneId zone) {
        // A last claim after today (clock or zone moved back) blocks claiming until the day after it.
        LocalDate day = claimedAhead(status) ? status.lastClaimDay().orElseThrow() : status.today();
        return day.plusDays(1).atStartOfDay(zone);
    }

    private static String missRule(DailyStatus status, DailySettings settings) {
        if (!settings.resetOnMissedDay()) {
            return "Missed days do not reset your streak";
        }
        if (DailyRewardService.usesGrace(status, settings)) {
            return "Grace day in use, claim today to keep your streak";
        }
        if (DailyRewardService.effectiveGrace(status, settings) > 0) {
            return "Your grace day covers one missed day";
        }
        boolean lost = status.streak() > 0 && !claimedToday(status)
                && DailyRewardService.nextStreak(status, settings) == 1;
        return lost ? "Streak lost, your next claim starts at day 1" : "Missing a day resets your streak";
    }

    private static boolean claimedAhead(DailyStatus status) {
        return status.lastClaimDay().map(day -> day.isAfter(status.today())).orElse(false);
    }

    private static boolean claimedToday(DailyStatus status) {
        return status.lastClaimDay().map(day -> !day.isBefore(status.today())).orElse(false);
    }

    private static List<Component> limitWarning() {
        return List.of(
                HubSupport.text("Balance limit: this may pay no coins", ChatFormatting.RED),
                HubSupport.text("Claiming still uses up today's reward", ChatFormatting.GRAY));
    }

    private List<Component> rewardLore(LongFunction<String> money, int day) {
        List<Component> lore = new ArrayList<>();
        lore.add(HubSupport.text("Reward: " + money.apply(DailyRewardService.rewardFor(day, settings)),
                ChatFormatting.YELLOW));
        Long bonus = settings.milestoneBonuses().get(day);
        if (bonus != null) {
            lore.add(HubSupport.text("Milestone bonus: " + money.apply(bonus), ChatFormatting.AQUA));
        }
        return lore;
    }

    private static ItemStack glint(ItemStack stack) {
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    private void load(ServerPlayer player, EconomyRuntime runtime) {
        runtime.daily().status(player.getUUID()).whenComplete((result, error) -> {
            status = result;
            loadFailed = error != null;
            if (error != null) {
                LOGGER.warn("Could not load daily reward status for {}", player.getUUID(), error);
            }
            if (HubSupport.viewing(player, this)) {
                ServerMenu.redraw(player);
            }
        });
    }

    private void claim(ServerPlayer player) {
        if (claiming) {
            return;
        }
        HubSupport.runtime(player).ifPresent(runtime -> {
            claiming = true;
            Feedback.click(player);
            ServerMenu.redraw(player);
            UUID id = player.getUUID();
            runtime.daily().claim(id).whenComplete((claim, error) -> {
                claiming = false;
                status = null;
                if (error != null) {
                    LOGGER.warn("Daily reward claim failed for {}", id, error);
                }
                ServerPlayer online = runtime.server().getPlayerList().getPlayer(id);
                if (online == null) {
                    return;
                }
                announce(online, runtime, error == null ? claim : null);
                if (HubSupport.viewing(online, this)) {
                    ServerMenu.redraw(online);
                }
                load(online, runtime);
            });
        });
    }

    private static void announce(ServerPlayer player, EconomyRuntime runtime, DailyClaim claim) {
        if (claim == null) {
            Feedback.error(player, Component.literal("Could not claim your daily reward"));
            return;
        }
        switch (claim.status()) {
            case CLAIMED -> {
                String total = runtime.economy().format(Math.addExact(claim.reward(), claim.milestoneBonus()));
                String bonus = claim.milestoneBonus() > 0
                        ? " including a " + runtime.economy().format(claim.milestoneBonus()) + " milestone bonus" : "";
                Feedback.success(player, Component.literal(
                        "Day " + claim.streak() + " reward claimed: " + total + bonus));
                Feedback.actionBar(player, HubSupport.text("+" + total, ChatFormatting.GREEN));
            }
            case ALREADY_CLAIMED -> Feedback.info(player,
                    Component.literal("You already claimed today's reward"));
            case BUSY -> Feedback.error(player, Component.literal("The economy is busy, try again"));
            case UNAVAILABLE -> Feedback.error(player, Component.literal("Economy unavailable"));
            case FAILED -> Feedback.error(player, Component.literal(failure(claim)));
        }
    }

    static String failure(DailyClaim claim) {
        boolean overLimit = claim.ledger()
                .map(result -> result.status() == TransactionResult.Status.LIMIT_EXCEEDED).orElse(false);
        return overLimit
                ? "No coins paid, the reward would go over the balance limit. Day " + claim.streak()
                        + " still counts for your streak"
                : "Could not claim your daily reward";
    }
}

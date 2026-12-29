package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.core.Money;
import com.simpleeconomy.market.MarketStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.function.LongConsumer;

final class ShopSellScreen extends ShopDraftScreen {
    private static final String ONE_OFF = ListingText.ONE_OFF_LINE.toLowerCase(Locale.ROOT);

    private boolean unstackable;

    ShopSellScreen(ServerPlayer player, Runnable back) {
        super(player, back);
    }

    @Override
    public Component title() {
        return ShopUi.text("Sell an item");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    void itemSelected(ItemStack stack) {
        quantity = stack.getCount();
        unstackable = stack.getMaxStackSize() == 1;
    }

    private long owned() {
        return item == null ? 0 : InventoryPort.of(player).count(item);
    }

    private static long stockLimit(EconomyRuntime runtime) {
        return runtime.config().current().market().maxListingStock();
    }

    @Override
    void render(EconomyRuntime runtime) {
        long owned = owned();
        long limit = stockLimit(runtime);
        boolean oneOff = item != null && unstackable && owned <= 1;
        if (oneOff) {
            quantity = 1;
            bundleSize = 1;
        }
        ListingText terms = terms(runtime, OptionalLong.of(item == null ? 0 : quantity));
        itemSlot(4, terms);
        if (oneOff) {
            // Better-UI reads both numbers, so they stay as information.
            set(13, unavailable(terms.bundleLabel(), ONE_OFF));
            set(31, unavailable(terms.stockLabel(), ONE_OFF));
        } else {
            bundleRow(runtime, terms, limit);
            stockRow(terms, owned, limit);
        }
        priceStep(20, -1, runtime);
        priceButton(22, runtime, terms);
        priceStep(24, 1, runtime);
        categoryButton(40);
        backButton(45, back);
        submitButton(49, "List for sale", problems(terms, owned, limit), () -> summary(runtime, terms), () -> list(runtime));
    }

    private void bundleRow(EconomyRuntime runtime, ListingText terms, long limit) {
        bundleStep(10, -16, limit);
        bundleStep(11, -1, limit);
        bundleButton(13, runtime, terms);
        bundleStep(15, 1, limit);
        bundleStep(16, 16, limit);
    }

    private void bundleStep(int slot, long delta, long limit) {
        // A big step up from 1 lands on 16 instead of 17.
        long next = step(bundleSize == 1 && delta > 1 ? 0 : bundleSize, delta, 1, limit);
        stepButton(slot, delta, bundleSize, next, delta > 0 ? "at most " + ListingText.itemCount(limit) : "at least 1 item",
                value -> bundleSize = value);
    }

    private void priceStep(int slot, int direction, EconomyRuntime runtime) {
        long coin = new Money(runtime.config().current().currency()).scale();
        long max = runtime.config().current().market().maxUnitPrice();
        String label = (direction > 0 ? "+" : "-") + ShopUi.money(runtime, coin);
        long one = step(unitPrice, direction * coin, coin, max);
        long ten = step(unitPrice, direction * 10 * coin, coin, max);
        if (one == unitPrice) {
            set(slot, unavailable(label, direction > 0 ? "at most " + ShopUi.money(runtime, max)
                    : unitPrice == 0 ? "no price set yet" : "type a lower price"));
            return;
        }
        button(slot, stepIcon(label, direction > 0,
                        ShopUi.text("Left: set " + ShopUi.money(runtime, one), ChatFormatting.GRAY),
                        ShopUi.text("Right: set " + ShopUi.money(runtime, ten), ChatFormatting.GRAY)),
                click -> {
                    unitPrice = click.kind() == ClickKind.RIGHT ? ten : one;
                    refresh();
                });
    }

    private void stockRow(ListingText terms, long owned, long limit) {
        long max = Math.min(owned, limit);
        String all = "All (" + max + ")";
        if (max < 1) {
            String reason = item == null ? "choose an item first" : stockProblem(owned, limit);
            set(28, unavailable("-10", reason));
            set(29, unavailable("-1", reason));
            set(31, unavailable(terms.stockLabel(), reason));
            set(33, unavailable("+1", reason));
            set(34, unavailable("+10", reason));
            set(35, unavailable(all, reason));
            return;
        }
        stockStep(28, -10, owned, limit);
        stockStep(29, -1, owned, limit);
        button(31, ShopUi.button(Items.BARREL, ShopUi.text(terms.stockLabel(), ChatFormatting.WHITE),
                        ShopUi.text("Click to type an amount", ChatFormatting.GRAY)),
                click -> promptNumber("Stock", Math.min(quantity, max), max, value -> {
                    quantity = value;
                    show();
                }));
        stockStep(33, 1, owned, limit);
        stockStep(34, 10, owned, limit);
        quantityButton(35, max, all, max);
    }

    private void stockStep(int slot, long delta, long owned, long limit) {
        stepButton(slot, delta, quantity, step(quantity, delta, 1, Math.min(owned, limit)),
                delta > 0 ? stockProblem(owned, limit) : "at least 1 item", value -> quantity = value);
    }

    private void stepButton(int slot, long delta, long value, long next, String reason, LongConsumer change) {
        String label = (delta > 0 ? "+" : "") + delta;
        if (next == value) {
            set(slot, unavailable(label, reason));
            return;
        }
        button(slot, stepIcon(label, delta > 0,
                        ShopUi.text("Click to set " + ListingText.itemCount(next), ChatFormatting.GRAY)),
                click -> {
                    change.accept(next);
                    refresh();
                });
    }

    private static ItemStack stepIcon(String label, boolean up, Component... lore) {
        return ShopUi.button(up ? Items.LIME_DYE : Items.ORANGE_DYE,
                ShopUi.text(label, up ? ChatFormatting.GREEN : ChatFormatting.YELLOW), lore);
    }

    private static long step(long value, long delta, long min, long max) {
        if (delta > 0) {
            return value >= max ? value : value > max - delta ? max : value + delta;
        }
        return value <= min ? value : Math.max(min, Math.min(max, value + delta));
    }

    private static String stockProblem(long owned, long limit) {
        if (owned > limit) {
            return "at most " + ListingText.itemCount(limit) + " in one listing";
        }
        return "you have " + (owned == 0 ? "none" : "only " + owned) + " of this item";
    }

    private List<String> problems(ListingText terms, long owned, long limit) {
        List<String> problems = missingChoices();
        if (item != null && quantity > Math.min(owned, limit)) {
            String problem = stockProblem(owned, limit);
            problems.add(Character.toUpperCase(problem.charAt(0)) + problem.substring(1));
        } else if (item != null && terms.soldOut()) {
            problems.add(terms.stockSentence());
        }
        return problems;
    }

    private List<Component> summary(EconomyRuntime runtime, ListingText terms) {
        long taxBps = runtime.config().current().market().salesTaxBps();
        List<Component> lore = new ArrayList<>();
        lore.add(ShopUi.text(terms.offerSentence(), ChatFormatting.GOLD));
        lore.add(ShopUi.text(terms.stockSentence(), ChatFormatting.WHITE));
        try {
            long gross = Money.multiply(unitPrice, quantity / bundleSize);
            long tax = Money.basisPoints(gross, taxBps, RoundingMode.FLOOR);
            lore.add(ShopUi.text("Gross: " + ShopUi.money(runtime, gross), ChatFormatting.WHITE));
            lore.add(ShopUi.text("Tax: " + ShopUi.money(runtime, tax) + " ("
                    + BigDecimal.valueOf(taxBps, 2).toPlainString() + "%)", ChatFormatting.GRAY));
            lore.add(ShopUi.text("Net payout: " + ShopUi.money(runtime, Money.subtract(gross, tax)), ChatFormatting.GREEN));
        } catch (ArithmeticException e) {
            lore.add(ShopUi.text("Total is too large", ChatFormatting.RED));
        }
        return lore;
    }

    private void list(EconomyRuntime runtime) {
        long amount = quantity;
        String name = displayName;
        if (amount > Math.min(owned(), stockLimit(runtime))) {
            ShopUi.fail(player, MarketStatus.ITEMS_MISSING);
            refresh();
            return;
        }
        submit(runtime.market().createListing(InventoryPort.of(player), item, name, category, amount, unitPrice,
                        bundleSize),
                (current, result) -> {
                    if (result.status() != MarketStatus.SUCCESS) {
                        ShopUi.failDeposit(current, result.status());
                        return;
                    }
                    Feedback.success(current, ShopUi.text("Listed " + amount + "x " + name, ChatFormatting.GREEN));
                    if (isCurrent()) {
                        back.run();
                    }
                });
    }
}

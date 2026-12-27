package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.core.Money;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

abstract class ShopView implements MenuView {
    protected final ServerPlayer player;
    private MenuCanvas canvas;
    private boolean pending;
    private boolean hinted;

    ShopView(ServerPlayer player) {
        this.player = player;
    }

    Permissions.Node permission() {
        return Permissions.SHOP;
    }

    abstract void render(EconomyRuntime runtime);

    @Override
    public final void draw(MenuCanvas canvas) {
        this.canvas = canvas;
        canvas.fill(Icons.filler());
        Optional<EconomyRuntime> runtime = EconomyRuntime.current();
        if (runtime.isPresent()) {
            render(runtime.get());
        } else {
            canvas.set(rows() * 9 / 2, ShopUi.button(Items.BARRIER, ShopUi.text("Economy unavailable", ChatFormatting.RED)));
        }
    }

    final void show() {
        if (player.hasDisconnected() || !permitted()) {
            return;
        }
        ServerMenu.open(player, this);
    }

    final boolean isCurrent() {
        return ShopUi.isLive(player) && player.containerMenu instanceof ServerMenu menu && menu.view() == this;
    }

    final void refresh() {
        if (isCurrent()) {
            ServerMenu.redraw(player);
        }
    }

    final boolean pending() {
        return pending;
    }

    final boolean ready() {
        return !pending && !player.hasDisconnected() && EconomyRuntime.current().isPresent() && permitted();
    }

    private boolean permitted() {
        if (Permissions.check(player, permission())) {
            return true;
        }
        Feedback.error(player, ShopUi.text("You do not have permission to do that.", ChatFormatting.RED));
        return false;
    }

    final void set(int slot, ItemStack icon) {
        canvas.set(slot, icon);
    }

    final void button(int slot, ItemStack icon, Consumer<MenuClick> action) {
        canvas.set(slot, icon, click -> {
            if (ready()) {
                Feedback.click(player);
                action.accept(click);
            }
        });
    }

    /** A button that moves money or items for good; only a left shift-click runs it, so scrolling over it cannot. */
    final void transactionButton(int slot, String action, List<Component> details, Runnable confirm) {
        Component instruction = ShopUi.text("Shift-click to " + action, ChatFormatting.YELLOW);
        List<Component> lore = new ArrayList<>();
        lore.add(instruction);
        lore.addAll(details);
        canvas.set(slot, Icons.button(Items.LIME_CONCRETE, ShopUi.text("Shift-click", ChatFormatting.GREEN), lore), click -> {
            if (ready()) {
                hint(instruction);
            }
        }, click -> {
            if (ready()) {
                Feedback.click(player);
                confirm.run();
            }
        });
    }

    // Chat gets one line per screen, the action bar every time.
    private void hint(Component instruction) {
        Feedback.actionBar(player, instruction);
        if (hinted) {
            Feedback.play(player, SoundEvents.VILLAGER_NO, 0.5f, 1.0f);
        } else {
            hinted = true;
            Feedback.error(player, instruction);
        }
    }

    final void backButton(int slot, Runnable back) {
        button(slot, ShopUi.button(Items.ARROW, ShopUi.text("Back", ChatFormatting.YELLOW)), click -> back.run());
    }

    final void pager(int previousSlot, int nextSlot, int page, int pageCount, java.util.function.IntConsumer go) {
        if (page > 0) {
            button(previousSlot, ShopUi.button(Items.ARROW, ShopUi.text("Previous page", ChatFormatting.YELLOW)), click -> {
                go.accept(page - 1);
                refresh();
            });
        }
        if (page + 1 < pageCount) {
            button(nextSlot, ShopUi.button(Items.ARROW, ShopUi.text("Next page", ChatFormatting.YELLOW)), click -> {
                go.accept(page + 1);
                refresh();
            });
        }
    }

    static int pageCount(int size, int pageSize) {
        return Math.max(1, (size + pageSize - 1) / pageSize);
    }

    static <T> List<T> pageOf(List<T> items, int page, int pageSize) {
        int from = Math.min(items.size(), page * pageSize);
        return items.subList(from, Math.min(items.size(), from + pageSize));
    }

    final <T> void submit(CompletableFuture<T> future, BiConsumer<ServerPlayer, T> onResult) {
        pending = true;
        refresh();
        ShopUi.await(player, future, () -> {
            pending = false;
            refresh();
        }, (current, value) -> {
            onResult.accept(current, value);
            refresh();
        });
    }

    final void promptText(String title, String initial, int maxLength, Consumer<String> action) {
        AnvilInputMenu.open(player, ShopUi.text(title), initial, text -> {
            int length = text.strip().length();
            return length >= 1 && length <= maxLength
                    ? Optional.empty()
                    : Optional.of(ShopUi.text("Use 1 to " + maxLength + " characters", ChatFormatting.RED));
        }, text -> action.accept(text.strip()), this::show);
    }

    final void promptSearch(String initial, Consumer<String> action) {
        AnvilInputMenu.open(player, ShopUi.text("Search"), initial, text -> Optional.empty(),
                text -> action.accept(text.strip()), this::show);
    }

    final void promptNumber(String title, long max, LongConsumer action) {
        promptNumber(title, 1, max, action);
    }

    final void promptNumber(String title, long initial, long max, LongConsumer action) {
        AnvilInputMenu.open(player, ShopUi.text(title), Long.toString(initial), text -> parseNumber(text, max).isPresent()
                        ? Optional.empty()
                        : Optional.of(ShopUi.text("Enter a whole number from 1 to " + max, ChatFormatting.RED)),
                text -> parseNumber(text, max).ifPresent(action), this::show);
    }

    final void promptMoney(EconomyRuntime runtime, String title, long initial, long max, LongConsumer action) {
        Money money = new Money(runtime.config().current().currency());
        AnvilInputMenu.open(player, ShopUi.text(title), initial > 0 ? money.formatPlain(initial) : "",
                text -> parseMoney(money, text, max).isPresent()
                        ? Optional.empty()
                        : Optional.of(ShopUi.text("Enter an amount above 0, at most " + money.format(max), ChatFormatting.RED)),
                text -> parseMoney(money, text, max).ifPresent(action), this::show);
    }

    private static OptionalLong parseNumber(String text, long max) {
        try {
            long value = Long.parseLong(text.strip());
            return value >= 1 && value <= max ? OptionalLong.of(value) : OptionalLong.empty();
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    private static OptionalLong parseMoney(Money money, String text, long max) {
        OptionalLong value = money.parse(text.strip());
        return value.isPresent() && value.getAsLong() > 0 && value.getAsLong() <= max ? value : OptionalLong.empty();
    }
}

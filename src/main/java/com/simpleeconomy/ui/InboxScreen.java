package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.inventory.ClaimResult;
import com.simpleeconomy.inventory.InboxEntry;
import com.simpleeconomy.inventory.InboxSource;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.UUID;

public final class InboxScreen extends ShopView {
    private static final int PAGE_SIZE = 45;

    private List<InboxEntry> entries;
    private int page;

    private InboxScreen(ServerPlayer player) {
        super(player);
    }

    public static void open(ServerPlayer player) {
        if (EconomyRuntime.current().isEmpty()) {
            Feedback.error(player, ShopUi.text("Economy unavailable.", ChatFormatting.RED));
            return;
        }
        InboxScreen screen = new InboxScreen(player);
        screen.show();
        if (screen.isCurrent()) {
            screen.recover();
        }
    }

    @Override
    Permissions.Node permission() {
        return Permissions.USE;
    }

    @Override
    public Component title() {
        return ShopUi.text("Inbox");
    }

    @Override
    public int rows() {
        return 6;
    }

    private void recover() {
        EconomyRuntime.current().ifPresent(runtime -> submit(
                runtime.handoffs().recover(InventoryPort.of(player))
                        .thenCompose(report -> runtime.handoffs().inbox(player.getUUID())),
                (current, loaded) -> entries = loaded));
    }

    private void reload() {
        EconomyRuntime.current().ifPresent(runtime -> submit(runtime.handoffs().inbox(player.getUUID()),
                (current, loaded) -> entries = loaded));
    }

    @Override
    void render(EconomyRuntime runtime) {
        button(46, ShopUi.button(Items.COMPASS, ShopUi.text("Marketplace", ChatFormatting.YELLOW)),
                click -> MarketScreen.open(player));
        if (pending()) {
            set(49, ShopUi.button(Items.CLOCK, ShopUi.text("Working...", ChatFormatting.YELLOW)));
        }
        button(51, ShopUi.button(Items.CLOCK, ShopUi.text("Refresh", ChatFormatting.AQUA)), click -> recover());
        if (entries == null) {
            if (!pending()) {
                set(22, ShopUi.button(Items.BARRIER, ShopUi.text("Could not load your inbox", ChatFormatting.RED),
                        ShopUi.text("Click Refresh to retry", ChatFormatting.GRAY)));
            }
            return;
        }
        int pages = pageCount(entries.size(), PAGE_SIZE);
        page = Math.min(page, pages - 1);
        List<InboxEntry> visible = pageOf(entries, page, PAGE_SIZE);
        for (int slot = 0; slot < visible.size(); slot++) {
            InboxEntry entry = visible.get(slot);
            button(slot, icon(entry), click -> claim(List.of(entry.inboxId())));
        }
        if (entries.isEmpty()) {
            set(22, ShopUi.button(Items.BARRIER, ShopUi.text("Your inbox is empty", ChatFormatting.GRAY)));
        } else if (!pending()) {
            button(49, ShopUi.button(Items.HOPPER, ShopUi.text("Claim all", ChatFormatting.GREEN)),
                    click -> claim(List.of()));
        }
        pager(45, 53, page, pages, target -> page = target);
    }

    private ItemStack icon(InboxEntry entry) {
        String name = InventoryItemCodec.displayName(entry.item(), player.registryAccess());
        return ShopUi.item(player, entry.item(), name, entry.quantity(), List.of(
                ShopUi.text("Quantity: " + entry.quantity(), ChatFormatting.WHITE),
                ShopUi.text("From: " + source(entry), ChatFormatting.GRAY),
                ShopUi.text("Received: " + ShopUi.date(entry.createdAt()), ChatFormatting.GRAY),
                ShopUi.text("Click to claim", ChatFormatting.YELLOW)));
    }

    // A returned handoff has a bare id here, received trade items have "trade:<id>".
    private static String source(InboxEntry entry) {
        return entry.source() == InboxSource.HANDOFF_RETURN && entry.sourceRef().startsWith("trade:")
                ? "Trade" : ShopUi.pretty(entry.source());
    }

    private void claim(List<UUID> inboxIds) {
        EconomyRuntime.current().ifPresent(runtime -> submit(
                runtime.handoffs().claim(InventoryPort.of(player), inboxIds),
                (current, result) -> {
                    report(current, result);
                    reload();
                }));
    }

    private static void report(ServerPlayer player, ClaimResult result) {
        long delivered = ShopUi.quantity(result.delivered());
        switch (result.status()) {
            case CLAIMED -> Feedback.success(player, ShopUi.text("Claimed " + delivered + " items", ChatFormatting.GREEN));
            case PARTIAL -> Feedback.info(player, ShopUi.text("Claimed " + delivered
                    + " items, inventory full for the rest", ChatFormatting.YELLOW));
            case NO_SPACE -> Feedback.error(player, ShopUi.text("Your inventory is full", ChatFormatting.RED));
            case NOTHING_TO_CLAIM -> Feedback.info(player, ShopUi.text("Nothing to claim", ChatFormatting.YELLOW));
            case IN_PROGRESS -> Feedback.error(player, ShopUi.text("Another item transfer is still in progress",
                    ChatFormatting.RED));
            case BUSY -> Feedback.error(player, ShopUi.text("The economy is busy, try again", ChatFormatting.RED));
            case PLAYER_OFFLINE, PERSIST_FAILED, UNAVAILABLE, FAILED ->
                    Feedback.error(player, ShopUi.text("Could not claim your items", ChatFormatting.RED));
        }
    }
}

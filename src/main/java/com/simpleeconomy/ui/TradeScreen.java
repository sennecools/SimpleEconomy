package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.trade.TradeOffer;
import com.simpleeconomy.trade.TradeSession;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.EntityBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Both offers while they can still change. Shows the session and passes clicks on; it holds no trade rules. */
final class TradeScreen extends ShopView {
    static final int GRID_ROWS = 3;
    private static final int BLINK_TICKS = 10;

    private final TradeSessions.Link link;

    TradeScreen(ServerPlayer player, TradeSessions.Link link) {
        super(player);
        this.link = link;
    }

    @Override
    Permissions.Node permission() {
        return Permissions.TRADE;
    }

    @Override
    public Component title() {
        return ShopUi.text("Trade");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    void render(EconomyRuntime runtime) {
        TradeSession session = link.session();
        List<TradeSession.Change> changes = session.changes(link.viewer());
        side(session, changes, true);
        side(session, changes, false);
        coins(runtime, session, changes);
        middle(runtime, session, changes);
        readyButton(session);
        set(49, ShopUi.button(Items.BOOK, ShopUi.text("How to trade", ChatFormatting.WHITE),
                ShopUi.text("Click an item below"),
                ShopUi.text("to offer the stack."),
                ShopUi.text("Right click offers one."),
                ShopUi.text("Nothing moves until"),
                ShopUi.text("you both confirm.")));
        button(50, ShopUi.button(Items.RED_CONCRETE, ShopUi.text("Cancel trade", ChatFormatting.RED),
                ShopUi.text("You both keep everything")), onLeft(link::cancel));
    }

    @Override
    public void clickPlayerInventory(MenuClick click) {
        Slot slot = player.containerMenu.getSlot(click.slot());
        if (slot.hasItem() && ready()) {
            Feedback.click(player);
            link.offer(slot.getContainerSlot(), click.kind() == ClickKind.LEFT);
        }
    }

    @Override
    public void closed(ServerPlayer viewer) {
        link.closed();
    }

    private void side(TradeSession session, List<TradeSession.Change> changes, boolean yours) {
        UUID owner = yours ? link.viewer() : link.other();
        String name = yours ? "You" : link.otherName();
        boolean isReady = session.isReady(owner);
        set(yours ? 0 : 8, Icons.head(owner, yours ? player.getScoreboardName() : name,
                ShopUi.text(name + (isReady ? ": ready" : ": not ready"),
                        isReady ? ChatFormatting.GREEN : ChatFormatting.GRAY), List.of()));

        Set<Integer> changed = changes.stream().filter(change -> change.owner().equals(owner))
                .map(TradeSession.Change::place).collect(Collectors.toSet());
        TradeOffer offer = session.offer(owner);
        for (int place = 0; place < link.itemPlaces(); place++) {
            int slot = placeSlot(yours, place);
            Optional<TradeOffer.Line> line = offer.at(place);
            if (line.isEmpty()) {
                set(slot, ItemStack.EMPTY);
                continue;
            }
            ItemStack icon = icon(link.items(owner).icon(line.get()), changed.contains(place), yours);
            if (yours) {
                int clicked = place;
                button(slot, icon, click -> link.takeBack(clicked));
            } else {
                set(slot, icon);
            }
        }
        for (int row = 0; row < GRID_ROWS; row++) {
            int shown = row;
            boolean rowChanged = changed.stream()
                    .anyMatch(place -> place != TradeSession.Change.COINS && place / GRID_ROWS == shown);
            set(paneSlot(yours, row), rowChanged
                    ? pane(Items.ORANGE_STAINED_GLASS_PANE, "This row changed", ChatFormatting.GOLD)
                    : isReady ? pane(Items.LIME_STAINED_GLASS_PANE, "Ready", ChatFormatting.GREEN)
                    : pane(Items.GRAY_STAINED_GLASS_PANE, "Not ready", ChatFormatting.GRAY));
        }
    }

    private void coins(EconomyRuntime runtime, TradeSession session, List<TradeSession.Change> changes) {
        List<Component> yours = new ArrayList<>();
        yours.add(ShopUi.text("Your balance: " + ShopUi.money(runtime, link.balance()), ChatFormatting.GRAY));
        boolean yoursChanged = coinsChanged(changes, link.viewer());
        if (yoursChanged) {
            yours.add(changedLine());
        }
        yours.add(ShopUi.text("Click to type an amount", ChatFormatting.YELLOW));
        yours.add(ShopUi.text("Right click to clear", ChatFormatting.YELLOW));
        ItemStack own = Icons.button(Items.SUNFLOWER, ShopUi.text("You add "
                + ShopUi.money(runtime, session.offer(link.viewer()).coins()), ChatFormatting.GOLD), yours);
        button(1, yoursChanged ? blink(own) : own, click -> {
            if (click.kind() == ClickKind.RIGHT) {
                link.clearCoins();
            } else {
                link.promptCoins();
            }
        });

        boolean theirsChanged = coinsChanged(changes, link.other());
        ItemStack theirs = Icons.button(Items.SUNFLOWER, ShopUi.text(link.otherName() + " adds "
                        + ShopUi.money(runtime, session.offer(link.other()).coins()), ChatFormatting.GOLD),
                theirsChanged ? List.of(changedLine()) : List.of());
        set(7, theirsChanged ? blink(theirs) : theirs);
    }

    private void middle(EconomyRuntime runtime, TradeSession session, List<TradeSession.Change> changes) {
        List<TradeSession.Change> theirs = changes.stream()
                .filter(change -> change.owner().equals(link.other())).toList();
        if (!changes.isEmpty()) {
            List<Component> lore = new ArrayList<>();
            for (TradeSession.Change change : theirs.isEmpty() ? changes : theirs) {
                lore.add(ShopUi.text(describe(runtime, change), ChatFormatting.WHITE));
            }
            lore.add(ShopUi.text("Ready is off for both", ChatFormatting.GRAY));
            set(22, Icons.button(Items.BELL, ShopUi.text((theirs.isEmpty() ? "You" : link.otherName())
                    + " changed the offer", ChatFormatting.GOLD), lore));
        } else if (link.otherTyping()) {
            set(22, ShopUi.button(Items.CLOCK, ShopUi.text(link.otherName() + " is typing an amount",
                    ChatFormatting.YELLOW)));
        } else if (session.menu(link.other()) == TradeSession.Menu.NONE
                || session.isReady(link.viewer()) && !session.isReady(link.other())) {
            set(22, ShopUi.button(Items.CLOCK, ShopUi.text("Waiting for " + link.otherName(), ChatFormatting.YELLOW)));
        }
    }

    private String describe(EconomyRuntime runtime, TradeSession.Change change) {
        return change.item()
                .map(item -> link.items(change.owner()).name(item) + ": " + change.before() + " -> " + change.after())
                .orElseGet(() -> "Coins: " + ShopUi.money(runtime, change.before()) + " -> "
                        + ShopUi.money(runtime, change.after()));
    }

    private void readyButton(TradeSession session) {
        if (session.offer(link.viewer()).isEmpty() && session.offer(link.other()).isEmpty()) {
            set(48, ShopUi.button(Items.GRAY_DYE, ShopUi.text("Nothing offered yet", ChatFormatting.GRAY)));
        } else if (session.readyIn() > 0) {
            int seconds = seconds(session.readyIn());
            ItemStack clock = ShopUi.button(Items.CLOCK, ShopUi.text("Ready in " + seconds, ChatFormatting.YELLOW),
                    ShopUi.text("Look at the offer again.", ChatFormatting.GRAY));
            clock.setCount(seconds);
            set(48, clock);
        } else if (session.isReady(link.viewer())) {
            button(48, ShopUi.button(Items.YELLOW_CONCRETE, ShopUi.text("Not ready", ChatFormatting.YELLOW),
                    ShopUi.text("Click to take Ready back", ChatFormatting.GRAY)), onLeft(link::unready));
        } else {
            button(48, ShopUi.button(Items.LIME_CONCRETE, ShopUi.text("Ready", ChatFormatting.GREEN),
                    ShopUi.text("You check it once more after this", ChatFormatting.GRAY)), onLeft(link::ready));
        }
    }

    static Consumer<MenuClick> onLeft(Runnable action) {
        return click -> {
            if (click.kind() == ClickKind.LEFT) {
                action.run();
            }
        };
    }

    private ItemStack icon(ItemStack stack, boolean changed, boolean yours) {
        List<Component> facts = new ArrayList<>();
        if (changed) {
            facts.add(changedLine());
        }
        if (yours) {
            facts.add(ShopUi.text("Click to take it back", ChatFormatting.YELLOW));
        }
        ItemStack icon = withFacts(stack, facts);
        return changed ? blink(icon) : icon;
    }

    // Blinks instead of a steady glint, so enchanted items are marked too; TradeSessions redraws often enough for it.
    private ItemStack blink(ItemStack icon) {
        int blinks = player.level().getServer().getTickCount() / BLINK_TICKS;
        if (icon.getItem() instanceof BlockItem item && item.getBlock() instanceof EntityBlock) {
            return blinks % 4 == 3 ? flash(icon) : icon;
        }
        icon.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, blinks % 2 == 0);
        return icon;
    }

    // Shulker boxes, chests, heads and most machines draw without glint, so these flash orange under their own name.
    private static ItemStack flash(ItemStack icon) {
        ItemStack flash = new ItemStack(Items.ORANGE_STAINED_GLASS_PANE, icon.getCount());
        flash.set(DataComponents.ITEM_NAME, icon.getHoverName());
        flash.set(DataComponents.LORE, icon.getOrDefault(DataComponents.LORE, ItemLore.EMPTY));
        return flash;
    }

    private static boolean coinsChanged(List<TradeSession.Change> changes, UUID owner) {
        return changes.stream().anyMatch(change -> change.owner().equals(owner)
                && change.place() == TradeSession.Change.COINS);
    }

    private static Component changedLine() {
        return ShopUi.text("Changed", ChatFormatting.GOLD);
    }

    static int placeSlot(boolean yours, int place) {
        return (yours ? 9 : 15) + place / GRID_ROWS * 9 + place % GRID_ROWS;
    }

    static int paneSlot(boolean yours, int row) {
        return (yours ? 12 : 14) + row * 9;
    }

    static ItemStack pane(ItemLike item, String name, ChatFormatting color) {
        return ShopUi.button(item, ShopUi.text(name, color));
    }

    static int seconds(int ticks) {
        return (ticks + 19) / 20;
    }

    /** Reveals the display copy and adds the server's lines after its own lore, first the real id if it was renamed. */
    static ItemStack withFacts(ItemStack stack, List<Component> facts) {
        TradeItems.reveal(stack);
        List<Component> lines = new ArrayList<>();
        TradeItems.realItem(stack).ifPresent(id -> lines.add(ShopUi.text("Real item: " + id, ChatFormatting.RED)));
        lines.addAll(facts);
        if (!lines.isEmpty()) {
            List<Component> own = stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines();
            stack.set(DataComponents.LORE, new ItemLore(ListingText.lore(own, lines, ItemLore.MAX_LINES)));
        }
        return stack;
    }
}

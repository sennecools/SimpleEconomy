package com.simpleeconomy.ui;

import com.simpleeconomy.inventory.ItemDataLimits;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.trade.TradeOffer;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
//? if >=1.21.5 {
/*import net.minecraft.world.item.component.TooltipDisplay;
*///?}

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** What one player offers in one trade, as stack copies that are only compared and shown, never handed out. */
final class TradeItems {
    /** An empty key means refused; the refusal is text for the player. */
    record Check(Optional<ItemKey> key, String refusal) {
    }

    private record Held(ItemStack copy, ItemKey key) {
    }

    private final ServerPlayer player;
    private final Map<Integer, Held> held = new HashMap<>();
    private final Map<ItemKey, String> names = new HashMap<>();

    TradeItems(ServerPlayer player) {
        this.player = player;
    }

    /** {@code alreadyOffered} holds the items of the other slots in this offer. */
    Check check(int inventorySlot, List<ItemKey> alreadyOffered) {
        ItemStack live = live(inventorySlot);
        if (live.isEmpty()) {
            return refused("There is no item in that slot.");
        }
        Optional<ItemKey> key = savedKey(live);
        if (key.isEmpty()) {
            return refused("That item cannot be saved safely, so it cannot be traded.");
        }
        if (!ItemDataLimits.accepts(List.of(key.get()))) {
            return refused("That item holds too much data to trade.");
        }
        List<ItemKey> side = new ArrayList<>(alreadyOffered);
        side.add(key.get());
        if (!ItemDataLimits.accepts(side)) {
            return refused("Your offer holds too much data. Take something back first.");
        }
        return new Check(key, "");
    }

    void remember(int inventorySlot) {
        ItemStack live = live(inventorySlot);
        if (live.isEmpty()) {
            held.remove(inventorySlot);
            return;
        }
        ItemKey key = InventoryItemCodec.encode(live, player.registryAccess());
        held.put(inventorySlot, new Held(live.copy(), key));
        names.put(key, describe(live));
    }

    void forget(int inventorySlot) {
        held.remove(inventorySlot);
    }

    /** The live count while the slot still holds exactly the remembered item, else 0. */
    int available(int inventorySlot) {
        Held item = held.get(inventorySlot);
        ItemStack live = live(inventorySlot);
        return item != null && ItemStack.isSameItemSameComponents(live, item.copy()) ? live.getCount() : 0;
    }

    /** The same, and 0 as well when the slot was remembered with another item than this line offers. */
    int available(TradeOffer.Line line) {
        Held item = held.get(line.slot());
        return item != null && item.key().equals(line.item()) ? available(line.slot()) : 0;
    }

    /** Always the item of the line itself, also when its slot holds something else by now. */
    ItemStack icon(TradeOffer.Line line) {
        Held item = held.get(line.slot());
        if (item != null && item.key().equals(line.item())) {
            return item.copy().copyWithCount(line.count());
        }
        try {
            return InventoryItemCodec.decode(line.item(), player.registryAccess(), line.count());
        } catch (ItemDecodeException e) {
            return ShopUi.button(Items.BARRIER, ShopUi.text("Unknown item", ChatFormatting.RED));
        }
    }

    /** Also knows items that are no longer offered. A renamed item gets its real id behind the name. */
    String name(ItemKey item) {
        return names.computeIfAbsent(item, key -> {
            try {
                return describe(InventoryItemCodec.decode(key, player.registryAccess(), 1));
            } catch (ItemDecodeException e) {
                return "Unknown item";
            }
        });
    }

    /** The registry id when a player chose the name that this item shows. */
    static Optional<String> realItem(ItemStack stack) {
        return stack.has(DataComponents.CUSTOM_NAME) || stack.has(DataComponents.WRITTEN_BOOK_CONTENT)
                ? Optional.of(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())
                : Optional.empty();
    }

    /** Makes a display copy readable: an item must not hide its name or tooltip from the other player. */
    static void reveal(ItemStack icon) {
        //? if >=1.21.5 {
        /*if (!icon.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT).shows(DataComponents.LORE)) {
            icon.set(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT);
        }
        *///?} else {
        icon.remove(DataComponents.HIDE_TOOLTIP);
        //?}
        if (!readable(icon.getHoverName())) {
            icon.set(DataComponents.CUSTOM_NAME, Component.empty().withStyle(style -> style.withItalic(false))
                    .append(plainName(icon)));
        }
    }

    private static Component plainName(ItemStack stack) {
        Component name = new ItemStack(stack.getItem()).getHoverName();
        return readable(name) ? name : Component.literal(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
    }

    private static boolean readable(Component name) {
        return ChatFormatting.stripFormatting(name.getString()).codePoints().anyMatch(c -> !Character.isWhitespace(c)
                && !Character.isSpaceChar(c) && !Character.isISOControl(c) && Character.getType(c) != Character.FORMAT);
    }

    private static String describe(ItemStack stack) {
        String name = readable(stack.getHoverName()) ? ShopUi.itemName(stack) : plainName(stack).getString();
        return name + realItem(stack).map(id -> " (" + id + ")").orElse("");
    }

    private ItemStack live(int inventorySlot) {
        return inventorySlot >= 0 && inventorySlot < TradeOffer.INVENTORY_SLOTS
                ? player.getInventory().getItem(inventorySlot) : ItemStack.EMPTY;
    }

    // Items of other mods can fail in their own codec in any way, and each of those means "do not trade it".
    private Optional<ItemKey> savedKey(ItemStack stack) {
        try {
            ItemKey key = InventoryItemCodec.encode(stack, player.registryAccess());
            ItemStack loaded = InventoryItemCodec.decode(key, player.registryAccess(), 1);
            boolean survives = ItemStack.isSameItemSameComponents(stack, loaded)
                    && InventoryItemCodec.encode(loaded, player.registryAccess()).equals(key);
            return survives ? Optional.of(key) : Optional.empty();
        } catch (ItemDecodeException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static Check refused(String reason) {
        return new Check(Optional.empty(), reason);
    }
}

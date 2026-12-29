package com.simpleeconomy.ui;

import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.inventory.ItemKey;
import net.minecraft.core.HolderLookup;

import java.util.Objects;
import java.util.function.Predicate;

/** Matches stored items that never stack; an item that cannot be decoded does not match. */
public record SingleStackItems(HolderLookup.Provider registries) implements Predicate<ItemKey> {

    public SingleStackItems {
        Objects.requireNonNull(registries, "registries");
    }

    @Override
    public boolean test(ItemKey item) {
        try {
            return InventoryItemCodec.decode(item, registries, 1).getMaxStackSize() == 1;
        } catch (ItemDecodeException unknown) {
            return false;
        } catch (RuntimeException broken) {
            SimpleEconomy.LOGGER.warn("Could not read the stack size of {}", item.itemId(), broken);
            return false;
        }
    }
}

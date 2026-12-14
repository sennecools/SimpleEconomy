package com.simpleeconomy.ui;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

public final class InventoryEvents {
    private InventoryEvents() {}

    public static void onClone(PlayerEvent.Clone event) {
        CompoundTag from = event.getOriginal().getPersistentData();
        CompoundTag to = event.getEntity().getPersistentData();
        if (from.contains(InventoryPort.MARKERS, Tag.TAG_LIST)) {
            to.put(InventoryPort.MARKERS, from.getList(InventoryPort.MARKERS, Tag.TAG_COMPOUND).copy());
        } else {
            to.remove(InventoryPort.MARKERS);
        }
    }
}

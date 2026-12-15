package com.simpleeconomy.ui;

//? if neoforge {
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
//?} else {
/*import com.simpleeconomy.SimpleEconomy;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import java.util.List;
*///?}
//? if fabric && >=1.21.11 {
/*import net.minecraft.resources.Identifier;
*///?} else if fabric {
/*import net.minecraft.resources.ResourceLocation;
*///?}

public final class InventoryEvents {
    //? if fabric && >=1.21.11 {
    /*private static final Identifier HANDOFFS_ID = Identifier.fromNamespaceAndPath(SimpleEconomy.MOD_ID, "handoffs");
    *///?} else if fabric {
    /*private static final ResourceLocation HANDOFFS_ID = ResourceLocation.fromNamespaceAndPath(SimpleEconomy.MOD_ID, "handoffs");
    *///?}
    //? if fabric {
    /*static final AttachmentType<ListTag> HANDOFFS = AttachmentRegistry.<ListTag>builder()
            .persistent(CompoundTag.CODEC.listOf().xmap(InventoryEvents::toListTag, InventoryEvents::toCompounds))
            .copyOnDeath()
            .buildAndRegister(HANDOFFS_ID);
    *///?}

    private InventoryEvents() {}

    //? if neoforge {
    public static void onClone(PlayerEvent.Clone event) {
        if (event.getOriginal() instanceof ServerPlayer from && event.getEntity() instanceof ServerPlayer to) {
            InventoryPort.of(to).replaceMarkers(InventoryPort.of(from));
        }
    }
    //?} else {
    /*// Loads this class so the handoff attachment is registered before any player data is read.
    public static void initialize() {}

    private static ListTag toListTag(List<CompoundTag> compounds) {
        ListTag list = new ListTag();
        list.addAll(compounds);
        return list;
    }

    private static List<CompoundTag> toCompounds(ListTag list) {
        return list.stream().map(CompoundTag.class::cast).toList();
    }
    *///?}
}

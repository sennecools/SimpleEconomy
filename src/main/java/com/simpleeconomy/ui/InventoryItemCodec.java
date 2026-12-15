package com.simpleeconomy.ui;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.simpleeconomy.inventory.ItemKey;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.world.item.ItemStack;

import java.util.Objects;

public final class InventoryItemCodec {
    private static final String UNKNOWN = "Unknown item";

    private InventoryItemCodec() {}

    public static ItemKey encode(ItemStack stack, HolderLookup.Provider registries) {
        Objects.requireNonNull(stack, "stack");
        Objects.requireNonNull(registries, "registries");
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("cannot encode an empty stack");
        }
        CompoundTag tag = (CompoundTag) ItemStack.CODEC
                .encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), stack.copyWithCount(1)).getOrThrow();
        return new ItemKey(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), tag.toString(), currentDataVersion());
    }

    public static ItemKey encodeTag(CompoundTag rawItemTag, int dataVersion) {
        CompoundTag tag = rawItemTag.copy();
        //? if >=1.21.5 {
        /*String itemId = tag.getStringOr("id", "");
        *///?} else {
        String itemId = tag.getString("id");
        //?}
        if (itemId.isEmpty()) {
            throw new IllegalArgumentException("item tag has no id: " + rawItemTag);
        }
        if (tag.get("count") instanceof NumericTag) {
            tag.putInt("count", 1);
        }
        if (tag.get("Count") instanceof NumericTag) {
            tag.putByte("Count", (byte) 1);
        }
        return new ItemKey(itemId, tag.toString(), dataVersion);
    }

    public static ItemStack decode(ItemKey key, HolderLookup.Provider registries, int count) throws ItemDecodeException {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(registries, "registries");
        if (count < 1) {
            throw new IllegalArgumentException("count must be positive: " + count);
        }
        CompoundTag tag;
        try {
            //? if >=1.21.5 {
            /*tag = TagParser.parseCompoundFully(key.snbt());
            *///?} else {
            tag = TagParser.parseTag(key.snbt());
            //?}
        } catch (CommandSyntaxException e) {
            throw new ItemDecodeException("invalid SNBT for " + key.itemId(), e);
        }
        int current = currentDataVersion();
        if (key.dataVersion() < current) {
            tag = (CompoundTag) DataFixers.getDataFixer()
                    .update(References.ITEM_STACK, new Dynamic<Tag>(NbtOps.INSTANCE, tag), key.dataVersion(), current).getValue();
        }
        DataResult<ItemStack> result = ItemStack.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), tag);
        if (result.error().isPresent()) {
            throw new ItemDecodeException("cannot decode " + key.itemId() + ": " + result.error().get().message());
        }
        ItemStack stack = result.getOrThrow();
        if (stack.isEmpty()) {
            throw new ItemDecodeException("decoded empty stack for " + key.itemId());
        }
        stack.setCount(count);
        return stack;
    }

    public static String displayName(ItemKey key, HolderLookup.Provider registries) {
        try {
            return decode(key, registries, 1).getHoverName().getString();
        } catch (ItemDecodeException e) {
            return UNKNOWN;
        }
    }

    static ItemKey canonical(ItemKey key, HolderLookup.Provider registries) {
        try {
            return encode(decode(key, registries, 1), registries);
        } catch (ItemDecodeException e) {
            return key;
        }
    }

    static int currentDataVersion() {
        //? if >=1.21.6 {
        /*return SharedConstants.getCurrentVersion().dataVersion().version();
        *///?} else {
        return SharedConstants.getCurrentVersion().getDataVersion().getVersion();
        //?}
    }
}

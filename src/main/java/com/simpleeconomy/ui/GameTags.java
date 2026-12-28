package com.simpleeconomy.ui;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.simpleeconomy.core.Money;
//? if >=1.21.9 {
/*import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.properties.PropertyMap;
*///?}
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ResolvableProfile;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

public final class GameTags {
    public static final String KEY = "simpleeconomy_game";

    private static final int VERSION = 1;
    private static final UUID PIG_ID = UUID.fromString("8b57078b-f1bd-45df-83c4-d88d16768fbe");
    private static final String PIG_SKIN = "ewogICJ0aW1lc3RhbXAiIDogMTc5ODQ1Njk4MzkzOCwKICAicHJvZmlsZUlkIiA6ICI4YjU3MDc4YmYxYmQ0NWRmODNjNGQ4OGQx"
            + "Njc2OGZiZSIsCiAgInByb2ZpbGVOYW1lIiA6ICJNSEZfUGlnIiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4"
            + "dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0"
            + "dXJlL2E1NjJhMzdiODcxZjk2NGJmYzNlMTMxMWVhNjcyYWFhMDM5ODRhNWRjNDcyMTU0YTM0ZGMyNWFmMTU3ZTM4MmIiCiAgICB9"
            + "CiAgfQp9";
    private static final String PIG_SIGNATURE = "JEvI1dQPbdGhLULL9eipKgXsd52Y2Cu4+m9fU9MI1WekabtXbkl1DbylvN4EUtzWnLfKa2r8HQw3tSkCf/K5JtdORkufhG8KSIWU"
            + "AdoaxMcj0a4f7OsobWoteaYb1zh1pkM8uKKli+N5PC2c1voXVJPAiG/0YxNn4EBkfuFqvVBa0mG5+CGMsVLVSi6drZX7wqqLdYU5"
            + "5XsirnulLLGy0Qu9GWh/DgmI98xQy05HZwh1MZZuQWPQ438AXoj2z2rcz/UEnT9HqVSksLqtlvdtLEDRwvNpG/P4+/3iBjJAlIrQ"
            + "ALr1chfwDCeerUgxtyeeruM0+FcNhKsZnJfbTtfymKWYda/uR/I8ZqH/dGo31/D4sIamgdYasqufOnRQDy+UEG1M74zs1lxKZHln"
            + "Sk6Di60yrEFRWT7O+pCncwFiw2w7FoFJXVu1uJBZh0qonJ2qxEo1pn506unl9G33Odsl2mvJjW7Ucah7MFWRboU0iEPeDGmkNioD"
            + "4cIU+B0KXgBGeJ3dtnc3fRJ7LF3DShOLIx2z8cdg1DXK6rI0NNnLHx9tXm65w9iY7pw9wDDQz4TbeACF+TtJLhkEaJA5ikyDSEmO"
            + "jDfM+TRf9QI1/MmBCmVaCw0AxBa6GOCk5aLkV2ZEnQz3sRwRBzozeU6HqjP5XIECkPWugZhaDCfSc9zTzQQ=";
    private static final ResolvableProfile PIG = pigProfile();

    private GameTags() {
    }

    static CompoundTag info(String game, Money money) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("v", VERSION);
        tag.putInt("decimals", money.currency().decimals());
        tag.putString("game", game);
        return tag;
    }

    static CompoundTag act(String act) {
        CompoundTag tag = new CompoundTag();
        tag.putString("act", act);
        return tag;
    }

    static ItemStack with(ItemStack stack, CompoundTag tag) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, root -> root.put(KEY, tag.copy()));
        return stack;
    }

    static CompoundTag read(ItemStack stack) {
        CompoundTag root = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        //? if >=1.21.5 {
        /*return root.getCompoundOrEmpty(KEY);
        *///?} else {
        return root.getCompound(KEY);
        //?}
    }

    static ItemStack glint(ItemStack stack) {
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    static ItemStack pigHead(Component title, List<Component> lore) {
        ItemStack stack = Icons.button(Items.PLAYER_HEAD, title, lore);
        stack.set(DataComponents.PROFILE, PIG);
        return stack;
    }

    private static ResolvableProfile pigProfile() {
        Property skin = new Property("textures", PIG_SKIN, PIG_SIGNATURE);
        //? if >=1.21.9 {
        /*return ResolvableProfile.createResolved(new GameProfile(PIG_ID, "MHF_Pig",
                new PropertyMap(ImmutableMultimap.of("textures", skin))));
        *///?} else {
        GameProfile profile = new GameProfile(PIG_ID, "MHF_Pig");
        profile.getProperties().put("textures", skin);
        return new ResolvableProfile(profile);
        //?}
    }

    /** Keeps an icon until something it is made from changes. */
    static final class Cache {
        private final Map<Integer, Entry> entries = new HashMap<>();

        ItemStack icon(int id, Object madeFrom, Supplier<ItemStack> maker) {
            Entry entry = entries.get(id);
            if (entry == null || !entry.madeFrom.equals(madeFrom)) {
                entry = new Entry(madeFrom, maker.get());
                entries.put(id, entry);
            }
            return entry.icon;
        }

        private record Entry(Object madeFrom, ItemStack icon) {
        }
    }
}

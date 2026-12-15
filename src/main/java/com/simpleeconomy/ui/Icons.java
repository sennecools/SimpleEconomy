package com.simpleeconomy.ui;

import com.mojang.authlib.GameProfile;
import com.simpleeconomy.SimpleEconomy;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.ItemLike;
//? if >=1.21.5 {
/*import net.minecraft.core.component.DataComponentType;
import net.minecraft.world.item.component.TooltipDisplay;
*///?} else {
import net.minecraft.util.Unit;
import net.minecraft.world.item.component.ItemAttributeModifiers;
//?}
//? if <1.21.9 {
import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.util.StringUtil;
import net.minecraft.world.level.block.entity.SkullBlockEntity;

import java.util.concurrent.CompletableFuture;
//?}

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class Icons {
    private static final Map<UUID, ResolvableProfile> SKINS = new ConcurrentHashMap<>();

    private Icons() {
    }

    public static ItemStack button(ItemLike item, Component name, List<Component> lore) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, Component.empty().withStyle(style -> style.withItalic(false)).append(name));
        stack.set(DataComponents.LORE, new ItemLore(lore.stream().<Component>map(line -> Component.empty()
                .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY)).append(line)).toList()));
        hideDetails(stack);
        return stack;
    }

    public static ItemStack head(UUID owner, String name, Component title, List<Component> lore) {
        ItemStack stack = button(Items.PLAYER_HEAD, title, lore);
        stack.set(DataComponents.PROFILE, profile(owner, name));
        return stack;
    }

    public static ItemStack filler() {
        ItemStack stack = new ItemStack(Items.GRAY_STAINED_GLASS_PANE);
        stack.set(DataComponents.CUSTOM_NAME, Component.empty());
        //? if >=1.21.5 {
        /*stack.set(DataComponents.TOOLTIP_DISPLAY, new TooltipDisplay(true, TooltipDisplay.DEFAULT.hiddenComponents()));
        *///?} else {
        stack.set(DataComponents.HIDE_TOOLTIP, Unit.INSTANCE);
        //?}
        return stack;
    }

    private static void hideDetails(ItemStack stack) {
        //? if >=1.21.5 {
        /*// PROFILE is hidden up front because head() sets it after the button is built.
        TooltipDisplay display = TooltipDisplay.DEFAULT.withHidden(DataComponents.PROFILE, true);
        for (DataComponentType<?> type : stack.getComponents().keySet()) {
            if (type != DataComponents.LORE) {
                display = display.withHidden(type, true);
            }
        }
        stack.set(DataComponents.TOOLTIP_DISPLAY, display);
        *///?} else {
        stack.set(DataComponents.HIDE_ADDITIONAL_TOOLTIP, Unit.INSTANCE);
        stack.set(DataComponents.ATTRIBUTE_MODIFIERS,
                stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY).withTooltip(false));
        //?}
    }

    private static ResolvableProfile profile(UUID owner, String name) {
        ResolvableProfile cached = SKINS.get(owner);
        if (cached != null) {
            return cached;
        }
        MinecraftServer server = SimpleEconomy.server();
        ServerPlayer online = server == null ? null : server.getPlayerList().getPlayer(owner);
        Optional<GameProfile> skin = Optional.ofNullable(online).map(ServerPlayer::getGameProfile).filter(Icons::hasSkin);
        //? if >=1.21.9 {
        /*if (skin.isEmpty()) {
            // Id only: since 1.21.9 the client resolves name and skin itself.
            return ResolvableProfile.createUnresolved(owner);
        }
        ResolvableProfile profile = ResolvableProfile.createResolved(skin.get());
        *///?} else {
        if (skin.isEmpty()) {
            CompletableFuture<Optional<GameProfile>> lookup = SkullBlockEntity.fetchGameProfile(owner);
            if (!lookup.isDone() || lookup.isCompletedExceptionally()) {
                // Unresolved (id only): the client loads the skin itself while the server lookup runs.
                return new ResolvableProfile(Optional.empty(), Optional.of(owner), new PropertyMap());
            }
            skin = lookup.join().filter(Icons::hasSkin);
        }
        if (skin.isEmpty()) {
            return new ResolvableProfile(new GameProfile(owner, StringUtil.isValidPlayerName(name) ? name : ""));
        }
        ResolvableProfile profile = new ResolvableProfile(skin.get());
        //?}
        SKINS.put(owner, profile);
        return profile;
    }

    private static boolean hasSkin(GameProfile profile) {
        //? if >=1.21.9 {
        /*return profile.properties().containsKey("textures");
        *///?} else {
        return profile.getProperties().containsKey("textures");
        //?}
    }
}

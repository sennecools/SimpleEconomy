package com.simpleeconomy.ui;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.StringUtil;
import net.minecraft.util.Unit;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
        stack.set(DataComponents.HIDE_ADDITIONAL_TOOLTIP, Unit.INSTANCE);
        stack.set(DataComponents.ATTRIBUTE_MODIFIERS,
                stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY).withTooltip(false));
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
        stack.set(DataComponents.HIDE_TOOLTIP, Unit.INSTANCE);
        return stack;
    }

    private static ResolvableProfile profile(UUID owner, String name) {
        ResolvableProfile cached = SKINS.get(owner);
        if (cached != null) {
            return cached;
        }
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        ServerPlayer online = server == null ? null : server.getPlayerList().getPlayer(owner);
        Optional<GameProfile> skin = Optional.ofNullable(online).map(ServerPlayer::getGameProfile).filter(Icons::hasSkin);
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
        SKINS.put(owner, profile);
        return profile;
    }

    private static boolean hasSkin(GameProfile profile) {
        return profile.getProperties().containsKey("textures");
    }
}

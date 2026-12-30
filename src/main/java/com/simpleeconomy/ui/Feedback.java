package com.simpleeconomy.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;

/** Chat, action bar and sound feedback; main thread only. */
public final class Feedback {
    private Feedback() {
    }

    public static void success(ServerPlayer p, Component msg) {
        p.sendSystemMessage(Component.empty().withStyle(ChatFormatting.GREEN).append(msg));
        chime(p);
    }

    public static void error(ServerPlayer p, Component msg) {
        p.sendSystemMessage(Component.empty().withStyle(ChatFormatting.RED).append(msg));
        play(p, SoundEvents.VILLAGER_NO, 0.5f, 1.0f);
    }

    public static void info(ServerPlayer p, Component msg) {
        p.sendSystemMessage(msg);
        play(p, SoundEvents.NOTE_BLOCK_CHIME.value(), 0.4f, 1.5f);
    }

    public static void actionBar(ServerPlayer p, Component msg) {
        p.displayClientMessage(msg, true);
    }

    public static void click(ServerPlayer p) {
        play(p, SoundEvents.UI_BUTTON_CLICK.value(), 0.3f, 1.0f);
    }

    /** The hover text of a chat line and, when a command is given, what a click runs. */
    public static Style tip(Style style, Component hover, String command) {
        //? if >=1.21.5 {
        /*Style tipped = style.withHoverEvent(new HoverEvent.ShowText(hover));
        return command == null ? tipped : tipped.withClickEvent(new ClickEvent.RunCommand(command));
        *///?} else {
        Style tipped = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover));
        return command == null ? tipped : tipped.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
        //?}
    }

    /** The sound of {@link #success} for news that is shown without a chat line. */
    public static void chime(ServerPlayer p) {
        play(p, SoundEvents.EXPERIENCE_ORB_PICKUP, 0.5f, 1.2f);
    }

    public static Component button(String label, String command, String hover, ChatFormatting color) {
        return Component.literal(label).withStyle(style -> style
                .withColor(color)
                .withBold(true)
                //? if >=1.21.5 {
                /*.withClickEvent(new ClickEvent.RunCommand(command))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(hover))));
                *///?} else {
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
                //?}
    }

    static void play(ServerPlayer p, SoundEvent sound, float volume, float pitch) {
        // playNotifySound no longer exists in 1.21.11.
        p.connection.send(new ClientboundSoundPacket(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound),
                SoundSource.PLAYERS, p.getX(), p.getY(), p.getZ(), volume, pitch, p.getRandom().nextLong()));
    }
}

package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

final class ShopConfirmScreen extends ShopView {
    private final UUID requestId = UUID.randomUUID();
    private final String heading;
    private final Function<EconomyRuntime, ItemStack> subject;
    private final Consumer<ShopConfirmScreen> onConfirm;
    private final Runnable onCancel;

    ShopConfirmScreen(ServerPlayer player, String heading, Function<EconomyRuntime, ItemStack> subject,
                      Consumer<ShopConfirmScreen> onConfirm, Runnable onCancel) {
        super(player);
        this.heading = heading;
        this.subject = subject;
        this.onConfirm = onConfirm;
        this.onCancel = onCancel;
    }

    UUID requestId() {
        return requestId;
    }

    @Override
    public Component title() {
        return ShopUi.text(heading);
    }

    @Override
    public int rows() {
        return 3;
    }

    @Override
    void render(EconomyRuntime runtime) {
        set(13, subject.apply(runtime));
        if (pending()) {
            set(11, ShopUi.button(Items.CLOCK, ShopUi.text("Processing...", ChatFormatting.YELLOW)));
        } else {
            button(11, ShopUi.button(Items.LIME_CONCRETE, ShopUi.text("Confirm", ChatFormatting.GREEN)),
                    click -> onConfirm.accept(this));
        }
        button(15, ShopUi.button(Items.RED_CONCRETE, ShopUi.text("Cancel", ChatFormatting.RED)), click -> onCancel.run());
    }
}

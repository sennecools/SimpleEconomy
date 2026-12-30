package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

class ShopConfirmScreen extends ShopView {
    private final UUID requestId = UUID.randomUUID();
    private final String heading;
    private final Optional<String> transaction;
    private final Function<EconomyRuntime, ItemStack> subject;
    private final Consumer<ShopConfirmScreen> onConfirm;
    private final Runnable onCancel;

    ShopConfirmScreen(ServerPlayer player, String heading, Function<EconomyRuntime, ItemStack> subject,
                      Consumer<ShopConfirmScreen> onConfirm, Runnable onCancel) {
        this(player, heading, Optional.of(transaction(heading)), subject, onConfirm, onCancel);
    }

    private ShopConfirmScreen(ServerPlayer player, String heading, Optional<String> transaction,
                              Function<EconomyRuntime, ItemStack> subject, Consumer<ShopConfirmScreen> onConfirm,
                              Runnable onCancel) {
        super(player);
        this.heading = heading;
        this.transaction = transaction;
        this.subject = subject;
        this.onConfirm = onConfirm;
        this.onCancel = onCancel;
    }

    static ShopConfirmScreen admin(ServerPlayer player, String heading, Function<EconomyRuntime, ItemStack> subject,
                                   Consumer<ShopConfirmScreen> onConfirm, Runnable onCancel) {
        return new ShopConfirmScreen(player, heading, Optional.empty(), subject, onConfirm, onCancel);
    }

    private static String transaction(String heading) {
        return switch (heading) {
            case "Confirm purchase" -> "buy";
            case "Confirm sale" -> "sell";
            case "Buy a slot?" -> "buy a slot";
            case "Feature listing?" -> "feature listing";
            case "Cancel buy order?" -> "cancel buy order";
            case "Remove listing?" -> "remove listing";
            case RequestConfirmScreen.TITLE -> "accept";
            default -> throw new IllegalArgumentException("No transaction for: " + heading);
        };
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
        } else if (transaction.isPresent()) {
            transactionButton(11, transaction.get(), List.of(), () -> onConfirm.accept(this));
        } else {
            button(11, ShopUi.button(Items.LIME_CONCRETE, ShopUi.text("Confirm", ChatFormatting.GREEN)),
                    click -> onConfirm.accept(this));
        }
        button(15, ShopUi.button(Items.RED_CONCRETE, ShopUi.text("Cancel", ChatFormatting.RED)), click -> onCancel.run());
    }
}

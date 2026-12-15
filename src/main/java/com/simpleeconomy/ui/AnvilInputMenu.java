package com.simpleeconomy.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerSetDataPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.StringUtil;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

/** Text prompt on a vanilla anvil screen; never costs experience and never hands out an item. */
public final class AnvilInputMenu {
    private AnvilInputMenu() {
    }

    public static void open(ServerPlayer player, Component title, String initialText,
                            Function<String, Optional<Component>> validator,
                            Consumer<String> onSubmit, Runnable onCancel) {
        if (player.hasDisconnected()) {
            return;
        }
        String filtered = StringUtil.filterText(initialText);
        String initial = filtered.substring(0, Math.min(filtered.length(), AnvilMenu.MAX_NAME_LENGTH));
        ServerMenu.present(player, title,
                (id, inventory, viewer) -> new Prompt(id, inventory, initial, validator, onSubmit, onCancel));
    }

    private static final class Prompt extends AnvilMenu {
        private final ServerPlayer owner;
        private final Function<String, Optional<Component>> validator;
        private final Consumer<String> onSubmit;
        private final Runnable onCancel;
        private String text;
        private boolean done;

        private Prompt(int containerId, Inventory inventory, String initial,
                       Function<String, Optional<Component>> validator, Consumer<String> onSubmit, Runnable onCancel) {
            super(containerId, inventory);
            this.owner = (ServerPlayer) inventory.player;
            this.validator = validator;
            this.onSubmit = onSubmit;
            this.onCancel = onCancel;
            this.text = initial;
            getSlot(INPUT_SLOT).set(input());
        }

        // Replaces vanilla's createResult trigger: NeoForge makes that method final on 1.21.11.
        @Override
        public void slotsChanged(Container container) {
            refreshResult();
            broadcastChanges();
        }

        private void refreshResult() {
            ItemStack result = validator.apply(text)
                    .map(error -> Icons.button(Items.BARRIER, error, List.of()))
                    .orElseGet(() -> Icons.button(Items.PAPER, Component.literal(text),
                            List.of(Component.literal("Click to confirm").withStyle(ChatFormatting.GREEN))));
            resultSlots.setItem(0, result);
        }

        @Override
        public boolean setItemName(String name) {
            String filtered = StringUtil.filterText(name);
            if (filtered.length() > MAX_NAME_LENGTH) {
                return false;
            }
            boolean changed = !filtered.equals(text);
            text = filtered;
            refreshResult();
            // The client predicts its own result and cost, so both are resent even when unchanged here.
            owner.connection.send(new ClientboundContainerSetSlotPacket(
                    containerId, incrementStateId(), RESULT_SLOT, getSlot(RESULT_SLOT).getItem().copy()));
            owner.connection.send(new ClientboundContainerSetDataPacket(containerId, 0, 0));
            return changed;
        }

        @Override
        public void clicked(int slotId, int button, ClickType clickType, Player clicker) {
            if (clickType == ClickType.SWAP && button == Inventory.SLOT_OFFHAND) {
                ServerMenu.resendOffhand(owner);
            }
            // Resending the input with the typed name keeps the client's text box from resetting.
            getSlot(INPUT_SLOT).set(input());
            // A click predicted against a stale cost may have taken levels on the client only.
            owner.setExperienceLevels(owner.experienceLevel);
            sendAllDataToRemote();
            boolean confirms = clickType == ClickType.PICKUP && (button == 0 || button == 1);
            if (done || slotId != RESULT_SLOT || !confirms) {
                return;
            }
            Optional<Component> error = validator.apply(text);
            if (error.isPresent()) {
                Feedback.error(owner, error.get());
                return;
            }
            done = true;
            Feedback.click(owner);
            onSubmit.accept(text);
            if (owner.containerMenu == this) {
                owner.closeContainer();
            }
            if (owner.containerMenu == owner.inventoryMenu) {
                owner.inventoryMenu.sendAllDataToRemote();
            }
        }

        @Override
        public ItemStack quickMoveStack(Player clicker, int index) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
            return false;
        }

        @Override
        public boolean canDragTo(Slot slot) {
            return false;
        }

        @Override
        public boolean stillValid(Player viewer) {
            return viewer == owner && owner.isAlive() && !owner.hasDisconnected();
        }

        @Override
        public void removed(Player viewer) {
            super.removed(viewer);
            if (done) {
                return;
            }
            done = true;
            // Deferred: a menu opened during removal is discarded, and another menu may be about to replace this one.
            MinecraftServer server = owner.level().getServer();
            TickTask cancel = new TickTask(server.getTickCount(), () -> {
                if (!owner.hasDisconnected() && owner.isAlive() && owner.containerMenu == owner.inventoryMenu) {
                    onCancel.run();
                }
            });
            //? if >=1.21.2 {
            /*server.schedule(cancel);
            *///?} else {
            server.tell(cancel);
            //?}
        }

        private ItemStack input() {
            ItemStack stack = new ItemStack(Items.PAPER);
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(text));
            return stack;
        }
    }
}

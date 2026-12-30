package com.simpleeconomy.ui;

import net.minecraft.network.chat.Component;
//? if >=1.21.2 {
/*import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
*///?} else {
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
//?}
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuConstructor;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

public final class ServerMenu extends ChestMenu {
    private final ServerPlayer player;
    private final Component title;
    private final List<DisplaySlot> display;
    private MenuView view;
    private Map<Integer, Consumer<MenuClick>> handlers = Map.of();
    private Map<Integer, Consumer<MenuClick>> shiftHandlers = Map.of();
    private boolean released;

    private ServerMenu(int containerId, Inventory inventory, int rows, Component title, MenuView view) {
        super(type(rows), containerId, inventory, new EmptyContainer(rows * 9), rows);
        this.player = (ServerPlayer) inventory.player;
        this.title = title;
        this.display = DisplaySlot.replace(slots, rows * 9);
        this.view = view;
        render();
    }

    public static void open(ServerPlayer player, MenuView view) {
        if (player.hasDisconnected()) {
            return;
        }
        int rows = view.rows();
        Component title = view.title();
        if (player.containerMenu instanceof ServerMenu menu) {
            if (menu.getRowCount() == rows && menu.title.equals(title) && menu.mayShow(view)) {
                menu.show(view);
                return;
            }
            if (menu.view == view) {
                menu.released = true;
            }
        }
        present(player, title, (id, inventory, viewer) -> new ServerMenu(id, inventory, rows, title, view));
    }

    public static void redraw(ServerPlayer player) {
        if (player.containerMenu instanceof ServerMenu menu) {
            open(player, menu.view);
        }
    }

    public MenuView view() {
        return view;
    }

    static void present(ServerPlayer player, Component title, MenuConstructor constructor) {
        player.openMenu(new MenuProvider() {
            @Override
            public Component getDisplayName() {
                return title;
            }

            @Override
            public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player viewer) {
                return constructor.createMenu(containerId, inventory, viewer);
            }

            // Replacing the screen without a close packet keeps the client's cursor where it is.
            //? if neoforge {
            @Override
            public boolean shouldTriggerClientSideContainerClosingOnOpen() {
                return false;
            }
            //?} else {
            /*@Override
            public boolean shouldCloseCurrentScreen() {
                return false;
            }
            *///?}
        });
    }

    // The offhand is not a slot of these menus, so vanilla's resync never corrects a predicted F swap.
    static void resendOffhand(ServerPlayer player) {
        ItemStack offhand = player.getInventory().getItem(Inventory.SLOT_OFFHAND).copy();
        //? if >=1.21.2 {
        /*player.connection.send(new ClientboundSetPlayerInventoryPacket(Inventory.SLOT_OFFHAND, offhand));
        *///?} else {
        player.connection.send(new ClientboundContainerSetSlotPacket(-2, 0, Inventory.SLOT_OFFHAND, offhand));
        //?}
    }

    @Override
    public void clicked(int slotId, int button, ClickType clickType, Player clicker) {
        if (clickType == ClickType.SWAP && button == Inventory.SLOT_OFFHAND) {
            resendOffhand(player);
        }
        ClickKind kind = kind(button, clickType);
        Optional<Consumer<MenuClick>> handler = handler(slotId, kind);
        handler.ifPresent(action -> action.accept(new MenuClick(player, slotId, kind)));
        if (player.containerMenu == player.inventoryMenu) {
            player.inventoryMenu.sendAllDataToRemote();
        } else if (player.containerMenu == this && (handler.isEmpty() || kind == ClickKind.SHIFT_LEFT)) {
            // The client already moved the icon to the cursor or the inventory on its side.
            sendAllDataToRemote();
        }
    }

    private Optional<Consumer<MenuClick>> handler(int slotId, ClickKind kind) {
        if (kind == null || slotId < 0 || slotId >= slots.size()) {
            return Optional.empty();
        }
        boolean shift = kind == ClickKind.SHIFT_LEFT;
        if (slotId >= getRowCount() * 9) {
            return shift ? Optional.empty() : Optional.of(view::clickPlayerInventory);
        }
        return Optional.ofNullable((shift ? shiftHandlers : handlers).get(slotId));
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
        return viewer == player && player.isAlive() && !player.hasDisconnected();
    }

    @Override
    public void removed(Player viewer) {
        super.removed(viewer);
        if (!released) {
            released = true;
            view.closed(player);
        }
    }

    // Clicks still under way carry the old menu id, so they must not reach a confirmation with other terms.
    private boolean mayShow(MenuView next) {
        return next == view || !(view instanceof ShopConfirmScreen || view instanceof TradeConfirmScreen
                || view instanceof CoinflipConfirmScreen);
    }

    private void show(MenuView next) {
        MenuView previous = view;
        view = next;
        if (previous != next) {
            previous.closed(player);
        }
        render();
        broadcastChanges();
    }

    private void render() {
        Canvas canvas = new Canvas(player, display.size());
        view.draw(canvas);
        for (int slot = 0; slot < canvas.items.length; slot++) {
            display.get(slot).show(canvas.items[slot]);
        }
        handlers = Map.copyOf(canvas.handlers);
        shiftHandlers = Map.copyOf(canvas.shiftHandlers);
    }

    private static ClickKind kind(int button, ClickType clickType) {
        return switch (clickType) {
            case PICKUP -> button == 0 ? ClickKind.LEFT : button == 1 ? ClickKind.RIGHT : null;
            case QUICK_MOVE -> button == 0 ? ClickKind.SHIFT_LEFT : null;
            default -> null;
        };
    }

    private static MenuType<?> type(int rows) {
        return switch (rows) {
            case 1 -> MenuType.GENERIC_9x1;
            case 2 -> MenuType.GENERIC_9x2;
            case 3 -> MenuType.GENERIC_9x3;
            case 4 -> MenuType.GENERIC_9x4;
            case 5 -> MenuType.GENERIC_9x5;
            case 6 -> MenuType.GENERIC_9x6;
            default -> throw new IllegalArgumentException("rows must be 1..6: " + rows);
        };
    }

    private static final class Canvas implements MenuCanvas {
        private final ServerPlayer viewer;
        private final ItemStack[] items;
        private final Map<Integer, Consumer<MenuClick>> handlers = new HashMap<>();
        private final Map<Integer, Consumer<MenuClick>> shiftHandlers = new HashMap<>();

        private Canvas(ServerPlayer viewer, int size) {
            this.viewer = viewer;
            this.items = new ItemStack[size];
            Arrays.fill(items, ItemStack.EMPTY);
        }

        @Override
        public void set(int slot, ItemStack icon, Consumer<MenuClick> onClick) {
            set(slot, icon);
            handlers.put(slot, Objects.requireNonNull(onClick));
        }

        @Override
        public void set(int slot, ItemStack icon, Consumer<MenuClick> onClick, Consumer<MenuClick> onShiftClick) {
            set(slot, icon, onClick);
            shiftHandlers.put(slot, Objects.requireNonNull(onShiftClick));
        }

        @Override
        public void set(int slot, ItemStack icon) {
            items[Objects.checkIndex(slot, items.length)] = icon.copy();
            handlers.remove(slot);
            shiftHandlers.remove(slot);
        }

        @Override
        public void fill(ItemStack filler) {
            for (int slot = 0; slot < items.length; slot++) {
                if (items[slot].isEmpty()) {
                    items[slot] = filler.copy();
                }
            }
        }

        @Override
        public ServerPlayer viewer() {
            return viewer;
        }
    }
}

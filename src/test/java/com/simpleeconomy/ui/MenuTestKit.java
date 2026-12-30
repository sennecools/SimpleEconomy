package com.simpleeconomy.ui;

import com.mojang.authlib.GameProfile;
import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.RandomSource;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
//? if >=1.21.5 {
/*import net.minecraft.world.entity.EntityEquipment;
*///?}
//? if neoforge {
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.handler.DefaultPermissionHandler;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
//?} else {
/*import net.fabricmc.fabric.api.attachment.v1.AttachmentType;

import java.util.IdentityHashMap;
*///?}
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Queue;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MenuTestKit {
    private MenuTestKit() {
    }

    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    static void assertStack(Item item, int count, ItemStack actual) {
        assertTrue(actual.is(item), "expected " + item + " but got " + actual);
        assertEquals(count, actual.getCount());
    }

    static void assertGivesNothing(String action, ItemStack stack) {
        assertTrue(stack.isEmpty(), action + " gave " + stack);
    }

    static boolean merge(AbstractContainerMenu menu, ItemStack stack, int end) {
        return new Merger(menu).merge(stack, end);
    }

    // An economy without storage: enough for views that only check that one is running.
    static void startEconomy() throws ReflectiveOperationException {
        //? if neoforge {
        Unsafe unsafe = unsafe();
        long handle = unsafe.objectFieldOffset(Permissions.Node.class.getDeclaredField("handle"));
        PermissionNode<?> shop = (PermissionNode<?>) unsafe.getObject(Permissions.SHOP, handle);
        PermissionNode<?> games = (PermissionNode<?>) unsafe.getObject(Permissions.GAMES, handle);
        // Loads the class first: its initializer clears the handler.
        PermissionAPI.getActivePermissionHandler();
        putStatic(PermissionAPI.class, "activeHandler", new DefaultPermissionHandler(List.of(shop, games)));
        //?}
        putStatic(EconomyRuntime.class, "current", allocate(EconomyRuntime.class));
    }

    static void stopEconomy() throws ReflectiveOperationException {
        putStatic(EconomyRuntime.class, "current", null);
        //? if neoforge {
        putStatic(PermissionAPI.class, "activeHandler", null);
        //?}
    }

    private static final class Merger extends AbstractContainerMenu {
        private Merger(AbstractContainerMenu menu) {
            super(null, 1);
            slots.addAll(menu.slots);
        }

        private boolean merge(ItemStack stack, int end) {
            return moveItemStackTo(stack, 0, end, false);
        }

        @Override
        public ItemStack quickMoveStack(Player viewer, int index) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean stillValid(Player viewer) {
            return true;
        }
    }

    // Allocated without its constructor, which needs a running server.
    static final class TestPlayer extends ServerPlayer {
        Inventory inventory;
        boolean dead;
        boolean gone;
        List<Component> messages;
        List<Component> actionBar;
        Runnable onRegistryAccess;
        private RegistryAccess registries;
        private int lastContainerId;
        private Queue<Runnable> serverTasks;
        //? if fabric {
        /*private Map<AttachmentType<?>, Object> attachments;
        *///?}

        private TestPlayer(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation information) {
            super(server, level, profile, information);
        }

        static TestPlayer create() throws ReflectiveOperationException {
            TestPlayer player = allocate(TestPlayer.class);
            //? if >=1.21.5 {
            /*player.inventory = new Inventory(player, new EntityEquipment());
            *///?} else {
            player.inventory = new Inventory(player);
            //?}
            player.serverTasks = new ArrayDeque<>();
            //? if fabric {
            /*player.attachments = new IdentityHashMap<>();
            *///?}
            player.onRegistryAccess = () -> { };
            player.registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            player.messages = new ArrayList<>();
            player.actionBar = new ArrayList<>();
            DedicatedServer server = allocate(DedicatedServer.class);
            put(server, BlockableEventLoop.class, "pendingRunnables", player.serverTasks);
            put(server, MinecraftServer.class, "serverThread", Thread.currentThread());
            PlayerList players = allocate(DedicatedPlayerList.class);
            Map<UUID, ServerPlayer> online = new HashMap<>();
            online.put(player.getUUID(), player);
            put(players, PlayerList.class, "playersByUUID", online);
            put(server, MinecraftServer.class, "playerList", players);
            ServerLevel level = allocate(ServerLevel.class);
            put(level, ServerLevel.class, "server", server);
            put(player, Entity.class, "level", level);
            //? if <1.21.6 {
            put(player, ServerPlayer.class, "server", server);
            //?}
            put(player, Entity.class, "position", Vec3.ZERO);
            put(player, Entity.class, "random", RandomSource.create(1));
            put(player, Player.class, "inventoryMenu", new InventoryMenu(player.inventory, true, player));
            player.connection = allocate(SilentConnection.class);
            player.containerMenu = player.inventoryMenu;
            return player;
        }

        List<ItemStack> contents() {
            List<ItemStack> stacks = new ArrayList<>();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                stacks.add(inventory.getItem(slot).copy());
            }
            return stacks;
        }

        void assertContents(List<ItemStack> expected, String after) {
            List<ItemStack> actual = contents();
            for (int slot = 0; slot < expected.size(); slot++) {
                assertTrue(ItemStack.matches(expected.get(slot), actual.get(slot)),
                        "inventory slot " + slot + " after " + after + ": " + actual.get(slot));
            }
        }

        void runServerTasks() {
            for (Runnable task; (task = serverTasks.poll()) != null; ) {
                task.run();
            }
        }

        @Override
        public OptionalInt openMenu(MenuProvider provider) {
            closeContainer();
            containerMenu = provider.createMenu(++lastContainerId, inventory, this);
            return OptionalInt.of(lastContainerId);
        }

        @Override
        public void closeContainer() {
            if (containerMenu != inventoryMenu) {
                containerMenu.removed(this);
                containerMenu = inventoryMenu;
            }
        }

        @Override
        public void sendSystemMessage(Component message) {
            messages.add(message);
        }

        @Override
        public void displayClientMessage(Component message, boolean overlay) {
            (overlay ? actionBar : messages).add(message);
        }

        @Override
        public RegistryAccess registryAccess() {
            onRegistryAccess.run();
            return registries;
        }

        //? if fabric {
        /*// Fabric API adds these to Entity with a mixin, and unit tests run without mixins.
        @Override
        @SuppressWarnings("unchecked")
        public <A> A getAttached(AttachmentType<A> type) {
            return (A) attachments.get(type);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <A> A setAttached(AttachmentType<A> type, A value) {
            return (A) (value == null ? attachments.remove(type) : attachments.put(type, value));
        }
        *///?}

        @Override
        public String getScoreboardName() {
            return "TestPlayer";
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }

        @Override
        public boolean isAlive() {
            return !dead;
        }

        @Override
        public boolean hasDisconnected() {
            return gone;
        }

        // Entity compares and hashes by an id that this instance does not have.
        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }

        @Override
        public String toString() {
            return "TestPlayer";
        }
    }

    private static final class SilentConnection extends ServerGamePacketListenerImpl {
        private SilentConnection(MinecraftServer server, Connection connection, ServerPlayer player, CommonListenerCookie cookie) {
            super(server, connection, player, cookie);
        }

        @Override
        public void send(Packet<?> packet) {
        }
    }

    private static Unsafe unsafe() throws ReflectiveOperationException {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (Unsafe) field.get(null);
    }

    private static <T> T allocate(Class<T> type) throws ReflectiveOperationException {
        return type.cast(unsafe().allocateInstance(type));
    }

    private static void put(Object target, Class<?> owner, String field, Object value) throws ReflectiveOperationException {
        Unsafe unsafe = unsafe();
        unsafe.putObject(target, unsafe.objectFieldOffset(owner.getDeclaredField(field)), value);
    }

    private static void putStatic(Class<?> owner, String field, Object value) throws ReflectiveOperationException {
        Unsafe unsafe = unsafe();
        Field target = owner.getDeclaredField(field);
        unsafe.putObjectVolatile(unsafe.staticFieldBase(target), unsafe.staticFieldOffset(target), value);
    }
}

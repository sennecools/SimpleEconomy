package com.simpleeconomy.ui;

import com.simpleeconomy.inventory.DurableFile;
import com.simpleeconomy.inventory.HandoffDirection;
import com.simpleeconomy.inventory.HandoffMarker;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.inventory.ItemLine;
import com.simpleeconomy.inventory.PersistException;
import com.simpleeconomy.inventory.PlayerInventoryPort;
import com.simpleeconomy.inventory.TakeRequest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class InventoryPort implements PlayerInventoryPort {
    static final String MARKERS = "simpleeconomy:handoffs";
    private static final Logger LOG = LoggerFactory.getLogger(InventoryPort.class);

    private final ServerPlayer player;

    private InventoryPort(ServerPlayer player) {
        this.player = player;
    }

    public static InventoryPort of(ServerPlayer player) {
        return new InventoryPort(Objects.requireNonNull(player, "player"));
    }

    @Override
    public UUID playerId() {
        return player.getUUID();
    }

    @Override
    public boolean isOnline() {
        return !player.hasDisconnected() && player.server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    @Override
    public long count(ItemKey item) {
        requireMainThread();
        ItemKey want = InventoryItemCodec.canonical(item, player.registryAccess());
        long total = 0;
        for (ItemStack stack : slots()) {
            if (matches(stack, want)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    @Override
    public boolean takeAndPersist(UUID handoffId, List<TakeRequest> requests) throws PersistException {
        requireMainThread();
        if (!player.isAlive()) {
            return false;
        }
        Snapshot snapshot = snapshot();
        boolean taken;
        try {
            taken = take(handoffId, requests, snapshot);
        } catch (RuntimeException e) {
            snapshot.restore();
            throw e;
        }
        if (taken) {
            persistOrRestore(snapshot);
        }
        return taken;
    }

    private boolean take(UUID handoffId, List<TakeRequest> requests, Snapshot snapshot) {
        NonNullList<ItemStack> slots = slots();
        List<ItemLine> taken = new ArrayList<>();
        for (TakeRequest request : requests) {
            ItemKey want = InventoryItemCodec.canonical(request.item(), player.registryAccess());
            long left = request.quantity();
            for (int slot : slotOrder(request.preferredSlot().orElse(-1))) {
                ItemStack stack = slots.get(slot);
                if (left == 0) {
                    break;
                }
                if (matches(stack, want)) {
                    int n = (int) Math.min(left, stack.getCount());
                    stack.shrink(n);
                    if (stack.isEmpty()) {
                        slots.set(slot, ItemStack.EMPTY);
                    }
                    left -= n;
                }
            }
            if (left > 0) {
                snapshot.restore();
                return false;
            }
            taken.add(new ItemLine(request.item(), request.quantity()));
        }
        addMarker(new HandoffMarker(handoffId, HandoffDirection.FROM_PLAYER, taken));
        return true;
    }

    @Override
    public List<Long> giveAndPersist(UUID handoffId, List<ItemLine> lines) throws PersistException {
        requireMainThread();
        if (!player.isAlive()) {
            return lines.stream().map(line -> 0L).toList();
        }
        Snapshot snapshot = snapshot();
        List<Long> applied;
        try {
            applied = give(handoffId, lines);
        } catch (RuntimeException e) {
            snapshot.restore();
            throw e;
        }
        if (applied.stream().anyMatch(a -> a > 0)) {
            persistOrRestore(snapshot);
        }
        return applied;
    }

    private List<Long> give(UUID handoffId, List<ItemLine> lines) {
        NonNullList<ItemStack> slots = slots();
        List<Long> applied = new ArrayList<>();
        Map<ItemKey, Long> given = new LinkedHashMap<>();
        for (ItemLine line : lines) {
            ItemStack template;
            try {
                template = InventoryItemCodec.decode(line.item(), player.registryAccess(), 1);
            } catch (ItemDecodeException e) {
                LOG.warn("Keeping undecodable item {} in the inbox of {}: {}", line.item().itemId(), player.getGameProfile().getName(), e.getMessage());
                applied.add(0L);
                continue;
            }
            int max = template.getMaxStackSize();
            long left = line.quantity();
            for (int slot = 0; slot < slots.size() && left > 0; slot++) {
                ItemStack stack = slots.get(slot);
                if (!stack.isEmpty() && stack.getCount() < max && ItemStack.isSameItemSameComponents(stack, template)) {
                    int n = (int) Math.min(left, max - stack.getCount());
                    stack.grow(n);
                    left -= n;
                }
            }
            for (int slot = 0; slot < slots.size() && left > 0; slot++) {
                if (slots.get(slot).isEmpty()) {
                    int n = (int) Math.min(left, max);
                    slots.set(slot, template.copyWithCount(n));
                    left -= n;
                }
            }
            long a = line.quantity() - left;
            applied.add(a);
            if (a > 0) {
                given.merge(line.item(), a, Math::addExact);
            }
        }
        if (given.isEmpty()) {
            return List.copyOf(applied);
        }
        addMarker(new HandoffMarker(handoffId, HandoffDirection.TO_PLAYER,
                given.entrySet().stream().map(e -> new ItemLine(e.getKey(), e.getValue())).toList()));
        return List.copyOf(applied);
    }

    @Override
    public List<HandoffMarker> markers() {
        requireMainThread();
        List<HandoffMarker> markers = new ArrayList<>();
        for (Tag element : markerList()) {
            try {
                markers.add(readMarker((CompoundTag) element));
            } catch (RuntimeException e) {
                LOG.error("Ignoring malformed handoff marker {} of {}", element, player.getGameProfile().getName(), e);
            }
        }
        return List.copyOf(markers);
    }

    @Override
    public void clearMarker(UUID handoffId) {
        requireMainThread();
        CompoundTag data = player.getPersistentData();
        ListTag list = markerList();
        list.removeIf(tag -> tag instanceof CompoundTag marker && marker.hasUUID("id") && marker.getUUID("id").equals(handoffId));
        if (list.isEmpty()) {
            data.remove(MARKERS);
        } else {
            data.put(MARKERS, list);
        }
    }

    private NonNullList<ItemStack> slots() {
        return player.getInventory().items;
    }

    private List<Integer> slotOrder(int preferred) {
        List<Integer> order = new ArrayList<>();
        int size = slots().size();
        if (preferred >= 0 && preferred < size) {
            order.add(preferred);
        }
        for (int slot = 0; slot < size; slot++) {
            if (slot != preferred) {
                order.add(slot);
            }
        }
        return order;
    }

    private boolean matches(ItemStack stack, ItemKey want) {
        return !stack.isEmpty()
                && BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(want.itemId())
                && InventoryItemCodec.encode(stack, player.registryAccess()).snbt().equals(want.snbt());
    }

    private ListTag markerList() {
        return player.getPersistentData().getList(MARKERS, Tag.TAG_COMPOUND);
    }

    private void addMarker(HandoffMarker marker) {
        ListTag list = markerList();
        list.add(writeMarker(marker));
        player.getPersistentData().put(MARKERS, list);
    }

    private static CompoundTag writeMarker(HandoffMarker marker) {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("id", marker.handoffId());
        tag.putString("dir", marker.direction().name());
        ListTag lines = new ListTag();
        for (ItemLine line : marker.lines()) {
            CompoundTag l = new CompoundTag();
            l.putString("itemId", line.item().itemId());
            l.putString("snbt", line.item().snbt());
            l.putInt("dataVersion", line.item().dataVersion());
            l.putLong("quantity", line.quantity());
            lines.add(l);
        }
        tag.put("lines", lines);
        return tag;
    }

    private static HandoffMarker readMarker(CompoundTag tag) {
        if (!tag.hasUUID("id")) {
            throw new IllegalArgumentException("marker without id");
        }
        List<ItemLine> lines = new ArrayList<>();
        for (Tag element : tag.getList("lines", Tag.TAG_COMPOUND)) {
            CompoundTag l = (CompoundTag) element;
            lines.add(new ItemLine(new ItemKey(l.getString("itemId"), l.getString("snbt"), l.getInt("dataVersion")), l.getLong("quantity")));
        }
        return new HandoffMarker(tag.getUUID("id"), HandoffDirection.valueOf(tag.getString("dir")), lines);
    }

    private void persistOrRestore(Snapshot snapshot) throws PersistException {
        Path dir = player.server.getWorldPath(LevelResource.PLAYER_DATA_DIR);
        try {
            CompoundTag data = player.saveWithoutId(new CompoundTag());
            DurableFile.replace(dir.resolve(player.getStringUUID() + ".dat"), dir.resolve(player.getStringUUID() + ".dat.se-tmp"),
                    tmp -> NbtIo.writeCompressed(data, tmp));
        } catch (IOException | RuntimeException e) {
            snapshot.restore();
            throw new PersistException("could not save player data of " + player.getGameProfile().getName(), e);
        }
        sync();
    }

    private void sync() {
        try {
            player.getInventory().setChanged();
            player.inventoryMenu.broadcastChanges();
            if (player.containerMenu != player.inventoryMenu) {
                player.containerMenu.broadcastChanges();
            }
        } catch (RuntimeException e) {
            LOG.error("Inventory sync to {} failed", player.getGameProfile().getName(), e);
        }
    }

    private void requireMainThread() {
        if (!player.server.isSameThread()) {
            throw new IllegalStateException("inventory port used off the server thread");
        }
    }

    private Snapshot snapshot() {
        List<ItemStack> copies = new ArrayList<>();
        for (ItemStack stack : slots()) {
            copies.add(stack.copy());
        }
        CompoundTag data = player.getPersistentData();
        ListTag markers = data.contains(MARKERS, Tag.TAG_LIST) ? data.getList(MARKERS, Tag.TAG_COMPOUND).copy() : null;
        return new Snapshot(copies, markers);
    }

    private final class Snapshot {
        private final List<ItemStack> slots;
        private final ListTag markers;

        Snapshot(List<ItemStack> slots, ListTag markers) {
            this.slots = slots;
            this.markers = markers;
        }

        void restore() {
            NonNullList<ItemStack> live = slots();
            for (int slot = 0; slot < slots.size(); slot++) {
                live.set(slot, slots.get(slot).copy());
            }
            CompoundTag data = player.getPersistentData();
            if (markers == null) {
                data.remove(MARKERS);
            } else {
                data.put(MARKERS, markers.copy());
            }
            sync();
        }
    }
}

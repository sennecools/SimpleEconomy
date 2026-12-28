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
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
//? if >=1.21.6 {
/*import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueOutput;
*///?}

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

    /** An Error from encode comes before the file changes; an Error from replace may come after it. */
    interface PlayerFile {
        CompoundTag encode();

        void replace(CompoundTag data) throws IOException;
    }

    private final ServerPlayer player;
    private final PlayerFile file;

    private InventoryPort(ServerPlayer player) {
        this.player = player;
        this.file = new DiskFile();
    }

    InventoryPort(ServerPlayer player, PlayerFile file) {
        this.player = player;
        this.file = file;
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
        return !player.hasDisconnected() && server().getPlayerList().getPlayer(player.getUUID()) == player;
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
        } catch (Throwable e) {
            snapshot.restoreAfter(e);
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
        } catch (Throwable e) {
            snapshot.restoreAfter(e);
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
                LOG.warn("Keeping undecodable item {} in the inbox of {}: {}", line.item().itemId(), player.getScoreboardName(), e.getMessage());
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
        for (Tag element : storedMarkers()) {
            try {
                markers.add(readMarker((CompoundTag) element));
            } catch (RuntimeException e) {
                LOG.error("Ignoring malformed handoff marker {} of {}", element, player.getScoreboardName(), e);
            }
        }
        return List.copyOf(markers);
    }

    @Override
    public void clearMarker(UUID handoffId) {
        requireMainThread();
        ListTag list = storedMarkers();
        list.removeIf(tag -> tag instanceof CompoundTag marker && handoffId.equals(readId(marker)));
        storeMarkers(list);
    }

    void replaceMarkers(InventoryPort previous) {
        storeMarkers(previous.storedMarkers());
    }

    private MinecraftServer server() {
        //? if >=1.21.6 {
        /*return player.level().getServer();
        *///?} else {
        return player.server;
        //?}
    }

    private NonNullList<ItemStack> slots() {
        //? if >=1.21.5 {
        /*return player.getInventory().getNonEquipmentItems();
        *///?} else {
        return player.getInventory().items;
        //?}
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

    private ListTag storedMarkers() {
        //? if neoforge && >=1.21.5 {
        /*return player.getPersistentData().getList(MARKERS).map(ListTag::copy).orElseGet(ListTag::new);
        *///?} else if neoforge {
        CompoundTag data = player.getPersistentData();
        return data.contains(MARKERS, Tag.TAG_LIST) ? data.getList(MARKERS, Tag.TAG_COMPOUND).copy() : new ListTag();
        //?} else {
        /*ListTag list = player.getAttached(InventoryEvents.HANDOFFS);
        return list == null ? new ListTag() : list.copy();
        *///?}
    }

    /** Keeps the list itself, so callers must not use it afterwards. */
    private void storeMarkers(ListTag list) {
        //? if neoforge {
        if (list.isEmpty()) {
            player.getPersistentData().remove(MARKERS);
        } else {
            player.getPersistentData().put(MARKERS, list);
        }
        //?} else {
        /*if (list.isEmpty()) {
            player.removeAttached(InventoryEvents.HANDOFFS);
        } else {
            player.setAttached(InventoryEvents.HANDOFFS, list);
        }
        *///?}
    }

    private void addMarker(HandoffMarker marker) {
        ListTag list = storedMarkers();
        list.add(writeMarker(marker));
        storeMarkers(list);
    }

    private static CompoundTag writeMarker(HandoffMarker marker) {
        CompoundTag tag = new CompoundTag();
        tag.put("id", UUIDUtil.CODEC.encodeStart(NbtOps.INSTANCE, marker.handoffId()).getOrThrow());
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
        UUID id = readId(tag);
        if (id == null) {
            throw new IllegalArgumentException("marker without id");
        }
        List<ItemLine> lines = new ArrayList<>();
        //? if >=1.21.5 {
        /*for (Tag element : tag.getListOrEmpty("lines")) {
            CompoundTag l = (CompoundTag) element;
            lines.add(new ItemLine(new ItemKey(l.getStringOr("itemId", ""), l.getStringOr("snbt", ""), l.getIntOr("dataVersion", 0)),
                    l.getLongOr("quantity", 0L)));
        }
        return new HandoffMarker(id, HandoffDirection.valueOf(tag.getStringOr("dir", "")), lines);
        *///?} else {
        for (Tag element : tag.getList("lines", Tag.TAG_COMPOUND)) {
            CompoundTag l = (CompoundTag) element;
            lines.add(new ItemLine(new ItemKey(l.getString("itemId"), l.getString("snbt"), l.getInt("dataVersion")), l.getLong("quantity")));
        }
        return new HandoffMarker(id, HandoffDirection.valueOf(tag.getString("dir")), lines);
        //?}
    }

    private static UUID readId(CompoundTag tag) {
        Tag id = tag.get("id");
        return id == null ? null : UUIDUtil.CODEC.parse(NbtOps.INSTANCE, id).result().orElse(null);
    }

    private void persistOrRestore(Snapshot snapshot) throws PersistException {
        CompoundTag data;
        try {
            data = file.encode();
        } catch (RuntimeException e) {
            throw failedSave(snapshot, e);
        } catch (Throwable e) {
            snapshot.restoreAfter(e);
            throw e;
        }
        try {
            // Not restored after an Error here: the file may already hold the marker.
            file.replace(data);
        } catch (IOException | RuntimeException e) {
            throw failedSave(snapshot, e);
        }
        sync();
    }

    private PersistException failedSave(Snapshot snapshot, Exception cause) {
        snapshot.restore();
        return new PersistException("could not save player data of " + player.getScoreboardName(), cause);
    }

    private CompoundTag savePlayer() {
        //? if >=1.21.6 {
        /*try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(player.problemPath(), LOG)) {
            TagValueOutput output = TagValueOutput.createWithContext(reporter, player.registryAccess());
            player.saveWithoutId(output);
            return output.buildResult();
        }
        *///?} else {
        return player.saveWithoutId(new CompoundTag());
        //?}
    }

    private void sync() {
        try {
            player.getInventory().setChanged();
            player.inventoryMenu.broadcastChanges();
            if (player.containerMenu != player.inventoryMenu) {
                player.containerMenu.broadcastChanges();
            }
        } catch (VirtualMachineError e) {
            throw e;
        } catch (RuntimeException | Error e) {
            LOG.error("Inventory sync to {} failed", player.getScoreboardName(), e);
        }
    }

    private void requireMainThread() {
        if (!server().isSameThread()) {
            throw new IllegalStateException("inventory port used off the server thread");
        }
    }

    private Snapshot snapshot() {
        List<ItemStack> copies = new ArrayList<>();
        for (ItemStack stack : slots()) {
            copies.add(stack.copy());
        }
        return new Snapshot(copies, storedMarkers());
    }

    private final class DiskFile implements PlayerFile {
        @Override
        public CompoundTag encode() {
            return savePlayer();
        }

        @Override
        public void replace(CompoundTag data) throws IOException {
            Path dir = server().getWorldPath(LevelResource.PLAYER_DATA_DIR);
            DurableFile.replace(dir.resolve(player.getStringUUID() + ".dat"), dir.resolve(player.getStringUUID() + ".dat.se-tmp"),
                    tmp -> NbtIo.writeCompressed(data, tmp));
        }
    }

    private final class Snapshot {
        private final List<ItemStack> slots;
        private final ListTag markers;

        Snapshot(List<ItemStack> slots, ListTag markers) {
            this.slots = slots;
            this.markers = markers;
        }

        void restore() {
            storeMarkers(markers);
            NonNullList<ItemStack> live = slots();
            for (int slot = 0; slot < slots.size(); slot++) {
                live.set(slot, slots.get(slot));
            }
            sync();
        }

        void restoreAfter(Throwable failure) {
            try {
                restore();
            } catch (Throwable e) {
                if (e != failure) {
                    failure.addSuppressed(e);
                }
            }
        }
    }
}

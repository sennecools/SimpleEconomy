package com.simpleeconomy.migration;

import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketCategory;
import com.simpleeconomy.migration.LegacyData.Item;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.ui.InventoryItemCodec;
import com.simpleeconomy.ui.ItemDecodeException;
import com.simpleeconomy.ui.MarketCategories;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Imports the five v1 SavedData files (§9); a real run backs up the database first and never imports a component twice. */
public final class LegacySavedDataImporter {

    private static final String AIR = "minecraft:air";

    private final LegacyImportRunner runner;

    public LegacySavedDataImporter(DbExecutor db, EconomyService economy, HolderLookup.Provider registries,
                                   Path worldDataDir, Supplier<EconomyConfig> config, Clock clock) {
        Objects.requireNonNull(registries, "registries");
        LegacyNbtReader reader = new LegacyNbtReader(worldDataDir, (raw, count, dataVersion) -> resolve(registries, raw,
                count, dataVersion));
        Path databaseFile = worldDataDir.resolve("simpleeconomy").resolve("economy.sqlite");
        this.runner = new LegacyImportRunner(db, economy, config, clock, databaseFile, reader::read);
    }

    /** Reads the files on the calling thread; completes on the main thread. Dry runs roll back and write nothing. */
    public CompletableFuture<ImportReport> run(boolean dryRun) {
        return runner.run(dryRun);
    }

    private static Optional<Item> resolve(HolderLookup.Provider registries, CompoundTag raw, int count, int dataVersion) {
        String id = LegacyNbtReader.stringValue(raw, "id");
        if (id.isEmpty() || id.equals(AIR)) {
            return Optional.empty();
        }
        ItemKey key = InventoryItemCodec.encodeTag(raw.copy(), dataVersion);
        MarketCategory category;
        try {
            category = MarketCategories.classify(InventoryItemCodec.decode(key, registries, 1));
        } catch (ItemDecodeException undecodable) {
            category = MarketCategory.MISC;
        }
        return Optional.of(new Item(key, count, InventoryItemCodec.displayName(key, registries), category));
    }
}

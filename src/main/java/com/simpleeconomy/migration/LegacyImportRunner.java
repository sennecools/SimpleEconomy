package com.simpleeconomy.migration;

import com.simpleeconomy.config.EconomyConfig;
import com.simpleeconomy.economy.EconomyService;
import com.simpleeconomy.migration.LegacyImportWriter.Outcome;
import com.simpleeconomy.storage.DbExecutor;
import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.storage.StorageRejectedException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import java.util.function.Supplier;

/** Loader-free core of {@link LegacySavedDataImporter}: dry run, pre-import backup and one transaction per component. */
final class LegacyImportRunner {

    private static final DateTimeFormatter BACKUP_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private final DbExecutor db;
    private final EconomyService economy;
    private final Supplier<EconomyConfig> config;
    private final Clock clock;
    private final Path databaseFile;
    private final Function<LegacyComponent, LegacySource> reader;

    LegacyImportRunner(DbExecutor db, EconomyService economy, Supplier<EconomyConfig> config, Clock clock,
                       Path databaseFile, Function<LegacyComponent, LegacySource> reader) {
        this.db = Objects.requireNonNull(db, "db");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.databaseFile = Objects.requireNonNull(databaseFile, "databaseFile");
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    CompletableFuture<ImportReport> run(boolean dryRun) {
        List<LegacySource> sources = new ArrayList<>();
        for (LegacyComponent component : LegacyComponent.values()) {
            sources.add(Objects.requireNonNull(reader.apply(component), component.id()));
        }
        LegacyImportWriter writer = new LegacyImportWriter(economy.ledger(), config.get());
        return dryRun ? dryRun(writer, sources) : importAll(writer, sources);
    }

    /** VACUUM INTO refuses an existing file, so a second run in the same second gets a numbered name. */
    Path backupTarget() {
        String base = databaseFile.getFileName() + ".pre-legacy-" + BACKUP_STAMP.format(clock.instant());
        Path target = databaseFile.resolveSibling(base + ".bak");
        for (int n = 2; Files.exists(target); n++) {
            target = databaseFile.resolveSibling(base + "-" + n + ".bak");
        }
        return target;
    }

    private CompletableFuture<ImportReport> dryRun(LegacyImportWriter writer, List<LegacySource> sources) {
        return db.write("legacy.import.dry-run", tx -> {
            List<Outcome> outcomes = new ArrayList<>();
            for (LegacySource source : sources) {
                outcomes.add(writer.importComponent(tx, source));
            }
            tx.setRollbackOnly();
            return outcomes;
        }).handle((outcomes, failure) -> failure == null
                ? report(true, outcomes, List.of())
                : nothingRun(true, sources, "dry run could not run (" + storageFailure(failure) + ")"));
    }

    private CompletableFuture<ImportReport> importAll(LegacyImportWriter writer, List<LegacySource> sources) {
        return db.read("legacy.import.status", connection -> {
            Set<String> done = new HashSet<>();
            for (LegacySource source : sources) {
                if (LegacyImportWriter.importedSha(connection, source.component()).isPresent()) {
                    done.add(source.component().id());
                }
            }
            return done;
        }).handle((done, failure) -> failure == null
                ? backupThenImport(writer, sources, done)
                : CompletableFuture.completedFuture(nothingRun(false, sources,
                        "import status could not be read (" + storageFailure(failure) + "); nothing imported")))
                .thenCompose(Function.identity());
    }

    private CompletableFuture<ImportReport> backupThenImport(LegacyImportWriter writer, List<LegacySource> sources,
                                                             Set<String> done) {
        boolean pending = sources.stream().anyMatch(source ->
                source instanceof LegacySource.Loaded && !done.contains(source.component().id()));
        if (!pending) {
            return importEach(writer, sources);
        }
        Path backup = backupTarget();
        return db.backup(backup).handle((path, failure) -> failure == null
                        ? importEach(writer, sources)
                        : CompletableFuture.completedFuture(nothingRun(false, sources,
                                "backup to " + backup + " failed (" + storageFailure(failure) + "); nothing imported")))
                .thenCompose(Function.identity());
    }

    private CompletableFuture<ImportReport> importEach(LegacyImportWriter writer, List<LegacySource> sources) {
        List<Outcome> outcomes = new ArrayList<>();
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (LegacySource source : sources) {
            chain = chain.thenCompose(ignored -> db.write("legacy.import." + source.component().id(),
                            tx -> writer.importComponent(tx, source))
                    .handle((outcome, failure) -> {
                        outcomes.add(failure == null ? outcome
                                : notRun(source, "not imported (" + storageFailure(failure) + ")"));
                        return null;
                    }));
        }
        return chain.thenCompose(ignored -> refreshEconomyCache(report(false, outcomes, List.of())));
    }

    /** Queued after the component writes, so the reload sees every committed import. */
    private CompletableFuture<ImportReport> refreshEconomyCache(ImportReport report) {
        if (report.components().stream().allMatch(component -> component.imported() == 0)) {
            return CompletableFuture.completedFuture(report);
        }
        return economy.refreshCache().handle((ignored, failure) -> {
            if (failure == null) {
                return report;
            }
            List<String> discrepancies = new ArrayList<>(report.discrepancies());
            discrepancies.add("economy cache refresh failed (" + storageFailure(failure) + "); restart to reload balances");
            return new ImportReport(false, report.components(), discrepancies);
        });
    }

    private static ImportReport nothingRun(boolean dryRun, List<LegacySource> sources, String reason) {
        return report(dryRun, sources.stream().map(source -> notRun(source, null)).toList(), List.of(reason));
    }

    private static Outcome notRun(LegacySource source, String reason) {
        int records = source instanceof LegacySource.Loaded loaded ? loaded.records() : 0;
        return new Outcome(new ComponentReport(source.component().id(), false, records, 0, 0, 0),
                reason == null ? List.of() : List.of(reason));
    }

    private static ImportReport report(boolean dryRun, List<Outcome> outcomes, List<String> general) {
        List<ComponentReport> components = new ArrayList<>();
        List<String> discrepancies = new ArrayList<>(general);
        for (Outcome outcome : outcomes) {
            components.add(outcome.report());
            outcome.discrepancies().forEach(line -> discrepancies.add("[" + outcome.report().component() + "] " + line));
        }
        return new ImportReport(dryRun, components, discrepancies);
    }

    /** Storage failures become report lines; anything else is a bug and fails the future. */
    private static String storageFailure(Throwable failure) {
        Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
        if (cause instanceof StorageRejectedException rejected) {
            return "storage " + rejected.reason();
        }
        if (cause instanceof StorageException || cause instanceof SQLException) {
            return "storage error: " + cause.getMessage();
        }
        throw cause instanceof RuntimeException runtime ? runtime : new CompletionException(cause);
    }
}

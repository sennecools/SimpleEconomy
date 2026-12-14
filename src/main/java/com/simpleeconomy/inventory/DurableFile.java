package com.simpleeconomy.inventory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

public final class DurableFile {
    private static final Logger LOG = LoggerFactory.getLogger(DurableFile.class);

    @FunctionalInterface
    public interface Writer {
        void write(Path tmp) throws IOException;
    }

    @FunctionalInterface
    interface DirectorySync {
        void sync(Path directory) throws IOException;
    }

    private DurableFile() {}

    public static void replace(Path target, Path tmp, Writer writer) throws IOException {
        replace(target, tmp, writer, DurableFile::syncDirectory);
    }

    static void replace(Path target, Path tmp, Writer writer, DirectorySync directorySync) throws IOException {
        Objects.requireNonNull(writer, "writer");
        Path dir = target.toAbsolutePath().getParent();
        try {
            Files.createDirectories(dir);
            writer.write(tmp);
            try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
        try {
            directorySync.sync(dir);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Replaced {} but could not fsync its directory: {}", target, e.toString());
        }
    }

    private static void syncDirectory(Path dir) throws IOException {
        try (FileChannel channel = FileChannel.open(dir, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }
}

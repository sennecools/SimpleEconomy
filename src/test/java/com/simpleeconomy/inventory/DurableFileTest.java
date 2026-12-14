package com.simpleeconomy.inventory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DurableFileTest {
    @TempDir
    Path dir;

    @Test
    void replacesTargetAndSyncsItsDirectory() throws IOException {
        Path target = dir.resolve("playerdata/p.dat");
        Path tmp = dir.resolve("playerdata/p.dat.se-tmp");
        List<Path> synced = new ArrayList<>();
        DurableFile.replace(target, tmp, t -> Files.writeString(t, "new"), synced::add);
        assertEquals("new", Files.readString(target));
        assertFalse(Files.exists(tmp));
        assertEquals(List.of(target.toAbsolutePath().getParent()), synced);
        DurableFile.replace(target, tmp, t -> Files.writeString(t, "newer"));
        assertEquals("newer", Files.readString(target));
    }

    @Test
    void failureBeforeRenameKeepsOldFileAndRemovesTemp() throws IOException {
        Path target = dir.resolve("p.dat");
        Path tmp = dir.resolve("p.dat.se-tmp");
        Files.writeString(target, "old");
        assertThrows(IOException.class, () -> DurableFile.replace(target, tmp, t -> {
            Files.writeString(t, "partial");
            throw new IOException("disk full");
        }, d -> { }));
        assertEquals("old", Files.readString(target));
        assertFalse(Files.exists(tmp));
    }

    @Test
    void directorySyncFailureNeverRevertsTheCommittedRename() throws IOException {
        Path target = dir.resolve("p.dat");
        Files.writeString(target, "old");
        DurableFile.replace(target, dir.resolve("p.dat.se-tmp"), t -> Files.writeString(t, "new"), d -> {
            throw new IOException("directory fsync unsupported");
        });
        assertEquals("new", Files.readString(target));
    }
}

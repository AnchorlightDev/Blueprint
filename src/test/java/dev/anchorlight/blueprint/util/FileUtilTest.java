package dev.anchorlight.blueprint.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FileUtilTest {

    @TempDir Path dir;
    private Path source;

    @BeforeEach
    void setUp() throws IOException {
        source = dir.resolve("source");
        Files.createDirectories(source.resolve("region/snapshots"));
        Files.createDirectories(source.resolve("snapshots"));
        Files.writeString(source.resolve("region/snapshots/a"), "12345");
        Files.writeString(source.resolve("snapshots/b"), "x");
    }

    @Test
    void copyExcludesOnlyTopLevelNames() throws IOException {
        FileUtil.copyDirectory(source, dir.resolve("copy"), List.of("snapshots"));
        assertEquals("12345", Files.readString(dir.resolve("copy/region/snapshots/a")));
        assertFalse(Files.exists(dir.resolve("copy/snapshots")));
        assertThrows(IllegalArgumentException.class, () -> FileUtil.copyDirectory(dir.resolve("none"), dir.resolve("c2")));
    }

    @Test
    void deleteKeepsExcludedNames() throws IOException {
        FileUtil.deleteDirectory(source, List.of("snapshots"));
        assertFalse(Files.exists(source.resolve("region")));
        assertTrue(Files.exists(source.resolve("snapshots/b")));
        FileUtil.deleteDirectory(source);
        assertFalse(Files.exists(source));
        assertDoesNotThrow(() -> FileUtil.deleteDirectory(source));
    }

    @Test
    void sizeCountsNestedFiles() throws IOException {
        assertEquals(6, FileUtil.directorySize(source));
        assertEquals(0, FileUtil.directorySize(dir.resolve("none")));
    }

    @Test
    void pathsOutsideTheBaseAreRejected() {
        assertThrows(SecurityException.class, () -> FileUtil.ensureInsideDirectory(source, source.resolve("../other")));
        assertThrows(SecurityException.class, () -> FileUtil.ensureInsideDirectory(source, dir.resolve("source2")));
        assertDoesNotThrow(() -> FileUtil.ensureInsideDirectory(source, source.resolve("region")));
    }
}

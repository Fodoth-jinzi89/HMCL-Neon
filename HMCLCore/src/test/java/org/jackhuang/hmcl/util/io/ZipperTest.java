/*
 * Hello Minecraft! Launcher
 * Copyright (C) 2026 huangyuhui <huanghongxun2008@126.com> and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package org.jackhuang.hmcl.util.io;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

/// Verifies directory packing with progress reporting.
@NotNullByDefault
public final class ZipperTest {

    /// Creates a small tree with nested directories and both precompressed and plain files.
    private static Path createTree(Path root) throws IOException {
        Files.createDirectories(root.resolve("mods"));
        Files.createDirectories(root.resolve("config/nested"));
        Files.writeString(root.resolve("options.txt"), "fov:90\n");
        Files.writeString(root.resolve("mods/example.jar"), "not really a jar");
        Files.writeString(root.resolve("config/nested/settings.cfg"), "key=value\n");
        Files.writeString(root.resolve("image.png"), "png bytes");
        return root;
    }

    /// Reads the entry names of a zip file.
    private static Set<String> entryNames(Path zip) throws IOException {
        Set<String> names = new HashSet<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                names.add(entry.getName());
            }
        }
        return names;
    }

    /// Confirms the progressed variant writes the same entries as the plain variant.
    @Test
    public void progressedMatchesPlainDirectory(@TempDir Path dir) throws IOException {
        Path source = createTree(Files.createDirectories(dir.resolve("game")));

        Path plain = dir.resolve("plain.zip");
        try (Zipper zipper = new Zipper(plain)) {
            zipper.putDirectory(source, "overrides");
        }

        Path progressed = dir.resolve("progressed.zip");
        try (Zipper zipper = new Zipper(progressed)) {
            zipper.putDirectoryProgressed(source, "overrides", null, progress -> {
            });
        }

        assertEquals(entryNames(plain), entryNames(progressed));
    }

    /// Confirms the filter runs once per entry even though writing needs a second pass.
    ///
    /// The modpack export tasks accumulate manifest entries from inside the filter, so a second
    /// evaluation would duplicate those entries.
    @Test
    public void filterRunsOncePerEntry(@TempDir Path dir) throws IOException {
        Path source = createTree(Files.createDirectories(dir.resolve("game")));

        List<String> filtered = new ArrayList<>();
        Path zip = dir.resolve("progressed.zip");
        try (Zipper zipper = new Zipper(zip)) {
            zipper.putDirectoryProgressed(source, "overrides", path -> {
                filtered.add(path);
                return true;
            }, progress -> {
            });
        }

        assertEquals(filtered.size(), new HashSet<>(filtered).size(), "filter saw a path twice: " + filtered);
        assertTrue(filtered.contains("options.txt"));
        assertTrue(filtered.contains("mods/example.jar"));
        assertTrue(filtered.contains("mods"));
    }

    /// Confirms progress starts at zero, ends at one, and never goes backwards.
    @Test
    public void progressIsMonotonic(@TempDir Path dir) throws IOException {
        Path source = createTree(Files.createDirectories(dir.resolve("game")));

        List<Double> values = new ArrayList<>();
        try (Zipper zipper = new Zipper(dir.resolve("progressed.zip"))) {
            zipper.putDirectoryProgressed(source, "overrides", null, values::add);
        }

        assertEquals(0.0, values.get(0));
        assertEquals(1.0, values.get(values.size() - 1));
        for (int i = 1; i < values.size(); i++) {
            assertTrue(values.get(i) >= values.get(i - 1), "progress went backwards at " + i + ": " + values);
        }
    }

    /// Confirms a precompressed entry is written with zero compression but stays readable.
    @Test
    public void precompressedEntriesStayValid(@TempDir Path dir) throws IOException {
        Path source = Files.createDirectories(dir.resolve("game"));
        // Highly compressible content: with deflate it would shrink dramatically.
        Files.writeString(source.resolve("payload.png"), "a".repeat(64 * 1024));

        Path zip = dir.resolve("out.zip");
        try (Zipper zipper = new Zipper(zip)) {
            zipper.putDirectory(source, "overrides");
        }

        try (ZipFile file = new ZipFile(zip.toFile())) {
            ZipEntry entry = file.getEntry("overrides/payload.png");
            assertNotNull(entry);
            assertEquals(64 * 1024, entry.getSize());
            // Zero compression still wraps the payload in stored blocks, costing a 5-byte header per
            // 64 KiB block, so the stored entry is slightly larger than the input rather than equal.
            assertTrue(entry.getCompressedSize() <= 64 * 1024 + 64,
                    "expected stored blocks, got compressed size " + entry.getCompressedSize());
            assertEquals("a".repeat(64 * 1024), new String(file.getInputStream(entry).readAllBytes()));
        }
    }

    /// Confirms a tree containing only directories reports completion without dividing by zero.
    @Test
    public void directoriesOnlyTreeReportsCompletion(@TempDir Path dir) throws IOException {
        Path source = Files.createDirectories(dir.resolve("game/empty/nested"));

        List<Double> values = new ArrayList<>();
        try (Zipper zipper = new Zipper(dir.resolve("out.zip"))) {
            zipper.putDirectoryProgressed(source, "overrides", null, values::add);
        }

        assertEquals(1.0, values.get(values.size() - 1));
        for (double value : values) {
            assertTrue(value >= 0.0 && value <= 1.0, "progress out of range: " + value);
        }
    }
}

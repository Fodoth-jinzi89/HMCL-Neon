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
package org.jackhuang.hmcl.download;

import org.jackhuang.hmcl.game.DefaultGameRepository;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.GameInstanceManifest;
import org.jackhuang.hmcl.task.Task;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Tests for dependency management operations.
@NotNullByDefault
public final class DefaultDependencyManagerTest {

    /// Force removal resets an externally installed mod loader to a managed vanilla manifest.
    @Test
    public void testForceRemoveExternalModLoader(@TempDir Path baseDir) throws IOException {
        Path externalDir = baseDir.resolve("versions/example");
        Files.createDirectories(externalDir);
        Files.writeString(externalDir.resolve("example.json"), """
                {
                  "id": "example",
                  "mainClass": "cpw.mods.bootstraplauncher.BootstrapLauncher",
                  "arguments": {
                    "game": ["--launchTarget", "forgeclient"]
                  },
                  "libraries": [
                    {"name": "net.neoforged.fancymodloader:loader:4.0.0"},
                    {"name": "net.minecraftforge:forge:1.21.1-52.0.0"}
                  ]
                }
                """);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(externalDir.resolve("example.jar")))) {
            zip.putNextEntry(new ZipEntry("version.json"));
            zip.write("{\"id\":\"1.21.1\"}".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        Path vanillaDir = baseDir.resolve("versions/1.21.1");
        Files.createDirectories(vanillaDir);
        Files.writeString(vanillaDir.resolve("1.21.1.json"), """
                {
                  "id": "1.21.1",
                  "root": true,
                  "patches": [
                    {
                      "id": "game",
                      "version": "1.21.1",
                      "priority": 0,
                      "mainClass": "net.minecraft.client.main.Main",
                      "libraries": [{"name": "com.mojang:minecraft:1.21.1"}]
                    }
                  ]
                }
                """);

        DefaultGameRepository repository = new DefaultGameRepository(baseDir);
        repository.refresh();
        GameInstanceManifest external = repository.getInstanceManifest(new GameInstanceID("example"));

        LibraryAnalyzer analyzer = LibraryAnalyzer.analyze(
                repository.getResolvedInstanceManifest(external.id()), "1.21.1");
        assertTrue(analyzer.has(LibraryAnalyzer.LibraryType.NEO_FORGE));
        assertEquals(LibraryAnalyzer.LibraryMark.LibraryStatus.JUST_EXISTED,
                analyzer.getLibraryStatus(LibraryAnalyzer.LibraryType.NEO_FORGE.getPatchId()));

        DefaultDependencyManager manager = new DefaultDependencyManager(repository, null, null);
        Task<GameInstanceManifest> task = manager.removeLibraryAsync(external, "neoforge");
        assertTrue(task.test(), "Force removal task should succeed");

        GameInstanceManifest result = task.getResult();
        assertNotNull(result);
        assertTrue(result.isRoot());
        assertTrue(result.hasPatch("game"));
        assertFalse(result.hasPatch("neoforge"));

        GameInstanceManifest resolved = repository.resolve(result).launchManifest();
        assertEquals("net.minecraft.client.main.Main", resolved.mainClass());
        assertTrue(resolved.getLibraries().stream()
                .anyMatch(library -> "com.mojang".equals(library.groupId())
                        && "minecraft".equals(library.artifactId())));
        assertTrue(resolved.getLibraries().stream()
                .noneMatch(library -> "net.neoforged".equals(library.groupId())));
        assertTrue(resolved.getLibraries().stream()
                .noneMatch(library -> "net.minecraftforge".equals(library.groupId())));
    }
}

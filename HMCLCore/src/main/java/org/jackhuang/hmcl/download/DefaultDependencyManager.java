/*
 * Hello Minecraft! Launcher
 * Copyright (C) 2021  huangyuhui <huanghongxun2008@126.com> and contributors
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

import org.jackhuang.hmcl.download.cleanroom.CleanroomInstallTask;
import org.jackhuang.hmcl.download.forge.ForgeInstallTask;
import org.jackhuang.hmcl.download.game.GameAssetDownloadTask;
import org.jackhuang.hmcl.download.game.GameDownloadTask;
import org.jackhuang.hmcl.download.game.GameInstanceJsonDownloadTask;
import org.jackhuang.hmcl.download.game.GameLibrariesTask;
import org.jackhuang.hmcl.download.neoforge.NeoForgeInstallTask;
import org.jackhuang.hmcl.download.optifine.OptiFineInstallTask;
import org.jackhuang.hmcl.game.Artifact;
import org.jackhuang.hmcl.game.DefaultGameRepository;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.GameInstanceManifest;
import org.jackhuang.hmcl.game.GameInstancePatch;
import org.jackhuang.hmcl.game.Library;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.util.gson.JsonUtils;
import org.jackhuang.hmcl.util.io.FileUtils;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Note: This class has no state.
 *
 * @author huangyuhui
 */
public class DefaultDependencyManager extends AbstractDependencyManager {

    private final DefaultGameRepository repository;
    private final DownloadProvider downloadProvider;
    private final DefaultCacheRepository cacheRepository;

    public DefaultDependencyManager(DefaultGameRepository repository, DownloadProvider downloadProvider, DefaultCacheRepository cacheRepository) {
        this.repository = repository;
        this.downloadProvider = downloadProvider;
        this.cacheRepository = cacheRepository;
    }

    @Override
    public DefaultGameRepository getGameRepository() {
        return repository;
    }

    @Override
    public DownloadProvider getDownloadProvider() {
        return downloadProvider;
    }

    @Override
    public DefaultCacheRepository getCacheRepository() {
        return cacheRepository;
    }

    @Override
    public GameBuilder newGameBuilder() {
        return new DefaultGameBuilder(this);
    }

    @Override
    public Task<?> checkGameCompletionAsync(GameInstanceManifest manifest, boolean integrityCheck) {
        return Task.allOf(
                Task.composeAsync(() -> {
                    Path versionJar = repository.getInstanceJar(manifest);

                    return Files.notExists(versionJar) || FileUtils.size(versionJar) == 0L
                            ? new GameDownloadTask(this, null, manifest)
                            : null;
                }).thenComposeAsync(checkPatchCompletionAsync(manifest, integrityCheck)),
                new GameAssetDownloadTask(this, manifest, GameAssetDownloadTask.DOWNLOAD_INDEX_IF_NECESSARY, integrityCheck)
                        .setSignificance(Task.TaskSignificance.MODERATE),
                new GameLibrariesTask(this, manifest, integrityCheck)
        );
    }

    @Override
    public Task<?> checkLibraryCompletionAsync(GameInstanceManifest manifest, boolean integrityCheck) {
        return new GameLibrariesTask(this, manifest, integrityCheck, manifest.getLibraries());
    }

    @Override
    public Task<?> checkPatchCompletionAsync(GameInstanceManifest manifest, boolean integrityCheck) {
        return Task.composeAsync(() -> {
            List<Task<?>> tasks = new ArrayList<>(0);

            String gameVersion = repository.getGameVersion(manifest).orElse(null);
            if (gameVersion == null) return null;

            GameInstanceManifest original = repository.getInstanceManifest(manifest.id());
            GameInstanceManifest.Resolved resolvedInstanceManifest = repository.getResolvedInstanceManifest(manifest.id());

            LibraryAnalyzer analyzer = LibraryAnalyzer.analyze(resolvedInstanceManifest, gameVersion);
            for (LibraryAnalyzer.LibraryType type : LibraryAnalyzer.LibraryType.values()) {
                if (!analyzer.has(type))
                    continue;

                if (type == LibraryAnalyzer.LibraryType.OPTIFINE) {
                    String optifinePatchVersion = analyzer.getVersion(type)
                            .map(optifineVersion -> {
                                Matcher matcher = Pattern.compile("^([0-9.]+)_(?<optifine>HD_.+)$").matcher(optifineVersion);
                                return matcher.find() ? matcher.group("optifine") : optifineVersion;
                            })
                            .orElseGet(() -> resolvedInstanceManifest.standaloneManifest().getPatches().stream()
                                    .filter(patch -> "optifine".equals(patch.id()))
                                    .findAny()
                                    .map(gameInstancePatch -> gameInstancePatch.version())
                                    .orElse(null));

                    boolean needsReInstallation = manifest.getLibraries().stream()
                            .anyMatch(library -> !library.hasDownloadURL()
                                    && "optifine".equals(library.groupId())
                                    && GameLibrariesTask.shouldDownloadLibrary(repository, manifest, library, integrityCheck));

                    if (needsReInstallation) {
                        Library installer = new Library(new Artifact("optifine", "OptiFine", gameVersion + "_" + optifinePatchVersion, "installer"));
                        if (GameLibrariesTask.shouldDownloadLibrary(repository, manifest, installer, integrityCheck)) {
                            tasks.add(installLibraryAsync(gameVersion, original, "optifine", optifinePatchVersion));
                        } else {
                            tasks.add(OptiFineInstallTask.install(this, original, repository.getLibraryFile(manifest, installer)));
                        }
                    }
                }
            }

            return Task.allOf(tasks);
        });
    }

    @Override
    public Task<GameInstanceManifest> installLibraryAsync(String gameVersion, GameInstanceManifest baseVersion, String libraryId, String libraryVersion) {
        VersionList<?> versionList = getVersionList(libraryId);
        return versionList.loadAsync(gameVersion)
                .thenComposeAsync(() -> installLibraryAsync(baseVersion, versionList.getVersion(gameVersion, libraryVersion)
                        .orElseThrow(() -> new IOException("Remote library " + libraryId + " has no version " + libraryVersion))))
                .withStage(String.format("hmcl.install.%s:%s", libraryId, libraryVersion));
    }

    @Override
    public Task<GameInstanceManifest> installLibraryAsync(GameInstanceManifest baseVersion, RemoteVersion libraryVersion) {
        AtomicReference<GameInstanceManifest> removedLibraryVersion = new AtomicReference<>();

        return removeLibraryAsync(baseVersion, libraryVersion.getLibraryId())
                .thenComposeAsync(version -> {
                    removedLibraryVersion.set(version);
                    return libraryVersion.getInstallTask(this, version);
                })
                .thenApplyAsync(patch -> {
                    if (patch == null) {
                        return removedLibraryVersion.get();
                    } else {
                        return removedLibraryVersion.get().addPatch(patch);
                    }
                })
                .withStage(String.format("hmcl.install.%s:%s", libraryVersion.getLibraryId(), libraryVersion.getSelfVersion()));
    }

    public Task<GameInstanceManifest> installLibraryAsync(GameInstanceManifest oldVersion, Path installer) {
        return Task
                .composeAsync(() -> {
                    try {
                        return CleanroomInstallTask.install(this, oldVersion, installer);
                    } catch (IOException ignore) {
                    }

                    try {
                        return NeoForgeInstallTask.install(this, oldVersion, installer);
                    } catch (IOException ignore) {
                    }

                    try {
                        return ForgeInstallTask.install(this, oldVersion, installer);
                    } catch (IOException ignore) {
                    }

                    try {
                        return OptiFineInstallTask.install(this, oldVersion, installer);
                    } catch (IOException ignore) {
                    }

                    throw new UnsupportedLibraryInstallerException();
                })
                .thenApplyAsync(patch -> patch == null ? oldVersion : oldVersion.addPatch(patch));
    }

    public static class UnsupportedLibraryInstallerException extends Exception {
    }

    /**
     * Remove installed library.
     * Will try to remove libraries and patches.
     *
     * <p>If the library was installed by an external process (no matching patch exists),
     * this forcibly resets the instance to a clean vanilla manifest and removes the external library.
     *
     * @param manifest not resolved instance manifest
     * @param libraryId forge/liteloader/optifine/fabric
     * @return task to remove the specified library
     */
    public Task<GameInstanceManifest> removeLibraryAsync(GameInstanceManifest manifest, String libraryId) {
        // MaintainTask requires version that does not inherits from any version.
        // If we want to remove a library in dependent version, we should keep the dependents not changed
        // So resolving this game version to preserve all information in this version.json is necessary.
        return Task.supplyAsync(() -> repository.resolve(manifest))
                .thenComposeAsync(resolved -> {
                    GameInstanceManifest independentVersion = resolved.standaloneManifest();
                    String gameVersion = repository.getGameVersion(independentVersion).orElse(null);
                    LibraryAnalyzer analyzer = LibraryAnalyzer.analyze(resolved, gameVersion);

                    if (requiresForceReset(analyzer, libraryId)) {
                        return forceRemoveExternalLibraryAsync(resolved, gameVersion, libraryId);
                    }

                    return Task.completed(LibraryAnalyzer.analyze(independentVersion, gameVersion)
                            .removeLibrary(libraryId).build());
                });
    }

    /**
     * Returns whether the specified library exists without a managed patch and must be force-reset.
     */
    private static boolean requiresForceReset(LibraryAnalyzer analyzer, String libraryId) {
        return analyzer.has(libraryId)
                && analyzer.getLibraryStatus(libraryId) != LibraryAnalyzer.LibraryMark.LibraryStatus.CLEAR
                && LibraryAnalyzer.LibraryType.fromPatchId(libraryId) != null
                && !LibraryAnalyzer.LibraryType.MINECRAFT.getPatchId().equals(libraryId);
    }

    /**
     * Forcibly removes an externally installed library by resetting the instance to a vanilla manifest.
     */
    private Task<GameInstanceManifest> forceRemoveExternalLibraryAsync(
            GameInstanceManifest.Resolved resolved,
            @Nullable String gameVersion,
            String libraryId) throws IOException {
        if (gameVersion == null) {
            throw new IOException("Cannot determine Minecraft version of instance " + resolved.standaloneManifest().id());
        }

        GameInstanceManifest standalone = resolved.standaloneManifest();
        GameInstancePatch localGamePatch = findLocalGamePatch(standalone, gameVersion);
        if (localGamePatch != null) {
            return Task.completed(resetManifest(standalone, libraryId, localGamePatch));
        }

        return new GameInstanceJsonDownloadTask(gameVersion, this)
                .thenApplyAsync(json -> {
                    GameInstanceManifest vanilla = JsonUtils.fromNonNullJson(json, GameInstanceManifest.class);
                    GameInstancePatch gamePatch = GameInstancePatch.fromManifest(
                            vanilla,
                            LibraryAnalyzer.LibraryType.MINECRAFT.getPatchId(),
                            gameVersion,
                            GameInstancePatch.PRIORITY_MC).withJar(null);
                    return resetManifest(standalone, libraryId, gamePatch);
                });
    }

    /**
     * Finds a managed vanilla game patch for the specified Minecraft version locally.
     */
    private @Nullable GameInstancePatch findLocalGamePatch(GameInstanceManifest manifest, String gameVersion) {
        String gamePatchId = LibraryAnalyzer.LibraryType.MINECRAFT.getPatchId();

        for (GameInstancePatch patch : manifest.getPatches()) {
            if (!patch.isHidden() && gamePatchId.equals(patch.id()) && gameVersion.equals(patch.version())) {
                return patch.withPriority(GameInstancePatch.PRIORITY_MC);
            }
        }

        for (GameInstanceManifest other : repository.getInstanceManifests()) {
            if (other.id().equals(manifest.id())) {
                continue;
            }
            for (GameInstancePatch patch : other.getPatches()) {
                if (!patch.isHidden() && gamePatchId.equals(patch.id()) && gameVersion.equals(patch.version())) {
                    return patch.withPriority(GameInstancePatch.PRIORITY_MC);
                }
            }
        }

        return null;
    }

    /**
     * Rebuilds a standalone manifest as a managed instance with the given vanilla game patch,
     * dropping external root-level data and hidden resolved patches.
     */
    private static GameInstanceManifest resetManifest(
            GameInstanceManifest manifest,
            String libraryId,
            GameInstancePatch gamePatch) {
        String gamePatchId = LibraryAnalyzer.LibraryType.MINECRAFT.getPatchId();
        GameInstanceManifest rebuilt = new GameInstanceManifest(manifest.id()).addPatch(gamePatch);

        for (GameInstancePatch patch : manifest.getPatches()) {
            String patchId = patch.id();
            if (patch.isHidden() || patchId == null || gamePatchId.equals(patchId) || libraryId.equals(patchId)) {
                continue;
            }
            rebuilt = rebuilt.addPatch(patch);
        }

        GameInstanceID jar = manifest.jar();
        if (jar != null && !jar.equals(manifest.id())) {
            rebuilt = rebuilt.withJar(jar);
        }
        return rebuilt;
    }

}

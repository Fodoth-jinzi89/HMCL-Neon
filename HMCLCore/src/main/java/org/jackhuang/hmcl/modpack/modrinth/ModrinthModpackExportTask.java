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
package org.jackhuang.hmcl.modpack.modrinth;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Stream;

import org.jackhuang.hmcl.addon.repository.ModrinthRemoteAddonRepository;
import org.jackhuang.hmcl.addon.RemoteAddon;
import org.jackhuang.hmcl.addon.repository.CurseForgeRemoteAddonRepository;
import org.jackhuang.hmcl.download.LibraryAnalyzer;
import org.jackhuang.hmcl.game.DefaultGameRepository;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.modpack.ModAdviser;
import org.jackhuang.hmcl.modpack.Modpack;
import org.jackhuang.hmcl.modpack.ModpackExportInfo;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jackhuang.hmcl.util.gson.JsonUtils;
import org.jackhuang.hmcl.util.io.Zipper;
import org.jetbrains.annotations.Nullable;

import static org.jackhuang.hmcl.download.LibraryAnalyzer.LibraryType.*;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

public class ModrinthModpackExportTask extends Task<Void> {

    /// Share of the overall progress attributed to remote version matching.
    private static final double REMOTE_MATCH_PROGRESS_SHARE = 0.5;

    /// Share of the remote-match phase spent computing SHA-1 values, before the batched lookups run.
    private static final double SHA1_PROGRESS_END = 0.15;

    /// Share of the remote-match phase spent computing CurseForge fingerprints.
    private static final double CURSEFORGE_PROGRESS_END = 0.85;

    private final DefaultGameRepository repository;
    private final GameInstanceID instanceId;
    private final ModpackExportInfo info;
    private final Path modpackFile;

    public ModrinthModpackExportTask(DefaultGameRepository repository, GameInstanceID instanceId, ModpackExportInfo info, Path modpackFile) {
        this.repository = repository;
        this.instanceId = instanceId;
        this.info = info.validate();
        this.modpackFile = modpackFile;

        onDone().register(event -> {
            if (event.isFailed()) {
                try {
                    Files.deleteIfExists(modpackFile);
                } catch (IOException e) {
                    LOG.warning("Failed to delete modpack file: " + modpackFile, e);
                }
            }
        });
    }

    /// Converts a file under the run directory into the manifest's `/`-separated relative path.
    ///
    /// @param runDirectory the instance run directory
    /// @param file         a file inside that directory
    /// @return the relative path with forward slashes
    private static String relativePathOf(Path runDirectory, Path file) {
        return runDirectory.relativize(file).normalize().toString().replace(File.separatorChar, '/');
    }

    /// Builds a manifest entry for a file whose remote versions are already resolved.
    ///
    /// @param file           the local file
    /// @param relativePath   the archive-relative path
    /// @param sha1           the file's SHA-1 hex digest, already computed for the batch lookup
    /// @param modrinthVersion the resolved Modrinth version, or null when unmatched
    /// @param curseForgeVersion the resolved CurseForge version, or null when unmatched
    /// @return the manifest entry, or null when the file must be packed into overrides
    private @Nullable ModrinthManifest.File buildRemoteFile(Path file, String relativePath, String sha1,
                                                            @Nullable RemoteAddon.Version modrinthVersion,
                                                            @Nullable RemoteAddon.Version curseForgeVersion) throws IOException {
        boolean isDisabled = repository.getModManager(instanceId).isDisabled(file);
        if (isDisabled) {
            relativePath = repository.getModManager(instanceId).enableMod(Paths.get(relativePath)).toString();
        }

        if (modrinthVersion == null && curseForgeVersion == null) {
            return null;
        }

        Map<String, String> hashes = new HashMap<>();
        hashes.put("sha1", sha1);
        hashes.put("sha512", DigestUtils.digestToString("SHA-512", file));

        Map<String, String> env = null;
        if (isDisabled) {
            env = new HashMap<>();
            env.put("client", "optional");
        }

        List<String> downloads = new ArrayList<>();
        if (modrinthVersion != null)
            downloads.add(modrinthVersion.file().url());
        if (curseForgeVersion != null)
            downloads.add(curseForgeVersion.file().url());

        long fileSize = Files.size(file);
        if (fileSize > Integer.MAX_VALUE) {
            LOG.warning("File " + relativePath + " is too large (size: " + fileSize + " bytes), precision may be lost when converting to int");
        }
        return new ModrinthManifest.File(
                relativePath,
                hashes,
                env,
                downloads,
                (int) fileSize
        );
    }

    @Override
    public void execute() throws Exception {
        ArrayList<String> blackList = new ArrayList<>(ModAdviser.MODPACK_BLACK_LIST);
        blackList.add(instanceId + ".jar");
        blackList.add(instanceId + ".json");
        LOG.info("Compressing game files without some files in blacklist, including files or directories: usernamecache.json, asm, logs, backups, versions, assets, usercache.json, libraries, crash-reports, launcher_profiles.json, NVIDIA, TCNodeTracker");
        try (var zip = new Zipper(modpackFile)) {
            Path runDirectory = repository.getRunDirectory(instanceId);
            Set<String> whitelist = new HashSet<>(info.getWhitelist());
            List<ModrinthManifest.File> files = new ArrayList<>();
            Set<String> filesInManifest = new HashSet<>();

            // Collect the candidates first so the remote lookups below can report progress per file.
            // Each lookup is a separate HTTP request (~230 ms measured on a 613-mod pack), so this
            // phase dominates the whole export and must not look frozen.
            List<Path> candidates = new ArrayList<>();
            String[] resourceDirs = {"resourcepacks", "shaderpacks", "mods"};
            for (String dir : resourceDirs) {
                Path dirPath = runDirectory.resolve(dir);
                if (!Files.exists(dirPath))
                    continue;
                try (Stream<Path> stream = Files.walk(dirPath)) {
                    stream.filter(Files::isRegularFile)
                            .filter(file -> whitelist.contains(relativePathOf(runDirectory, file)))
                            .forEach(candidates::add);
                }
            }

            int candidateCount = candidates.size();

            // Resolve remote versions in bulk. A per-file lookup is one HTTP round trip each, so a
            // few hundred mods cost hundreds of requests; the batch route collapses them into a
            // handful. Hashing is cache-friendly and cheap (measured ~1.6 ms per jar), so the SHA-1
            // values are computed up front and reused for both lookup and the manifest.
            Map<Path, String> sha1ByFile = new HashMap<>();
            for (int i = 0; i < candidateCount; i++) {
                Path file = candidates.get(i);
                sha1ByFile.put(file, DigestUtils.digestToString("SHA-1", file));
                updateProgress(REMOTE_MATCH_PROGRESS_SHARE * SHA1_PROGRESS_END
                        * (double) (i + 1) / candidateCount);
            }

            Map<String, RemoteAddon.Version> modrinthByHash = Map.of();
            if (!info.isNoCreateRemoteFiles()) {
                try {
                    modrinthByHash = ModrinthRemoteAddonRepository.MODS
                            .getRemoteVersionsByLocalFileHashes(sha1ByFile.values());
                } catch (IOException e) {
                    LOG.warning("Failed to resolve Modrinth versions in bulk", e);
                }
            }

            // CurseForge's fingerprint endpoint also accepts a list, so the lookups for everything
            // Modrinth could not resolve are collapsed into a single request as well. Only files
            // left over by Modrinth need a fingerprint, which also avoids reading those twice.
            Map<Path, Long> fingerprintByFile = new HashMap<>();
            Map<Long, RemoteAddon.Version> curseForgeByFingerprint = Map.of();
            if (!info.isSkipCurseForgeRemoteFiles() && CurseForgeRemoteAddonRepository.isAvailable()) {
                List<Path> unresolved = new ArrayList<>();
                for (Path file : candidates) {
                    if (!modrinthByHash.containsKey(sha1ByFile.get(file)))
                        unresolved.add(file);
                }

                int unresolvedCount = unresolved.size();
                for (int i = 0; i < unresolvedCount; i++) {
                    Path file = unresolved.get(i);
                    try {
                        fingerprintByFile.put(file, CurseForgeRemoteAddonRepository.calculateFingerprint(file));
                    } catch (IOException e) {
                        LOG.warning("Failed to calculate CurseForge fingerprint for: " + file, e);
                    }
                    updateProgress(REMOTE_MATCH_PROGRESS_SHARE * (SHA1_PROGRESS_END
                            + (CURSEFORGE_PROGRESS_END - SHA1_PROGRESS_END)
                            * (double) (i + 1) / unresolvedCount));
                }

                if (!fingerprintByFile.isEmpty()) {
                    try {
                        curseForgeByFingerprint = CurseForgeRemoteAddonRepository.MODS
                                .getRemoteVersionsByFingerprints(fingerprintByFile.values());
                    } catch (IOException e) {
                        LOG.warning("Failed to resolve CurseForge versions in bulk", e);
                    }
                }
            }

            for (int i = 0; i < candidateCount; i++) {
                Path file = candidates.get(i);
                String relativePath = relativePathOf(runDirectory, file);
                String sha1 = sha1ByFile.get(file);
                try {
                    RemoteAddon.Version modrinthVersion = modrinthByHash.get(sha1);
                    // Fingerprints exist only for the files Modrinth did not resolve, so the lookup
                    // must be skipped rather than performed with a null key: the maps involved are
                    // immutable, and their get(null) throws instead of returning null.
                    Long fingerprint = fingerprintByFile.get(file);
                    RemoteAddon.Version curseForgeVersion = fingerprint != null
                            ? curseForgeByFingerprint.get(fingerprint)
                            : null;
                    ModrinthManifest.File fileEntry = buildRemoteFile(file, relativePath, sha1,
                            modrinthVersion, curseForgeVersion);
                    if (fileEntry != null) {
                        files.add(fileEntry);
                        filesInManifest.add(relativePath);
                    }
                } catch (IOException e) {
                    LOG.warning("Failed to process file: " + file, e);
                }
                updateProgress(REMOTE_MATCH_PROGRESS_SHARE * (CURSEFORGE_PROGRESS_END
                        + (1.0 - CURSEFORGE_PROGRESS_END) * (double) (i + 1) / candidateCount));
            }
            if (candidateCount == 0)
                updateProgress(REMOTE_MATCH_PROGRESS_SHARE);

            zip.putDirectoryProgressed(runDirectory, "client-overrides", path -> {
                String relativePath = path.replace(File.separatorChar, '/');
                if (filesInManifest.contains(relativePath)) {
                    return false;
                }
                return Modpack.acceptFile(path, blackList, whitelist);
            }, progress -> updateProgress(REMOTE_MATCH_PROGRESS_SHARE
                    + progress * (1.0 - REMOTE_MATCH_PROGRESS_SHARE)));

            String gameVersion = repository.getGameVersion(instanceId)
                    .orElseThrow(() -> new IOException("Cannot parse the version of " + instanceId));
            LibraryAnalyzer analyzer = LibraryAnalyzer.analyze(repository.getResolvedInstanceManifest(instanceId), gameVersion);

            Map<String, String> dependencies = new HashMap<>();
            dependencies.put("minecraft", gameVersion);

            analyzer.getVersion(FORGE).ifPresent(forgeVersion ->
                    dependencies.put("forge", forgeVersion));
            analyzer.getVersion(NEO_FORGE).ifPresent(neoForgeVersion ->
                    dependencies.put("neoforge", neoForgeVersion));
            analyzer.getVersion(FABRIC).ifPresent(fabricVersion ->
                    dependencies.put("fabric-loader", fabricVersion));
            analyzer.getVersion(QUILT).ifPresent(quiltVersion ->
                    dependencies.put("quilt-loader", quiltVersion));

            ModrinthManifest manifest = new ModrinthManifest(
                    "minecraft",
                    1,
                    info.getVersion(),
                    info.getName(),
                    info.getDescription(),
                    files,
                    dependencies
            );

            zip.putTextFile(JsonUtils.GSON.toJson(manifest), "modrinth.index.json");
            updateProgress(1.0);
        }
    }

    public static final ModpackExportInfo.Options OPTION = new ModpackExportInfo.Options()
            .requireNoCreateRemoteFiles()
            .requireSkipCurseForgeRemoteFiles();
}

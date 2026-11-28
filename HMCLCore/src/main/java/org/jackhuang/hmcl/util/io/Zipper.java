/*
 * Hello Minecraft! Launcher
 * Copyright (C) 2020  huangyuhui <huanghongxun2008@126.com> and contributors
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

import org.jackhuang.hmcl.util.function.ExceptionalPredicate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleConsumer;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipOutputStream;

/**
 * Non thread-safe
 *
 * @author huangyuhui
 */
public final class Zipper implements Closeable {

    /// Extensions whose payload is already compressed, so deflating them again only burns CPU.
    private static final Set<String> PRECOMPRESSED_EXTENSIONS = Set.of(
            "jar", "zip", "mrpack", "7z", "gz", "xz", "zst", "br",
            "png", "jpg", "jpeg", "gif", "webp", "apng",
            "ogg", "mp3", "mp4", "m4a", "webm");

    private final ZipOutputStream zos;
    private final byte[] buffer = new byte[IOUtils.DEFAULT_BUFFER_SIZE];
    private final Set<String> entryNames;

    public Zipper(Path zipFile) throws IOException {
        this(zipFile, false);
    }

    public Zipper(Path zipFile, boolean allowDuplicateEntry) throws IOException {
        this.zos = new ZipOutputStream(Files.newOutputStream(zipFile), StandardCharsets.UTF_8);
        // Modpacks are dominated by jars and textures that are already deflated, so the default level
        // trades a lot of CPU for almost no size reduction.
        this.zos.setLevel(Deflater.BEST_SPEED);
        this.entryNames = allowDuplicateEntry ? new HashSet<>() : null;
    }

    /// Returns whether the entry path carries a payload that is already compressed.
    ///
    /// @param path the entry path, using either separator
    /// @return `true` if the path ends with a known precompressed extension
    private static boolean isPrecompressed(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0)
            return false;
        return PRECOMPRESSED_EXTENSIONS.contains(path.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    /// Selects the deflate level for the entry about to be written.
    ///
    /// A precompressed payload is written as *DEFLATED with zero compression*, which stays a valid
    /// zip entry without the size/CRC precomputation that `ZipEntry#STORED` requires. The level must
    /// be set before `putNextEntry`, and it persists across entries, so it is reapplied every time.
    ///
    /// @param path the entry path that determines the level
    private void applyCompressionLevel(String path) {
        zos.setLevel(isPrecompressed(path) ? Deflater.NO_COMPRESSION : Deflater.BEST_SPEED);
    }

    private static String normalize(String path) {
        path = path.replace('\\', '/');
        if (path.startsWith("/"))
            path = path.substring(1);
        if (path.endsWith("/"))
            path = path.substring(0, path.length() - 1);
        return path;
    }

    private ZipEntry newEntry(String name) throws IOException {
        if (entryNames == null || name.endsWith("/") || entryNames.add(name))
            return new ZipEntry(name);

        for (int i = 1; i < 10; i++) {
            String newName = name + "." + i;
            if (entryNames.add(newName)) {
                return new ZipEntry(newName);
            }
        }

        throw new ZipException("duplicate entry: " + name);
    }

    private static String resolve(String dir, String file) {
        if (dir.isEmpty()) return file;
        if (file.isEmpty()) return dir;
        return dir + "/" + file;
    }

    @Override
    public void close() throws IOException {
        zos.close();
    }

    /**
     * Compress all the files in sourceDir
     *
     * @param source    the file in basePath to be compressed
     * @param targetDir the path of the directory in this zip file.
     */
    public void putDirectory(Path source, String targetDir) throws IOException {
        putDirectory(source, targetDir, null);
    }

    /**
     * Compress all the files in sourceDir
     *
     * @param source    the file in basePath to be compressed
     * @param targetDir the path of the directory in this zip file.
     * @param filter    returns false if you do not want that file or directory
     */
    public void putDirectory(Path source, String targetDir, ExceptionalPredicate<String, IOException> filter) throws IOException {
        String root = normalize(targetDir);
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (".DS_Store".equals(file.getFileName().toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                String relativePath = normalize(source.relativize(file).normalize().toString());
                if (filter != null && !filter.test(relativePath)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                putFile(file, resolve(root, relativePath));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                String relativePath = normalize(source.relativize(dir).normalize().toString());
                if (filter != null && !filter.test(relativePath)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                try {
                    zos.putNextEntry(new ZipEntry(resolve(root, relativePath) + "/"));
                    zos.closeEntry();
                } catch (ZipException ignored) {
                    // Directory already exists
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /// Compress all the files in sourceDir, reporting byte-weighted progress.
    ///
    /// The filter is evaluated once per entry during the initial scan and its decisions are reused
    /// while writing. Filters are allowed to have side effects (the modpack export tasks use them to
    /// accumulate manifest entries), so evaluating them twice would duplicate that work.
    ///
    /// @param source       the directory to be compressed
    /// @param targetDir    the path of the directory in this zip file
    /// @param filter       returns false to skip a file or directory, or null to accept all
    /// @param onProgressed receives progress from 0.0 to 1.0 as entries are written
    public void putDirectoryProgressed(Path source, String targetDir,
                                       @Nullable ExceptionalPredicate<String, IOException> filter,
                                       DoubleConsumer onProgressed) throws IOException {
        Map<Path, Long> entries = new LinkedHashMap<>();
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (".DS_Store".equals(file.getFileName().toString()))
                    return FileVisitResult.SKIP_SUBTREE;
                String relativePath = normalize(source.relativize(file).normalize().toString());
                if (filter != null && !filter.test(relativePath))
                    return FileVisitResult.SKIP_SUBTREE;
                entries.put(file, Math.max(1L, attrs.size()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                String relativePath = normalize(source.relativize(dir).normalize().toString());
                if (filter != null && !filter.test(relativePath))
                    return FileVisitResult.SKIP_SUBTREE;
                entries.put(dir, 0L);
                return FileVisitResult.CONTINUE;
            }
        });

        String root = normalize(targetDir);
        long total = entries.values().stream().mapToLong(Long::longValue).sum();
        long completed = 0;
        onProgressed.accept(0.0);
        for (Map.Entry<Path, Long> entry : entries.entrySet()) {
            String relativePath = normalize(source.relativize(entry.getKey()).normalize().toString());
            putFile(entry.getKey(), resolve(root, relativePath));
            if (entry.getValue() > 0) {
                completed += entry.getValue();
                // An all-directory tree yields total == 0; report completion for the written entries.
                onProgressed.accept(total == 0 ? 1.0 : (double) completed / total);
            }
        }
        onProgressed.accept(1.0);
    }

    public void putFile(Path file, String path) throws IOException {
        path = normalize(path);

        BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);

        ZipEntry entry = newEntry(attrs.isDirectory() ? path + "/" : path);
        entry.setCreationTime(attrs.creationTime());
        entry.setLastAccessTime(attrs.lastAccessTime());
        entry.setLastModifiedTime(attrs.lastModifiedTime());

        if (attrs.isDirectory()) {
            try {
                zos.putNextEntry(entry);
                zos.closeEntry();
            } catch (ZipException ignored) {
                // Directory already exists
            }
        } else {
            try (InputStream input = Files.newInputStream(file)) {
                applyCompressionLevel(path);
                zos.putNextEntry(entry);
                IOUtils.copyTo(input, zos, buffer);
                zos.closeEntry();
            }
        }
    }

    public void putStream(InputStream in, String path) throws IOException {
        path = normalize(path);
        applyCompressionLevel(path);
        zos.putNextEntry(newEntry(path));
        IOUtils.copyTo(in, zos, buffer);
        zos.closeEntry();
    }

    public OutputStream putStream(String path) throws IOException {
        String entryName = normalize(path);
        applyCompressionLevel(entryName);
        zos.putNextEntry(newEntry(entryName));
        return new OutputStream() {
            public void write(int b) throws IOException {
                zos.write(b);
            }

            public void write(@NotNull byte[] b) throws IOException {
                zos.write(b);
            }

            public void write(@NotNull byte[] b, int off, int len) throws IOException {
                zos.write(b, off, len);
            }

            public void flush() throws IOException {
                zos.flush();
            }

            public void close() throws IOException {
                zos.closeEntry();
            }
        };
    }

    public void putLines(Stream<String> lines, String path) throws IOException {
        path = normalize(path);
        applyCompressionLevel(path);
        zos.putNextEntry(newEntry(path));

        try {
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(zos));
            lines.forEachOrdered(line -> {
                try {
                    writer.write(line);
                    writer.write('\n');
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            writer.flush();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        } finally {
            zos.closeEntry();
        }
    }

    public void putTextFile(String text, String path) throws IOException {
        putTextFile(text, StandardCharsets.UTF_8, path);
    }

    public void putTextFile(String text, Charset encoding, String path) throws IOException {
        path = normalize(path);
        applyCompressionLevel(path);
        zos.putNextEntry(newEntry(path));
        zos.write(text.getBytes(encoding));
        zos.closeEntry();
    }
}

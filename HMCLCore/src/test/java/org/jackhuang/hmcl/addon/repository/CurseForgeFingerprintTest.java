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
package org.jackhuang.hmcl.addon.repository;

import org.jackhuang.hmcl.util.MurmurHash2;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/// Verifies the streaming CurseForge fingerprint matches the previous in-memory calculation.
@NotNullByDefault
public final class CurseForgeFingerprintTest {

    /// Reference implementation: the whitespace-stripped byte array hashed in one call.
    ///
    /// This mirrors the code `calculateFingerprint` replaced, so a mismatch means CurseForge
    /// matching would break for every addon.
    private static long referenceFingerprint(Path file) throws IOException {
        ByteArrayOutputStream filtered = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        try (var stream = Files.newInputStream(file)) {
            int len;
            while ((len = stream.read(buffer, 0, buffer.length)) != -1) {
                for (int i = 0; i < len; i++) {
                    byte b = buffer[i];
                    if (b != 0x9 && b != 0xa && b != 0xd && b != 0x20)
                        filtered.write(b);
                }
            }
        }

        byte[] bytes = filtered.toByteArray();
        return Integer.toUnsignedLong(MurmurHash2.hash32(bytes, bytes.length, 1));
    }

    /// Confirms both implementations agree on data whose whitespace crosses buffer boundaries.
    @Test
    public void streamingMatchesReference(@TempDir Path dir) throws IOException {
        Random random = new Random(20260814L);

        for (int size : new int[]{0, 1, 3, 4, 5, 1023, 1024, 1025, 4097, 1 << 20}) {
            byte[] data = new byte[size];
            random.nextBytes(data);
            // Scatter whitespace, including at the 1 MiB streaming buffer boundary.
            for (int i = 0; i < data.length; i += 7) {
                data[i] = switch (i % 4) {
                    case 0 -> 0x9;
                    case 1 -> 0xa;
                    case 2 -> 0xd;
                    default -> 0x20;
                };
            }

            Path file = dir.resolve("data-" + size);
            Files.write(file, data);

            assertEquals(referenceFingerprint(file), CurseForgeRemoteAddonRepository.calculateFingerprint(file),
                    "size=" + size);
        }
    }

    /// Confirms a file consisting only of whitespace hashes as empty input.
    @Test
    public void whitespaceOnlyFileHashesEmptyInput(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("blank.bin");
        Files.write(file, new byte[]{0x9, 0xa, 0xd, 0x20, 0x20, 0xa});

        assertEquals(Integer.toUnsignedLong(MurmurHash2.hash32(new byte[0], 0, 1)),
                CurseForgeRemoteAddonRepository.calculateFingerprint(file));
    }
}

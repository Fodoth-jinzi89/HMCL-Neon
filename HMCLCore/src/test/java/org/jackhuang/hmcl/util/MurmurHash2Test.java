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
package org.jackhuang.hmcl.util;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.zip.Checksum;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/// Verifies the streaming MurmurHash2 checksum agrees with the array-based implementation.
@NotNullByDefault
public final class MurmurHash2Test {

    /// Confirms the streaming checksum matches `hash32(byte[], int, int)` for random data.
    ///
    /// The seeded array overload is the reference: CurseForge fingerprints produced by the
    /// streaming path must be byte-for-byte identical to the ones the old in-memory path produced.
    @Test
    public void streamingMatchesArrayForAllRemainders() {
        Random random = new Random(20260814L);

        for (int length = 0; length < 512; length++) {
            byte[] data = new byte[length];
            random.nextBytes(data);

            for (int seed : new int[]{0, 1, 0x9747b28c}) {
                int expected = MurmurHash2.hash32(data, data.length, seed);
                Checksum checksum = MurmurHash2.hash32(data.length, seed);
                checksum.update(data, 0, data.length);

                assertEquals(Integer.toUnsignedLong(expected), checksum.getValue(),
                        "length=" + length + ", seed=" + seed);
            }
        }
    }

    /// Confirms splitting the input at arbitrary boundaries does not change the result.
    @Test
    public void streamingIsIndependentOfUpdateBoundaries() {
        Random random = new Random(6281360L);
        byte[] data = new byte[4096];
        random.nextBytes(data);

        long expected = Integer.toUnsignedLong(MurmurHash2.hash32(data, data.length, 1));
        for (int chunk : new int[]{1, 2, 3, 4, 5, 7, 64, 1023, 4096}) {
            Checksum checksum = MurmurHash2.hash32(data.length, 1);
            for (int offset = 0; offset < data.length; offset += chunk) {
                int length = Math.min(chunk, data.length - offset);
                checksum.update(data, offset, length);
            }
            assertEquals(expected, checksum.getValue(), "chunk=" + chunk);
        }
    }

    /// Confirms byte-at-a-time updates agree with a bulk update.
    @Test
    public void singleByteUpdatesMatchBulkUpdate() {
        Random random = new Random(4597L);
        byte[] data = new byte[97];
        random.nextBytes(data);

        Checksum byteWise = MurmurHash2.hash32(data.length, 1);
        for (byte b : data) {
            byteWise.update(b);
        }

        Checksum bulk = MurmurHash2.hash32(data.length, 1);
        bulk.update(data, 0, data.length);

        assertEquals(bulk.getValue(), byteWise.getValue());
    }

    /// Confirms a value is rejected until the declared number of bytes has arrived.
    @Test
    public void rejectsIncompleteAndExcessInput() {
        Checksum checksum = MurmurHash2.hash32(4, 1);

        checksum.update(new byte[]{1, 2}, 0, 2);
        assertThrows(IllegalStateException.class, checksum::getValue);

        checksum.update(new byte[]{3, 4}, 0, 2);
        assertEquals(Integer.toUnsignedLong(MurmurHash2.hash32(new byte[]{1, 2, 3, 4}, 4, 1)), checksum.getValue());

        checksum.update(5);
        assertThrows(IllegalStateException.class, checksum::getValue);

        checksum.reset();
        checksum.update(new byte[]{1, 2, 3, 4}, 0, 4);
        assertEquals(Integer.toUnsignedLong(MurmurHash2.hash32(new byte[]{1, 2, 3, 4}, 4, 1)), checksum.getValue());
    }

    /// Confirms a negative declared length is rejected.
    @Test
    public void rejectsNegativeLength() {
        assertThrows(IllegalArgumentException.class, () -> MurmurHash2.hash32(-1L, 1));
    }
}

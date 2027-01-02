package com.zkmdeobf;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The search for an unknown string-decryptor seed must not pick among candidates. */
class SaltSearchTest {

    @Test
    void acceptsTheOnlyReadableCandidate() {
        int[] salt = solve(encrypt("hello", 0), encrypt("\u0001\u0002\u0003\u0004\u0005", 1));
        assertNotNull(salt);
        assertArrayEquals(new int[]{0}, salt);
    }

    @Test
    void refusesWhenTwoCandidatesReadDifferently() {
        // The second candidate scores lower but still passes as text.
        assertNull(solve(encrypt("hello", 0), encrypt("abcdefghi\u0001", 1)));
    }

    @Test
    void acceptsCandidatesThatDecryptToTheSameText() {
        int[] salt = solve(encrypt("hello", 0), encrypt("hello", 1));
        assertNotNull(salt);
        assertEquals(1, salt.length);
    }

    /** One call site {@code decrypt(0, 0, seed)}, so candidate seed i reads table entry i. */
    private static int[] solve(String... table) {
        StringRecovery.Decryptor d = new StringRecovery.Decryptor();
        d.shuffle = new int[256];
        StringRecovery.Site site = new StringRecovery.Site("m()V", 0, 0, 1, null, null);
        return StringRecovery.solveSalt(List.of(site), d, List.of(table));
    }

    /** Inverse of {@link LookupRecovery#innerDecrypt} for an all-zero shuffle table. */
    private static String encrypt(String plain, int key) {
        int[] k = {key & 255, (key >> 8) & 255};
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < plain.length(); i++) {
            char c = plain.charAt(i);
            out.append((char) (c ^ k[i % 2]));
            k[i % 2] = (((k[i % 2] >>> 3) | (k[i % 2] << 5)) ^ c) & 255;
        }
        return out.toString();
    }
}

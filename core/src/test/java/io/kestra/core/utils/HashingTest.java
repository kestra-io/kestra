package io.kestra.core.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HashingTest {

    @Test
    void sha256HexOfBytesIsTheSameAsOfItsUtf8String() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hashing.sha256Hex("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    void shouldReturnConsistentHashString() {
        assertEquals(Hashing.hashToString("random"), "52a21b70c71a4e7819b310ddc9f83874");
    }

    @Test
    void shouldReturnSha256HexDigest() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hashing.sha256Hex("abc"));
    }

    @Test
    void shouldReturnConsistentHashLong() {
        assertEquals(Hashing.hashToLong("random"), 8668895776616456786L);
    }

    @Test
    void shouldReturnConsistentHashStringForMultipleValues() {
        // Values are joined without a separator, so ("ran", "dom") equals ("random")
        assertEquals("52a21b70c71a4e7819b310ddc9f83874", Hashing.hashToString("ran", "dom"));
        assertEquals(Hashing.hashToString("random"), Hashing.hashToString("ran", "dom"));
        // Different orderings produce different hashes
        assertNotEquals(Hashing.hashToString("foo", "bar"), Hashing.hashToString("bar", "foo"));
    }

    @Test
    void shouldNotCountLineEndingsAndTrailingBlankLinesInANormalizedHash() {
        // Given
        String unix = "id: hello\nnamespace: company\n";
        String windows = "id: hello\r\nnamespace: company\r\n\r\n";

        // When
        String fromUnix = Hashing.normalizedSha256Hex(unix);
        String fromWindows = Hashing.normalizedSha256Hex(windows);

        // Then
        assertEquals(fromUnix, fromWindows);
        assertEquals(Hashing.sha256Hex("id: hello\nnamespace: company"), fromUnix);
        assertNotEquals(Hashing.sha256Hex(unix), Hashing.sha256Hex(windows));
    }
}
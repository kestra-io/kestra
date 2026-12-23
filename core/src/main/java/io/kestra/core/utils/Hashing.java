package io.kestra.core.utils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import java.util.HexFormat;
import org.apache.commons.lang3.StringUtils;

import com.google.common.hash.HashCode;

/**
 * Utilities for hashing.
 */
public final class Hashing {

    /**
     * Returns a consistent hash value for the given input, using
     * a non-cryptographic hash function.
     *
     * @param value the value to be hashed.
     * @return the string hash value.
     */
    public static String hashToString(final String value) {
        return getHashString(value).toString();
    }

    /**
     * Returns a consistent hash value for the given input strings, using
     * a non-cryptographic hash function.
     * Each string will be concatenated before hashing.
     *
     * @param values the values to be hashed.
     * @return the string hash value.
     */
    public static String hashToString(final String... values) {
        return getHashString(StringUtils.join(values)).toString();
    }

    /**
     * Returns a consistent hash value for the given input, using
     * a non-cryptographic hash function.
     *
     * @param value the value to be hashed.
     * @return the long hash value.
     */
    public static long hashToLong(final String value) {
        return getHashString(value).asLong();
    }

    /**
     * Hashes the given value using SHA-512 algorithm.
     *
     * @param value the value to be hashed.
     * @param salt an optional salt to be added to the value.
     * @return the digest.
     */
    public static byte[] sha512Hash(final byte[] value, byte[] salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            if (salt != null && salt.length > 0) {
                md.update(salt);
            }
            return md.digest(value);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Returns the lowercase hex SHA-256 digest of the UTF-8 bytes of the given value.
     */
    public static String sha256Hex(final String value) {
        return sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Returns the lowercase hex SHA-256 digest of the given bytes.
     */
    public static String sha256Hex(final byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Same as {@link #sha256Hex(String)} for a YAML source: line endings and trailing blank lines are not a change.
     */
    public static String normalizedSha256Hex(final String yaml) {
        return sha256Hex(yaml.replace("\r\n", "\n").stripTrailing());
    }

    public static String encodeBytesToHex(final byte[] bytes) {
        return HashCode.fromBytes(bytes).toString();
    }

    public static byte[] decodeHexToBytes(final String value) {
        return HashCode.fromString(value).asBytes();
    }

    private static HashCode getHashString(String value) {
        return com.google.common.hash.Hashing.murmur3_128().hashString(value, StandardCharsets.UTF_8);
    }
}

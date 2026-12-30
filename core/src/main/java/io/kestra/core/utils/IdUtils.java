package io.kestra.core.utils;

import java.nio.charset.StandardCharsets;
import java.util.StringJoiner;
import java.util.UUID;

import com.google.common.hash.HashFunction;
import com.google.common.hash.Hashing;

@SuppressWarnings({ "deprecation" })
abstract public class IdUtils {
    private static final HashFunction HASH_FUNCTION = Hashing.md5();
    private static final char ID_SEPARATOR = '|';
    private static final char ROUTING_KEY_SEPARATOR = '_';

    public static String create() {
        return Base62Encoder.createId();
    }

    public static String from(String from) {
        return Base62Encoder.encode(
            UUID.nameUUIDFromBytes(
                HASH_FUNCTION.hashString(from, StandardCharsets.UTF_8).asBytes()
            )
        );
    }

    /**
     * Builds an identity key, such as a database key or a document id, from its parts, skipping null ones.
     * Parts are joined with {@code |}, which no tenant, namespace or entity id accepts, so distinct entities get distinct keys.
     */
    public static String fromParts(String... parts) {
        return fromPartsAndSeparator(ID_SEPARATOR, parts);
    }

    /**
     * Builds a key that routes a message or picks a vnode, skipping null parts.
     * The result must stay the same across versions, or a message already queued would be routed elsewhere;
     * it is not unique, so it must never be used as an identity.
     */
    public static String routingKeyFromParts(String... parts) {
        return fromPartsAndSeparator(ROUTING_KEY_SEPARATOR, parts);
    }

    public static String fromPartsAndSeparator(char separator, String... parts) {
        StringJoiner sj = new StringJoiner(String.valueOf(separator));
        for (String str : parts) {
            if (str != null) {
                sj.add(str);
            }
        }
        return sj.toString();
    }
}

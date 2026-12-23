package io.kestra.core.storages.kv;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.kestra.core.exceptions.ResourceExpiredException;
import io.kestra.core.models.FetchVersion;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.storages.StorageContext;

import io.micronaut.data.model.Pageable;

/**
 * Service interface for accessing the files attached to a namespace Key-Value store.
 */
public interface KVStore {

    /**
     * Gets the namespace attached to this K/V store.
     *
     * @return The namespace id.
     */
    String namespace();

    default URI storageUri(String key) {
        return this.storageUri(key, 1);
    }

    default URI storageUri(String key, int version) {
        return this.storageUri(key, namespace(), version);
    }

    default URI storageUri(String key, String namespace, int version) {
        String fileName = kvFileName(key, version);
        return URI.create(StorageContext.KESTRA_PROTOCOL + StorageContext.kvPrefix(namespace) + (fileName.isEmpty() ? fileName : ("/" + fileName)));
    }

    static String kvFileName(String key, int version) {
        return key == null ? "" : (key + ".ion") + (version > 1 ? (".v" + version) : "");
    }

    /**
     * Puts the given K/V entry.
     *
     * @param key The entry key - cannot be {@code null}.
     * @param value The entry value - cannot be {@code null}.
     * @throws IOException if an error occurred while executing the operation on the K/V store.
     */
    default void put(String key, KVValueAndMetadata value) throws IOException {
        put(key, value, true);
    }

    /**
     * Puts the given K/V entry.
     *
     * @param key The entry key - cannot be {@code null}.
     * @param value The entry value - cannot be {@code null}.
     * @param overwrite Specifies whether to overwrite the existing value.
     * @throws IOException if an error occurred while executing the operation on the K/V store.
     */
    void put(String key, KVValueAndMetadata value, boolean overwrite) throws IOException;

    /**
     * Finds the entry value for the given key.
     *
     * @param key The entry key - cannot be {@code null}.
     * @return The {@link KVValue}, otherwise {@link Optional#empty()} if no entry exist for the given key.
     * @throws IOException if an error occurred while executing the operation on the K/V store.
     * @throws ResourceExpiredException if the entry expired.
     */
    Optional<KVValue> getValue(String key) throws IOException, ResourceExpiredException;

    /**
     * Deletes the K/V store entry for the given key.
     *
     * @param key The entry key.
     * @throws IOException if an error occurred while executing the operation on the K/V store.
     */
    boolean delete(String key) throws IOException;

    /**
     * Purge the provided KV entries.
     */
    Integer purge(List<KVEntry> kvToDelete) throws IOException;

    default ArrayListTotal<KVEntry> list() throws IOException {
        return this.list(Pageable.UNPAGED);
    }

    default ArrayListTotal<KVEntry> list(Pageable pageable) throws IOException {
        return this.list(pageable, Collections.emptyList());
    }

    default ArrayListTotal<KVEntry> list(Pageable pageable, List<QueryFilter> queryFilters) throws IOException {
        return this.list(pageable, queryFilters, false, false, FetchVersion.LATEST);
    }

    /**
     * Lists all the K/V store entries.
     *
     * @return The list of {@link KVEntry}.
     * @throws IOException if an error occurred while executing the operation on the K/V store.
     */
    ArrayListTotal<KVEntry> list(Pageable pageable, List<QueryFilter> queryFilters, boolean allowDeleted, boolean allowExpired, FetchVersion fetchBehavior) throws IOException;

    /**
     * Lists all the K/V store entries, expired or not.
     *
     * @return The list of all {@link KVEntry}.
     * @throws IOException if an error occurred while executing the operation on the K/V store.
     */
    List<KVEntry> listAll() throws IOException;

    /**
     * Finds the K/V store entry for the given key.
     *
     * @return The {@link KVEntry} or {@link Optional#empty()} if entry exists or the entry expired.
     * @throws IOException if an error occurred while executing the operation on the K/V store.
     */
    Optional<KVEntry> get(String key) throws IOException;

    /**
     * Resolves the key whose current value is stored at the given internal storage URI of this K/V store, such as
     * {@code kestra:///company/team/_kv/my-key.ion.v2}, from its metadata only.
     *
     * @throws IllegalArgumentException if the URI is not a value of this K/V store.
     * @throws FileNotFoundException if the URI does not hold the current version of an entry that is neither deleted
     *         nor expired.
     */
    default String getKeyFromStorageUri(URI storageUri) throws IOException {
        if (!StorageContext.isInKvStore(namespace(), storageUri)) {
            throw new IllegalArgumentException(
                "Cannot read '%s' through the K/V store of namespace '%s': it is not one of its values.".formatted(storageUri, namespace())
            );
        }
        String storagePath = StorageContext.canonicalPath(storageUri.getPath());
        Matcher matcher = STORAGE_FILE_NAME.matcher(storagePath.substring(storagePath.lastIndexOf('/') + 1));
        if (matcher.matches() && KEY_VALIDATOR_PATTERN.matcher(matcher.group(1)).matches()) {
            String key = matcher.group(1);
            int version = matcher.group(2) == null ? 1 : Integer.parseInt(matcher.group(2));
            boolean isCurrentValue = storageUri(key, version).getPath().equals(storagePath)
                && get(key)
                    .filter(entry -> entry.version() == version)
                    .filter(entry -> entry.expirationDate() == null || Instant.now().isBefore(entry.expirationDate()))
                    .isPresent();
            if (isCurrentValue) {
                return key;
            }
        }
        throw new FileNotFoundException(
            "No current value of the K/V store of namespace '%s' is stored at '%s'.".formatted(namespace(), storageUri)
        );
    }

    /**
     * Checks whether a K/V entry exists for the given key.
     *
     * @param key The entry key.
     * @return {@code true} of an entry exists.
     * @throws IOException if an error occurred while executing the operation on the K/V store.
     */
    default boolean exists(String key) throws IOException {
        return get(key).isPresent();
    }

    /**
     * Finds a KV entry with associated metadata for a given key.
     *
     * @param key the KV entry key.
     * @return an optional of {@link KVValueAndMetadata}.
     *
     * @throws UncheckedIOException if an error occurred while executing the operation on the K/V store.
     */
    default Optional<KVValueAndMetadata> findMetadataAndValue(final String key) throws UncheckedIOException {
        try {
            return get(key).flatMap(entry ->
            {
                try {
                    return getValue(entry.key()).map(current -> new KVValueAndMetadata(new KVMetadata(entry.description(), entry.expirationDate()), current.value()));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                } catch (ResourceExpiredException e) {
                    return Optional.empty();
                }
            }
            );
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    Pattern STORAGE_FILE_NAME = Pattern.compile("(.+)\\.ion(?:\\.v([1-9]\\d{0,8}))?");
    Pattern KEY_VALIDATOR_PATTERN = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]*");

    /**
     * Static helper method for validating a K/V entry key.
     *
     * @param key the key to validate.
     */
    static void validateKey(final String key) {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("Key cannot be null or empty");
        }

        if (!KEY_VALIDATOR_PATTERN.matcher(key).matches()) {
            throw new IllegalArgumentException(
                "Key must start with an alphanumeric character (uppercase or lowercase) and can contain alphanumeric characters (uppercase or lowercase), dots (.), underscores (_), and hyphens (-) only."
            );
        }
    }
}

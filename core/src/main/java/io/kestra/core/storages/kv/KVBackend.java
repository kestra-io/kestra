package io.kestra.core.storages.kv;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.kestra.core.exceptions.ResourceExpiredException;
import io.kestra.core.storages.StorageContext;

import jakarta.annotation.Nullable;

/**
 * Persists the entries of the namespace K/V stores, keeping the metadata of an entry and its serialized value
 * together. An implementation decides where the entries live; {@link InternalKVStore} validates the keys and
 * serializes the values on top of it. Values are passed as streams, so an implementation relaying them is not
 * bound to hold a whole value in memory.
 */
public interface KVBackend {

    Pattern STORAGE_FILE_NAME = Pattern.compile("(.+)\\.ion(?:\\.v([1-9]\\d{0,8}))?");

    /**
     * Puts an entry whose value is already serialized.
     *
     * @param value the serialized value, read to its end and closed by the implementation.
     * @throws KVStoreException if the key exists and {@code overwrite} is {@code false}.
     */
    void put(String tenant, String namespace, String key, @Nullable KVMetadata metadata, InputStream value, boolean overwrite) throws IOException;

    /**
     * Gets the serialized value of an entry. An expired entry is deleted.
     *
     * @return the value, to be closed by the caller, or {@link Optional#empty()} if the entry does not exist or is deleted.
     * @throws ResourceExpiredException if the entry expired.
     */
    Optional<InputStream> getRawValue(String tenant, String namespace, String key) throws IOException, ResourceExpiredException;

    /**
     * Gets the metadata stored with the current revision of an entry, for what {@link KVEntry} does not carry.
     *
     * @return the metadata, or {@link Optional#empty()} if the entry does not exist or the backend does not keep it.
     */
    default Optional<KVMetadata> getMetadata(String tenant, String namespace, String key) throws IOException {
        return Optional.empty();
    }

    /**
     * @return the entry, or {@link Optional#empty()} if it does not exist or is deleted.
     */
    Optional<KVEntry> get(String tenant, String namespace, String key) throws IOException;

    /**
     * Resolves the key whose current value is stored at the given internal storage URI of the K/V store of a
     * namespace, such as {@code kestra:///company/team/_kv/my-key.ion.v2}, from its metadata only.
     *
     * @throws IllegalArgumentException if the URI is not a value of the K/V store of the namespace.
     * @throws java.io.FileNotFoundException if the URI does not hold the current revision of an entry that is
     *         neither deleted nor expired.
     */
    default String getKeyFromStorageUri(String tenant, String namespace, URI storageUri) throws IOException {
        if (!StorageContext.isInKvStore(namespace, storageUri)) {
            throw new IllegalArgumentException(
                "Cannot read '%s' through the K/V store of namespace '%s': it is not one of its values.".formatted(storageUri, namespace)
            );
        }
        String storagePath = StorageContext.canonicalPath(storageUri.getPath());
        String fileName = storagePath.substring(storagePath.lastIndexOf('/') + 1);
        FileNotFoundException notFound = new FileNotFoundException(
            "No current value of the K/V store of namespace '%s' is stored at '%s'.".formatted(namespace, storageUri)
        );

        Matcher matcher = STORAGE_FILE_NAME.matcher(fileName);
        if (!matcher.matches() || !KVStore.KEY_VALIDATOR_PATTERN.matcher(matcher.group(1)).matches()) {
            throw notFound;
        }
        String key = matcher.group(1);
        int revision = matcher.group(2) == null ? 1 : Integer.parseInt(matcher.group(2));
        if (!KVStore.storageUri(key, namespace, revision).getPath().equals(storagePath)
            || !get(tenant, namespace, key).map(entry -> entry.revision() == revision).orElse(false)) {
            throw notFound;
        }
        return key;
    }

    /**
     * Opens the current value of the key resolved by {@link #getKeyFromStorageUri(String, String, URI)}.
     */
    default InputStream getRawValueFromStorageUri(String tenant, String namespace, URI storageUri) throws IOException {
        String key = getKeyFromStorageUri(tenant, namespace, storageUri);
        try {
            return getRawValue(tenant, namespace, key).orElseThrow(() -> new FileNotFoundException(
                "No current value of the K/V store of namespace '%s' is stored at '%s'.".formatted(namespace, storageUri)
            ));
        } catch (ResourceExpiredException e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    /**
     * @return the non-expired, non-deleted entries of the namespace.
     */
    List<KVEntry> list(String tenant, String namespace) throws IOException;

    /**
     * @return {@code true} if an entry was deleted, {@code false} if there was none.
     */
    boolean delete(String tenant, String namespace, String key) throws IOException;
}

package io.kestra.core.storages.kv;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import io.kestra.core.exceptions.ResourceExpiredException;
import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.runners.KVMetadataStateStore;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.storages.StorageObject;
import io.kestra.core.utils.FileUtils;

import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.utils.Rethrow.throwFunction;

/**
 * The default {@link KVBackend}: the metadata goes to the {@link KVMetadataStateStore}, and the value to the
 * internal storage, under a file of its own per put that the metadata names.
 */
@Slf4j
@Singleton
public class StorageKVBackend implements KVBackend {

    private final StorageInterface storage;
    private final KVMetadataStateStore kvMetadataStateStore;

    @Inject
    public StorageKVBackend(StorageInterface storage, KVMetadataStateStore kvMetadataStateStore) {
        this.storage = storage;
        this.kvMetadataStateStore = kvMetadataStateStore;
    }

    @Override
    public void put(String tenant, String namespace, String key, @Nullable KVMetadata metadata, InputStream value, boolean overwrite) throws IOException {
        try (value) {
            if (!overwrite && get(tenant, namespace, key).isPresent()) {
                throw new KVStoreException(
                    String.format(
                        "Cannot set value for key '%s'. Key already exists and `overwrite` is set to `false`.", key
                    )
                );
            }

            // The value goes first under a name of its own: the metadata save is what publishes it, so a failed write never hides the previous value.
            URI written = this.storage.put(
                tenant, namespace, KVStore.valueUri(namespace, KVStore.uniqueValueFileName(key)), new StorageObject(
                    new KVValueAndMetadata(metadata, null).metadataAsMap(),
                    value
                )
            );
            PersistedKvMetadata saved;
            try {
                saved = this.kvMetadataStateStore.save(
                    PersistedKvMetadata.builder()
                        .tenantId(tenant)
                        .namespace(namespace)
                        .name(key)
                        .description(Optional.ofNullable(metadata).map(KVMetadata::getDescription).orElse(null))
                        .expirationDate(Optional.ofNullable(metadata).map(KVMetadata::getExpirationDate).orElse(null))
                        .deleted(false)
                        .valueFile(FileUtils.getFileName(written))
                        .build()
                );
            } catch (RuntimeException e) {
                deleteValueIfUnpublished(tenant, namespace, key, written, e);
                throw e;
            }
            moveToLegacyValueFileIfNotRecorded(tenant, namespace, written, saved);
        }
    }

    @Override
    public Optional<InputStream> getRawValue(String tenant, String namespace, String key) throws IOException, ResourceExpiredException {
        Optional<PersistedKvMetadata> maybeMetadata = this.kvMetadataStateStore.findByName(tenant, namespace, key);

        if (maybeMetadata.isPresent()) {
            PersistedKvMetadata metadata = maybeMetadata.get();
            if (metadata.isDeleted()) {
                return Optional.empty();
            }
            if (isExpired(metadata)) {
                this.delete(tenant, namespace, key);
                throw new ResourceExpiredException("The requested value has expired");
            }
        }

        return readValueFile(tenant, namespace, key, maybeMetadata, uri -> this.storage.get(tenant, namespace, uri));
    }

    @Override
    public Optional<KVMetadata> getMetadata(String tenant, String namespace, String key) throws IOException {
        Optional<PersistedKvMetadata> maybeMetadata = this.kvMetadataStateStore.findByName(tenant, namespace, key);
        if (maybeMetadata.map(PersistedKvMetadata::isDeleted).orElse(false)) {
            return Optional.empty();
        }

        return readValueFile(tenant, namespace, key, maybeMetadata, uri -> new KVMetadata(this.storage.getAttributes(tenant, namespace, uri).getMetadata()));
    }

    @Override
    public Optional<KVEntry> get(String tenant, String namespace, String key) throws IOException {
        Optional<PersistedKvMetadata> maybeMetadata = this.kvMetadataStateStore.findByName(tenant, namespace, key);
        if (maybeMetadata.isEmpty() || maybeMetadata.get().isDeleted() || isExpired(maybeMetadata.get())) {
            return Optional.empty();
        }

        return Optional.of(KVEntry.from(maybeMetadata.get()));
    }

    @Override
    public List<KVEntry> list(String tenant, String namespace) throws IOException {
        return this.kvMetadataStateStore.find(tenant, namespace)
            .stream()
            .map(throwFunction(KVEntry::from))
            .toList();
    }

    @Override
    public boolean delete(String tenant, String namespace, String key) throws IOException {
        Optional<PersistedKvMetadata> maybeMetadata = this.kvMetadataStateStore.findByName(tenant, namespace, key);
        if (maybeMetadata.map(PersistedKvMetadata::isDeleted).orElse(true)) {
            return false;
        }

        this.kvMetadataStateStore.delete(maybeMetadata.get());
        return true;
    }

    // A controller older than valueFile drops it from the saved row, so the value must sit where that row's legacy name points.
    private void moveToLegacyValueFileIfNotRecorded(String tenant, String namespace, URI written, PersistedKvMetadata saved) throws IOException {
        if (saved.getValueFile() == null) {
            this.storage.move(tenant, namespace, written, KVStore.valueUri(namespace, saved.valueFileName()));
        }
    }

    // The save may have committed before failing, its reply lost: only a current row naming another file proves the value unpublished.
    private void deleteValueIfUnpublished(String tenant, String namespace, String key, URI written, RuntimeException cause) {
        try {
            if (!isCurrentValueFile(tenant, namespace, key, written)) {
                deleteValueFile(tenant, namespace, written);
            }
        } catch (IOException | RuntimeException e) {
            cause.addSuppressed(e);
        }
    }

    private boolean isCurrentValueFile(String tenant, String namespace, String key, URI written) throws IOException {
        String writtenFileName = FileUtils.getFileName(written);
        return this.kvMetadataStateStore.findByName(tenant, namespace, key)
            .map(PersistedKvMetadata::getValueFile)
            .filter(writtenFileName::equals)
            .isPresent();
    }

    private void deleteValueFile(String tenant, String namespace, URI written) throws IOException {
        this.storage.delete(tenant, namespace, written);
        URI metadataUri = URI.create(written.getPath() + ".metadata");
        if (this.storage.exists(tenant, namespace, metadataUri)) {
            this.storage.delete(tenant, namespace, metadataUri);
        }
    }

    private <T> Optional<T> readValueFile(String tenant, String namespace, String key, Optional<PersistedKvMetadata> maybeMetadata, ValueFileReader<T> reader) throws IOException {
        if (maybeMetadata.isEmpty()) {
            try {
                return Optional.of(reader.read(KVStore.storageUri(key, namespace, 1)));
            } catch (FileNotFoundException e) {
                return Optional.empty();
            }
        }

        String valueFile = maybeMetadata.get().valueFileName();
        try {
            return Optional.of(reader.read(KVStore.valueUri(namespace, valueFile)));
        } catch (FileNotFoundException e) {
            log.warn("The value of the KV key '{}' in namespace '{}' is missing from storage at '{}', the key is read as missing.", key, namespace, valueFile);
            return Optional.empty();
        }
    }

    private static boolean isExpired(PersistedKvMetadata metadata) {
        return Optional.ofNullable(metadata.getExpirationDate()).map(Instant.now()::isAfter).orElse(false);
    }

    @FunctionalInterface
    private interface ValueFileReader<T> {
        T read(URI uri) throws IOException;
    }
}

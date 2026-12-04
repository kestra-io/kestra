package io.kestra.core.storages.kv;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import io.kestra.core.exceptions.ResourceExpiredException;
import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.runners.KVMetadataStateStore;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.storages.StorageObject;

import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.utils.Rethrow.throwFunction;

/**
 * The default {@link KVBackend}: the metadata goes to the {@link KVMetadataStateStore}, and the value to the
 * internal storage, under one file per revision.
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

            PersistedKvMetadata saved = this.kvMetadataStateStore.save(
                PersistedKvMetadata.builder()
                    .tenantId(tenant)
                    .namespace(namespace)
                    .name(key)
                    .description(Optional.ofNullable(metadata).map(KVMetadata::getDescription).orElse(null))
                    .expirationDate(Optional.ofNullable(metadata).map(KVMetadata::getExpirationDate).orElse(null))
                    .deleted(false)
                    .build()
            );
            this.storage.put(
                tenant, namespace, KVStore.storageUri(key, namespace, saved.getRevision()), new StorageObject(
                    new KVValueAndMetadata(metadata, null).metadataAsMap(),
                    value
                )
            );
        }
    }

    @Override
    public Optional<InputStream> getRawValue(String tenant, String namespace, String key) throws IOException, ResourceExpiredException {
        Optional<PersistedKvMetadata> maybeMetadata = this.kvMetadataStateStore.findByName(tenant, namespace, key);

        int revision = maybeMetadata.map(PersistedKvMetadata::getRevision).orElse(1);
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

        return readExistingRevision(tenant, namespace, key, revision, candidate -> this.storage.get(tenant, namespace, KVStore.storageUri(key, namespace, candidate)));
    }

    @Override
    public Optional<KVMetadata> getMetadata(String tenant, String namespace, String key) throws IOException {
        Optional<PersistedKvMetadata> maybeMetadata = this.kvMetadataStateStore.findByName(tenant, namespace, key);
        if (maybeMetadata.map(PersistedKvMetadata::isDeleted).orElse(false)) {
            return Optional.empty();
        }

        int revision = maybeMetadata.map(PersistedKvMetadata::getRevision).orElse(1);
        return readExistingRevision(
            tenant, namespace, key, revision,
            candidate -> new KVMetadata(this.storage.getAttributes(tenant, namespace, KVStore.storageUri(key, namespace, candidate)).getMetadata())
        );
    }

    @Override
    public Optional<KVEntry> get(String tenant, String namespace, String key) throws IOException {
        Optional<PersistedKvMetadata> maybeMetadata = this.kvMetadataStateStore.findByName(tenant, namespace, key);
        if (!maybeMetadata.map(StorageKVBackend::isActive).orElse(false)) {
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

    /**
     * Reads the given revision, falling back to the most recent lower revision that exists in storage
     * when the metadata is ahead of the storage (a put is in flight, or its write failed).
     * The fallback stops at the first lower revision that is deleted or expired, which must never be served again.
     */
    private <T> Optional<T> readExistingRevision(String tenant, String namespace, String key, int revision, RevisionReader<T> reader) throws IOException {
        for (int candidate = revision; candidate >= 1; candidate--) {
            if (candidate != revision && !isActiveRevision(tenant, namespace, key, candidate)) {
                return Optional.empty();
            }
            try {
                T value = reader.read(candidate);
                if (candidate != revision) {
                    log.warn(
                        "KV '{}' revision {} is missing from storage in namespace '{}' (metadata/storage drift); serving the latest available revision {} instead.",
                        key, revision, namespace, candidate
                    );
                }
                return Optional.of(value);
            } catch (FileNotFoundException e) {
                // keep looking at lower revisions
            }
        }
        return Optional.empty();
    }

    private boolean isActiveRevision(String tenant, String namespace, String key, int revision) throws IOException {
        return this.kvMetadataStateStore.findByName(tenant, namespace, key, revision)
            .map(StorageKVBackend::isActive)
            .orElse(false);
    }

    @FunctionalInterface
    private interface RevisionReader<T> {
        T read(int revision) throws IOException;
    }

    private static boolean isActive(PersistedKvMetadata metadata) {
        return !metadata.isDeleted() && !isExpired(metadata);
    }

    private static boolean isExpired(PersistedKvMetadata metadata) {
        return Optional.ofNullable(metadata.getExpirationDate()).map(Instant.now()::isAfter).orElse(false);
    }
}

package io.kestra.core.storages;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.ResourceExpiredException;
import io.kestra.core.repositories.KvMetadataRepositoryInterface;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.kv.InternalKVStore;
import io.kestra.core.storages.kv.KVEntry;
import io.kestra.core.storages.kv.KVMetadata;
import io.kestra.core.storages.kv.KVStore;
import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.storages.kv.KVValue;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.IdUtils;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class InternalKVStoreTest {
    private static final Instant date = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    private static final Map<String, Object> complexValue = Map.of("some", "complex", "object", Map.of("with", "nested", "values", date));
    static final String TEST_KV_KEY = "my-key";

    @Inject
    private StorageInterface storageInterface;

    @Inject
    private KvMetadataRepositoryInterface kvMetadataRepository;

    @Test
    void shouldRejectWritesButNotReadsGivenNamespaceWithAnEmptySegment() throws IOException {
        InternalKVStore kv = new InternalKVStore(MAIN_TENANT, "team.", storageInterface, kvMetadataRepository);

        Assertions.assertThrows(IllegalArgumentException.class, () -> kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "value")));
        Assertions.assertThrows(IllegalArgumentException.class, () -> kv.putRaw(TEST_KV_KEY, null, "value".getBytes()));
        assertThat(kv.list()).isEmpty();
    }

    @Test
    void list() throws IOException, InterruptedException {
        Instant now = Instant.now();
        InternalKVStore kv = kv();

        assertThat(kv.list().size()).isZero();

        String description = "myDescription";
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(description, Duration.ofMinutes(5)), complexValue));
        kv.put("my-second-key", new KVValueAndMetadata(new KVMetadata(null, Duration.ofMinutes(10)), complexValue));
        kv.put("expired-key", new KVValueAndMetadata(new KVMetadata(null, Duration.ofMillis(1)), complexValue));
        Thread.sleep(2);
        List<KVEntry> list = kv.list();
        assertThat(list.size()).isEqualTo(2);

        list.forEach(kvEntry ->
        {
            assertThat(kvEntry.creationDate()).isCloseTo(now, within(1, ChronoUnit.SECONDS));
            assertThat(kvEntry.updateDate()).isCloseTo(now, within(1, ChronoUnit.SECONDS));
        });

        Map<String, KVEntry> map = list.stream().collect(Collectors.toMap(KVEntry::key, Function.identity()));
        // Check that we don't list expired keys
        assertThat(map.size()).isEqualTo(2);

        KVEntry myKeyValue = map.get(TEST_KV_KEY);
        assertThat(
            myKeyValue.creationDate().plus(Duration.ofMinutes(4)).isBefore(myKeyValue.expirationDate()) &&
                myKeyValue.creationDate().plus(Duration.ofMinutes(6)).isAfter(myKeyValue.expirationDate())
        ).isTrue();
        assertThat(myKeyValue.description()).isEqualTo(description);

        KVEntry mySecondKeyValue = map.get("my-second-key");
        assertThat(
            mySecondKeyValue.creationDate().plus(Duration.ofMinutes(9)).isBefore(mySecondKeyValue.expirationDate()) &&
                mySecondKeyValue.creationDate().plus(Duration.ofMinutes(11)).isAfter(mySecondKeyValue.expirationDate())
        ).isTrue();
        assertThat(mySecondKeyValue.description()).isNull();
    }

    @Test
    void listAll() throws IOException {
        Instant now = Instant.now();
        InternalKVStore kv = kv();

        assertThat(kv.list().size()).isZero();

        String description = "myDescription";
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(description, Duration.ofMinutes(5)), complexValue));
        kv.put("key-without-expiration", new KVValueAndMetadata(new KVMetadata(null, (Duration) null), complexValue));
        kv.put("expired-key", new KVValueAndMetadata(new KVMetadata(null, Duration.ofMillis(1)), complexValue));

        List<KVEntry> list = kv.listAll();
        assertThat(list.size()).isEqualTo(3);

        list.forEach(kvEntry ->
        {
            assertThat(kvEntry.creationDate()).isCloseTo(now, within(1, ChronoUnit.SECONDS));
            assertThat(kvEntry.updateDate()).isCloseTo(now, within(1, ChronoUnit.SECONDS));
        });

        List<String> keys = list.stream().map(KVEntry::key).toList();
        assertThat(keys).containsExactlyInAnyOrder(TEST_KV_KEY, "key-without-expiration", "expired-key");
    }

    @Test
    void put() throws IOException {
        // Given
        final InternalKVStore kv = kv();

        // When
        Instant before = Instant.now();
        String description = "myDescription";
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(description, Duration.ofMinutes(5)), complexValue));

        // Then
        StorageObject withMetadata = storageInterface.getWithMetadata(MAIN_TENANT, kv.namespace(), URI.create("/" + kv.namespace().replace(".", "/") + "/_kv/my-key.ion"));
        String valueFile = new String(withMetadata.inputStream().readAllBytes());
        Instant expirationDate = Instant.parse(withMetadata.metadata().get("expirationDate"));
        assertThat(expirationDate.isAfter(before.plus(Duration.ofMinutes(4))) && expirationDate.isBefore(before.plus(Duration.ofMinutes(6)))).isTrue();
        assertThat(valueFile).isEqualTo(JacksonMapper.ofIon().writeValueAsString(complexValue));
        assertThat(withMetadata.metadata().get("description")).isEqualTo(description);

        // Re-When
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Duration.ofMinutes(10)), "some-value"));

        // Then
        withMetadata = storageInterface.getWithMetadata(MAIN_TENANT, kv.namespace(), URI.create("/" + kv.namespace().replace(".", "/") + "/_kv/my-key.ion.v2"));
        valueFile = new String(withMetadata.inputStream().readAllBytes());
        expirationDate = Instant.parse(withMetadata.metadata().get("expirationDate"));
        assertThat(expirationDate.isAfter(before.plus(Duration.ofMinutes(9))) && expirationDate.isBefore(before.plus(Duration.ofMinutes(11)))).isTrue();
        assertThat(valueFile).isEqualTo("\"some-value\"");
    }

    @Test
    void should_delete_with_metadata() throws IOException {
        final InternalKVStore kv = kv();

        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata("description", Duration.ofMinutes(5)), complexValue));
        URI uri = kv.storageUri(TEST_KV_KEY);
        URI metadataURI = URI.create(uri.getPath() + ".metadata");
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), uri)).isTrue();
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), metadataURI)).isTrue();

        boolean deleted = kv.delete(TEST_KV_KEY);
        assertTrue(deleted);
        // We keep files to be able to restore them later (version will be kept in metadata and to actually delete files a purge should be done)
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), uri)).isTrue();
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), metadataURI)).isTrue();
    }

    @Test
    void should_delete_without_metadata() throws IOException {
        final InternalKVStore kv = kv();

        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, complexValue));
        URI uri = kv.storageUri(TEST_KV_KEY);
        URI metadataURI = URI.create(uri.getPath() + ".metadata");
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), uri)).isTrue();
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), metadataURI)).isFalse();

        boolean deleted = kv.delete(TEST_KV_KEY);
        assertTrue(deleted);
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), uri)).isTrue();
    }

    @Test
    void shouldResolveTheKeyOfAStorageUriOnlyWhenItHoldsTheCurrentValueOfALiveEntry() throws IOException {
        final InternalKVStore kv = kv();
        kv.put("replaced", new KVValueAndMetadata(null, "old"));
        kv.put("replaced", new KVValueAndMetadata(null, "new"));
        kv.put("deleted", new KVValueAndMetadata(null, "gone"));
        kv.delete("deleted");
        kv.put("expired", new KVValueAndMetadata(new KVMetadata(null, Instant.now().minusSeconds(1)), "stale"));
        URI untracked = kv.storageUri("untracked");
        storageInterface.put(MAIN_TENANT, kv.namespace(), untracked, new ByteArrayInputStream("written to the storage directly".getBytes()));

        kv.put("dotted.ion", new KVValueAndMetadata(null, "dotted"));

        assertThat(kv.getKeyFromStorageUri(kv.storageUri("replaced", 2))).isEqualTo("replaced");
        assertThat(kv.getKeyFromStorageUri(kv.storageUri("dotted.ion"))).isEqualTo("dotted.ion");
        List<URI> notCurrentValues = List.of(
            kv.storageUri("replaced"),
            kv.storageUri("deleted"),
            kv.storageUri("expired"),
            URI.create(kv.storageUri("replaced") + ".v1"),
            URI.create(kv.storageUri("replaced") + ".v99999999999"),
            kv.storageUri("_invalid-key"),
            untracked
        );
        for (URI notCurrent : notCurrentValues) {
            assertThatThrownBy(() -> kv.getKeyFromStorageUri(notCurrent)).isInstanceOf(FileNotFoundException.class);
        }
    }

    @Test
    void shouldGetGivenEntryWithNullValue() throws IOException, ResourceExpiredException {
        // Given
        final InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Duration.ofMinutes(5)), null));

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value).isEqualTo(Optional.of(new KVValue(null)));
    }

    @Test
    void shouldGetGivenEntryWithComplexValue() throws IOException, ResourceExpiredException {
        // Given
        final InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Duration.ofMinutes(5)), complexValue));

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value.get()).isEqualTo(new KVValue(complexValue));
    }

    @Test
    void shouldGetEmptyGivenNonExistingKey() throws IOException, ResourceExpiredException {
        // Given
        final InternalKVStore kv = kv();

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value.isEmpty()).isTrue();
    }

    @Test
    void shouldThrowGivenExpiredEntry() throws IOException {
        // Given
        final InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Duration.ofNanos(1)), complexValue));

        // When
        Assertions.assertThrows(ResourceExpiredException.class, () -> kv.getValue(TEST_KV_KEY));
    }

    @Test
    void shouldGetKVValueAndMetadata() throws IOException {
        // Given
        final InternalKVStore kv = kv();
        KVValueAndMetadata val = new KVValueAndMetadata(new KVMetadata(null, Duration.ofMinutes(5)), complexValue);
        kv.put(TEST_KV_KEY, val);

        // When
        Optional<KVValueAndMetadata> result = kv.findMetadataAndValue(TEST_KV_KEY);

        // Then
        Assertions.assertEquals(val.value(), result.get().value());
        Assertions.assertEquals(val.metadata().getDescription(), result.get().metadata().getDescription());
        Assertions.assertEquals(val.metadata().getExpirationDate().truncatedTo(ChronoUnit.MILLIS), result.get().metadata().getExpirationDate().truncatedTo(ChronoUnit.MILLIS));
    }

    @Test
    void getShouldStillWorkWithoutMetadata() throws IOException, ResourceExpiredException {
        // Given
        InternalKVStore kv = kv();
        String key = IdUtils.create();
        URI kvStorageUri = URI.create(StorageContext.KESTRA_PROTOCOL + StorageContext.kvPrefix(kv.namespace()) + "/" + key + ".ion");
        String value = "someValue";
        KVValueAndMetadata kvValueAndMetadata = new KVValueAndMetadata(new KVMetadata("some description", Instant.now().plus(Duration.ofMinutes(5))), value);
        storageInterface.put(
            TenantService.MAIN_TENANT, kv.namespace(), kvStorageUri, new StorageObject(
                kvValueAndMetadata.metadataAsMap(),
                new ByteArrayInputStream(JacksonMapper.ofIon().writeValueAsBytes(kvValueAndMetadata.value()))
            )
        );

        // When
        Optional<KVValue> result = kv.getValue(key);

        // Then
        assertThat(result.isPresent()).isTrue();
        assertThat(result.get().value()).isEqualTo(value);
    }

    @Test
    void illegalKey() {
        InternalKVStore kv = kv();
        String expectedErrorMessage = "Key must start with an alphanumeric character (uppercase or lowercase) and can contain alphanumeric characters (uppercase or lowercase), dots (.), underscores (_), and hyphens (-) only.";

        IllegalArgumentException illegalArgumentException = Assertions.assertThrows(IllegalArgumentException.class, () -> KVStore.validateKey("a/b"));
        assertThat(illegalArgumentException.getMessage()).isEqualTo(expectedErrorMessage);
        illegalArgumentException = Assertions.assertThrows(IllegalArgumentException.class, () -> kv.getValue("a/b"));
        assertThat(illegalArgumentException.getMessage()).isEqualTo(expectedErrorMessage);
        illegalArgumentException = Assertions.assertThrows(IllegalArgumentException.class, () -> kv.put("a/b", new KVValueAndMetadata(new KVMetadata(null, Duration.ofMinutes(5)), "content")));
        assertThat(illegalArgumentException.getMessage()).isEqualTo(expectedErrorMessage);
        illegalArgumentException = Assertions.assertThrows(IllegalArgumentException.class, () -> kv.delete("a/b"));
        assertThat(illegalArgumentException.getMessage()).isEqualTo(expectedErrorMessage);

        Assertions.assertDoesNotThrow(() -> KVStore.validateKey("AN_UPPER.CASE-key"));
    }

    @Test
    void should_purge_entries() throws IOException {
        InternalKVStore kv = kv();
        String key = IdUtils.create();

        kv.put(key, new KVValueAndMetadata(null, "value1"));
        kv.put(key, new KVValueAndMetadata(null, "value2"));
        kv.put(key, new KVValueAndMetadata(null, "value3"));

        kv.purge(
            List.of(
                new KVEntry(kv.namespace(), key, 1, null, Instant.now(), Instant.now(), null),
                new KVEntry(kv.namespace(), key, 3, null, Instant.now(), Instant.now(), null)
            )
        );

        List<KVEntry> kvEntries = kv.listAll();
        assertThat(kvEntries).hasSize(1);
        assertThat(kvEntries.getFirst().version()).isEqualTo(2);
    }

    @Test
    void putRawShouldPreserveStringValue() throws IOException, ResourceExpiredException {
        // Given - simulate backup/restore: put a value, read it raw, then putRaw into a new store
        InternalKVStore source = kv();
        InternalKVStore target = kv();

        String stringValue = "/in";
        source.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata("desc", Duration.ofMinutes(5)), stringValue));

        // When - simulate backup read + restore write
        String rawValue = source.getRawValue(TEST_KV_KEY).orElseThrow();
        target.putRaw(TEST_KV_KEY, new KVMetadata("desc", Duration.ofMinutes(5)), rawValue.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // Then - value should be identical after roundtrip
        Optional<KVValue> result = target.getValue(TEST_KV_KEY);
        assertThat(result).isPresent();
        assertThat(result.get().value()).isEqualTo(stringValue);
    }

    @Test
    void putRawShouldPreserveComplexValue() throws IOException, ResourceExpiredException {
        // Given
        InternalKVStore source = kv();
        InternalKVStore target = kv();

        source.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, (Duration) null), complexValue));

        // When
        String rawValue = source.getRawValue(TEST_KV_KEY).orElseThrow();
        target.putRaw(TEST_KV_KEY, new KVMetadata(null, (Duration) null), rawValue.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // Then
        Optional<KVValue> result = target.getValue(TEST_KV_KEY);
        assertThat(result).isPresent();
        assertThat(result.get().value()).isEqualTo(complexValue);
    }

    @Test
    void putRawShouldPreserveNumericValue() throws IOException, ResourceExpiredException {
        // Given
        InternalKVStore source = kv();
        InternalKVStore target = kv();

        source.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, (Duration) null), 42));

        // When
        String rawValue = source.getRawValue(TEST_KV_KEY).orElseThrow();
        target.putRaw(TEST_KV_KEY, new KVMetadata(null, (Duration) null), rawValue.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // Then
        Optional<KVValue> result = target.getValue(TEST_KV_KEY);
        assertThat(result).isPresent();
        assertThat(result.get().value()).isEqualTo(42);
    }

    @Test
    void shouldFallBackToPreviousVersionWhenLatestVersionFileIsMissing() throws Exception {
        // Given
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "previous"));
        saveMetadataWithoutValue(kv);

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value).isPresent();
        assertThat(value.get().value()).isEqualTo("previous");
    }

    @Test
    void shouldFallBackToTheLatestExistingVersionWhenSeveralVersionFilesAreMissing() throws Exception {
        // Given
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "oldest"));
        saveMetadataWithoutValue(kv);
        saveMetadataWithoutValue(kv);

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value).isPresent();
        assertThat(value.get().value()).isEqualTo("oldest");
    }

    @Test
    void shouldReturnNothingWhenTheOnlyVersionFileIsMissing() throws Exception {
        // Given
        InternalKVStore kv = kv();
        saveMetadataWithoutValue(kv);

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value).isEmpty();
    }

    @Test
    void shouldReturnNothingGivenDeletedEntry() throws Exception {
        // Given
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "deleted"));
        kv.delete(TEST_KV_KEY);

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value).isEmpty();
    }

    @Test
    void shouldReturnNewValueWhenKeyIsPutAgainAfterDelete() throws Exception {
        // Given
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "deleted"));
        kv.delete(TEST_KV_KEY);
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "new"));

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value).isPresent();
        assertThat(value.get().value()).isEqualTo("new");
    }

    @Test
    void shouldNotFallBackToAnExpiredPreviousVersion() throws Exception {
        // Given
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Instant.now().minusSeconds(60)), "expired"));
        saveMetadataWithoutValue(kv);

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value).isEmpty();
    }

    @Test
    void shouldNotFallBackToADeletedPreviousVersion() throws Exception {
        // Given
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "deleted"));
        kv.delete(TEST_KV_KEY);
        saveMetadataWithoutValue(kv);

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value).isEmpty();
    }

    @Test
    void shouldNotFallBackBeyondADeletedVersion() throws Exception {
        // Given
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "oldest"));
        kv.delete(TEST_KV_KEY);
        saveMetadataWithoutValue(kv);
        saveMetadataWithoutValue(kv);

        // When
        Optional<KVValue> value = kv.getValue(TEST_KV_KEY);

        // Then
        assertThat(value).isEmpty();
    }

    @Test
    void putWithoutOverwriteShouldSucceedOnExpiredKey() throws IOException, ResourceExpiredException {
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Instant.now().minus(1, ChronoUnit.HOURS)), "old"), false);

        assertThat(kv.get(TEST_KV_KEY)).isEmpty();
        assertThat(kv.exists(TEST_KV_KEY)).isFalse();

        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Duration.ofMinutes(5)), "new"), false);
        assertThat(kv.getValue(TEST_KV_KEY)).contains(new KVValue("new"));
    }

    private void saveMetadataWithoutValue(InternalKVStore kv) {
        kvMetadataRepository.save(PersistedKvMetadata.builder()
            .tenantId(MAIN_TENANT)
            .namespace(kv.namespace())
            .name(TEST_KV_KEY)
            .deleted(false)
            .build());
    }

    private InternalKVStore kv() {
        final String namespaceId = "io.kestra." + IdUtils.create();
        return new InternalKVStore(MAIN_TENANT, namespaceId, storageInterface, kvMetadataRepository);
    }
}

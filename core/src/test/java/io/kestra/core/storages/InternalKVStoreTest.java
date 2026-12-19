package io.kestra.core.storages;

import java.io.ByteArrayInputStream;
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
import io.kestra.core.models.FetchVersion;
import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.repositories.KvMetadataRepositoryInterface;
import io.kestra.core.runners.KVMetadataStateStore;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.KVStoreService;
import io.kestra.core.storages.kv.InternalKVStore;
import io.kestra.core.storages.kv.KVEntry;
import io.kestra.core.storages.kv.KVMetadata;
import io.kestra.core.storages.kv.KVStore;
import io.kestra.core.storages.kv.KVValue;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.IdUtils;

import io.micronaut.data.model.Pageable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

@MicronautTest
class InternalKVStoreTest {
    private static final Instant date = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    private static final Map<String, Object> complexValue = Map.of("some", "complex", "object", Map.of("with", "nested", "values", date));
    static final String TEST_KV_KEY = "my-key";

    @Inject
    private StorageInterface storageInterface;

    @Inject
    private KVMetadataStateStore kvMetadataStateStore;

    @Inject
    private KVStoreService storeService;

    @Inject
    private KvMetadataRepositoryInterface kvMetadataRepository;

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
    void put() throws IOException {
        // Given
        final InternalKVStore kv = kv();

        // When
        Instant before = Instant.now();
        String description = "myDescription";
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(description, Duration.ofMinutes(5)), complexValue));

        // Then
        StorageObject withMetadata = storageInterface.getWithMetadata(MAIN_TENANT, kv.namespace(), valueUri(kv, TEST_KV_KEY));
        String valueFile = new String(withMetadata.inputStream().readAllBytes());
        Instant expirationDate = Instant.parse(withMetadata.metadata().get("expirationDate"));
        assertThat(expirationDate.isAfter(before.plus(Duration.ofMinutes(4))) && expirationDate.isBefore(before.plus(Duration.ofMinutes(6)))).isTrue();
        assertThat(valueFile).isEqualTo(JacksonMapper.ofIon().writeValueAsString(complexValue));
        assertThat(withMetadata.metadata().get("description")).isEqualTo(description);

        // Re-When
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Duration.ofMinutes(10)), "some-value"));

        // Then
        withMetadata = storageInterface.getWithMetadata(MAIN_TENANT, kv.namespace(), valueUri(kv, TEST_KV_KEY));
        valueFile = new String(withMetadata.inputStream().readAllBytes());
        expirationDate = Instant.parse(withMetadata.metadata().get("expirationDate"));
        assertThat(expirationDate.isAfter(before.plus(Duration.ofMinutes(9))) && expirationDate.isBefore(before.plus(Duration.ofMinutes(11)))).isTrue();
        assertThat(valueFile).isEqualTo("\"some-value\"");
    }

    @Test
    void should_delete_with_metadata() throws IOException {
        final InternalKVStore kv = kv();

        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata("description", Duration.ofMinutes(5)), complexValue));
        URI uri = valueUri(kv, TEST_KV_KEY);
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
        URI uri = valueUri(kv, TEST_KV_KEY);
        URI metadataURI = URI.create(uri.getPath() + ".metadata");
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), uri)).isTrue();
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), metadataURI)).isFalse();

        boolean deleted = kv.delete(TEST_KV_KEY);
        assertTrue(deleted);
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), uri)).isTrue();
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
    void putWithoutOverwriteShouldSucceedOnExpiredKey() throws IOException, ResourceExpiredException {
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Instant.now().minus(1, ChronoUnit.HOURS)), "old"), false);

        assertThat(kv.get(TEST_KV_KEY)).isEmpty();
        assertThat(kv.exists(TEST_KV_KEY)).isFalse();

        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata(null, Duration.ofMinutes(5)), "new"), false);
        assertThat(kv.getValue(TEST_KV_KEY)).contains(new KVValue("new"));
    }

    @Test
    void shouldKeepPreviousValueWhenStorageWriteFails() throws IOException, ResourceExpiredException {
        // Given
        StorageInterface failingStorage = spy(storageInterface);
        InternalKVStore kv = new InternalKVStore(MAIN_TENANT, "io.kestra." + IdUtils.create(), failingStorage, kvMetadataStateStore);
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata("before", (Instant) null), "before"));
        doThrow(new IOException("Permission denied")).when(failingStorage).put(eq(MAIN_TENANT), eq(kv.namespace()), any(URI.class), any(StorageObject.class));

        // When
        assertThatThrownBy(() -> kv.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata("after", (Instant) null), "after"))).isInstanceOf(IOException.class);

        // Then
        assertThat(kv.getValue(TEST_KV_KEY).map(KVValue::value)).contains("before");
        assertThat(kv.get(TEST_KV_KEY).map(KVEntry::description)).contains("before");
    }

    @Test
    void shouldDeleteTheWrittenValueWhenTheMetadataSaveFails() throws IOException, ResourceExpiredException {
        // Given
        KVMetadataStateStore failingStateStore = spy(kvMetadataStateStore);
        InternalKVStore kv = new InternalKVStore(MAIN_TENANT, "io.kestra." + IdUtils.create(), storageInterface, failingStateStore);
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "before"));
        doThrow(new IllegalStateException("Database unavailable")).when(failingStateStore).save(any());

        // When
        assertThatThrownBy(() -> kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "after"))).isInstanceOf(IllegalStateException.class);

        // Then
        assertThat(kv.getValue(TEST_KV_KEY).map(KVValue::value)).contains("before");
        assertThat(storageInterface.list(MAIN_TENANT, kv.namespace(), KVStore.valueUri(kv.namespace(), "")))
            .extracting(FileAttributes::getFileName)
            .containsExactly(kv.get(TEST_KV_KEY).orElseThrow().valueFileName());
    }

    @Test
    void shouldKeepTheWrittenValueWhenTheMetadataSaveCommitsButItsReplyIsLost() throws IOException, ResourceExpiredException {
        // Given
        KVMetadataStateStore lostReplyStateStore = spy(kvMetadataStateStore);
        doAnswer(invocation ->
        {
            invocation.callRealMethod();
            throw new IllegalStateException("Connection reset");
        }).when(lostReplyStateStore).save(any());
        InternalKVStore kv = new InternalKVStore(MAIN_TENANT, "io.kestra." + IdUtils.create(), storageInterface, lostReplyStateStore);

        // When
        assertThatThrownBy(() -> kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "value"))).isInstanceOf(IllegalStateException.class);

        // Then
        assertThat(kv.getValue(TEST_KV_KEY).map(KVValue::value)).contains("value");
    }

    @Test
    void shouldKeepTheWrittenValueWhenTheKeyCannotBeReReadAfterAFailedSave() throws IOException {
        // Given
        KVMetadataStateStore unreachableStateStore = spy(kvMetadataStateStore);
        doThrow(new IllegalStateException("Controller unreachable")).when(unreachableStateStore).save(any());
        doThrow(new IllegalStateException("Controller unreachable")).when(unreachableStateStore).findByName(any(), any(), any());
        InternalKVStore kv = new InternalKVStore(MAIN_TENANT, "io.kestra." + IdUtils.create(), storageInterface, unreachableStateStore);

        // When
        assertThatThrownBy(() -> kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "value"))).isInstanceOf(IllegalStateException.class);

        // Then
        assertThat(storageInterface.list(MAIN_TENANT, kv.namespace(), KVStore.valueUri(kv.namespace(), ""))).hasSize(1);
    }

    @Test
    void shouldKeepValueAndMetadataOfTheSameWriterWhenPutsInterleave() throws IOException, ResourceExpiredException {
        // Given: writer A runs entirely between writer B's value write and B's metadata save
        KVMetadataStateStore interleavingStateStore = spy(kvMetadataStateStore);
        String namespace = "io.kestra." + IdUtils.create();
        InternalKVStore writerA = new InternalKVStore(MAIN_TENANT, namespace, storageInterface, kvMetadataStateStore);
        InternalKVStore writerB = new InternalKVStore(MAIN_TENANT, namespace, storageInterface, interleavingStateStore);
        doAnswer(invocation ->
        {
            writerA.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata("a", (Instant) null), "a"));
            return invocation.callRealMethod();
        }).when(interleavingStateStore).save(any());

        // When
        writerB.put(TEST_KV_KEY, new KVValueAndMetadata(new KVMetadata("b", (Instant) null), "b"));

        // Then
        assertThat(writerA.getValue(TEST_KV_KEY).map(KVValue::value)).contains("b");
        assertThat(writerA.get(TEST_KV_KEY).map(KVEntry::description)).contains("b");
    }

    @Test
    void shouldMoveTheValueToItsLegacyFileWhenTheControllerDropsValueFile() throws IOException, ResourceExpiredException {
        // Given: a controller that predates valueFile saves the row without it
        KVMetadataStateStore olderController = spy(kvMetadataStateStore);
        doAnswer(invocation -> kvMetadataStateStore.save(invocation.<PersistedKvMetadata> getArgument(0).toBuilder().valueFile(null).build()))
            .when(olderController).save(any());
        InternalKVStore kv = new InternalKVStore(MAIN_TENANT, "io.kestra." + IdUtils.create(), storageInterface, olderController);

        // When
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "first"));
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "second"));

        // Then
        assertThat(kv.getValue(TEST_KV_KEY).map(KVValue::value)).contains("second");
        assertThat(storageInterface.list(MAIN_TENANT, kv.namespace(), KVStore.valueUri(kv.namespace(), "")))
            .extracting(FileAttributes::getFileName)
            .containsExactlyInAnyOrder("my-key.ion", "my-key.ion.v2");
    }

    @Test
    void shouldReadAsMissingWhenTheValueFileOfTheCurrentRevisionIsMissing() throws IOException, ResourceExpiredException {
        // Given
        InternalKVStore kv = kv();
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "value"));
        storageInterface.delete(MAIN_TENANT, kv.namespace(), valueUri(kv, TEST_KV_KEY));

        // When / Then
        assertThat(kv.getValue(TEST_KV_KEY)).isEmpty();
    }

    @Test
    void shouldOverwriteALegacyRevisionAndKeepItsValueInTheHistory() throws IOException, ResourceExpiredException {
        // Given
        InternalKVStore kv = kv();
        kvMetadataRepository.save(PersistedKvMetadata.builder().tenantId(MAIN_TENANT).namespace(kv.namespace()).name(TEST_KV_KEY).build());
        storageInterface.put(MAIN_TENANT, kv.namespace(), kv.storageUri(TEST_KV_KEY), new ByteArrayInputStream(JacksonMapper.ofIon().writeValueAsBytes("legacy")));

        // When
        kv.put(TEST_KV_KEY, new KVValueAndMetadata(null, "new"));

        // Then
        assertThat(kv.getValue(TEST_KV_KEY).map(KVValue::value)).contains("new");
        PersistedKvMetadata legacyRevision = kvMetadataRepository.find(Pageable.UNPAGED, MAIN_TENANT, List.of(), true, true, FetchVersion.OLD).stream()
            .filter(row -> kv.namespace().equals(row.getNamespace()))
            .findFirst()
            .orElseThrow();
        assertThat(legacyRevision.valueFileName()).isEqualTo("my-key.ion");
        assertThat(storageInterface.exists(MAIN_TENANT, kv.namespace(), KVStore.valueUri(kv.namespace(), legacyRevision.valueFileName()))).isTrue();
    }

    private URI valueUri(InternalKVStore kv, String key) throws IOException {
        return KVStore.valueUri(kv.namespace(), kvMetadataStateStore.findByName(MAIN_TENANT, kv.namespace(), key).orElseThrow().valueFileName());
    }

    private InternalKVStore kv() {
        final String namespaceId = "io.kestra." + IdUtils.create();
        return new InternalKVStore(MAIN_TENANT, namespaceId, storageInterface, kvMetadataStateStore);
    }
}

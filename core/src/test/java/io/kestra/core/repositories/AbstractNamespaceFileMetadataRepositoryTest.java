package io.kestra.core.repositories;

import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.kestra.core.models.FetchVersion;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.namespaces.files.NamespaceFileMetadata;
import io.kestra.core.utils.TestsUtils;

import io.micronaut.data.model.Pageable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest(transactional = false)
public abstract class AbstractNamespaceFileMetadataRepositoryTest {
    @Inject
    protected NamespaceFileMetadataRepositoryInterface namespaceFileMetadataRepositoryInterface;

    @Test
    void findNamespaceFileMetadataByPath() throws IOException {
        String tenantId = TestsUtils.randomTenant();
        String namespace = TestsUtils.randomNamespace();
        String path = "test/ns/file";
        NamespaceFileMetadata metadata = NamespaceFileMetadata.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .path(path)
            .revision(1)
            .size(1L)
            .build();

        namespaceFileMetadataRepositoryInterface.save(metadata);

        namespaceFileMetadataRepositoryInterface.save(metadata.toBuilder().revision(2).build());

        Optional<NamespaceFileMetadata> found = namespaceFileMetadataRepositoryInterface.findByPath(
            tenantId,
            namespace,
            path
        );

        assertThat(found).isPresent();
        assertThat(found.get().getPath()).isEqualTo(path);
        assertThat(found.get().getRevision()).isEqualTo(2);
        assertThat(found.get().isLast()).isTrue();
        assertThat(found.get().isDeleted()).isFalse();
    }

    @Test
    void findByPathIsCaseSensitive() throws IOException {
        // Given: two namespace files whose paths differ only by case.
        // Paths map 1:1 to case-sensitive storage URIs, so they are two distinct files.
        String tenantId = TestsUtils.randomTenant();
        String namespace = TestsUtils.randomNamespace();

        NamespaceFileMetadata upperCase = NamespaceFileMetadata.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .path("/MyFile.sql")
            .size(1L)
            .build();
        NamespaceFileMetadata lowerCase = NamespaceFileMetadata.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .path("/myfile.sql")
            .size(1L)
            .build();

        // When: both are saved
        namespaceFileMetadataRepositoryInterface.save(upperCase);
        namespaceFileMetadataRepositoryInterface.save(lowerCase);

        // Then: each is stored as its own revision-1 file and lookups are case-sensitive.
        // On MySQL with a case-insensitive collation this fails: saving the second one is treated
        // as a new revision of the first, and findByPath returns the wrong row (see Pylon #2018).
        Optional<NamespaceFileMetadata> foundUpper = namespaceFileMetadataRepositoryInterface.findByPath(tenantId, namespace, "/MyFile.sql");
        Optional<NamespaceFileMetadata> foundLower = namespaceFileMetadataRepositoryInterface.findByPath(tenantId, namespace, "/myfile.sql");

        assertThat(foundUpper).isPresent();
        assertThat(foundUpper.get().getPath()).isEqualTo("/MyFile.sql");
        assertThat(foundUpper.get().getRevision()).isEqualTo(1);

        assertThat(foundLower).isPresent();
        assertThat(foundLower.get().getPath()).isEqualTo("/myfile.sql");
        assertThat(foundLower.get().getRevision()).isEqualTo(1);
    }

    @Test
    void deleteMetadata() throws IOException {
        String tenantId = TestsUtils.randomTenant();
        String namespace = TestsUtils.randomNamespace();
        String path = "test/ns/file";
        NamespaceFileMetadata metadata = NamespaceFileMetadata.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .path(path)
            .revision(1)
            .size(1L)
            .build();

        namespaceFileMetadataRepositoryInterface.save(metadata);

        Optional<NamespaceFileMetadata> found = namespaceFileMetadataRepositoryInterface.findByPath(
            tenantId,
            namespace,
            path
        );

        assertThat(found).isPresent();
        assertThat(found.get().getPath()).isEqualTo(path);
        assertThat(found.get().isLast()).isTrue();
        assertThat(found.get().isDeleted()).isFalse();
        Instant beforeDeleteUpdateDate = found.get().getUpdated();

        namespaceFileMetadataRepositoryInterface.delete(found.get());

        found = namespaceFileMetadataRepositoryInterface.findByPath(
            tenantId,
            namespace,
            path
        );

        assertThat(found).isPresent();
        assertThat(found.get().getPath()).isEqualTo(path);
        // Soft delete
        assertThat(found.get().getRevision()).isEqualTo(1);
        assertThat(found.get().isLast()).isTrue();
        assertThat(found.get().isDeleted()).isTrue();
        assertThat(found.get().getUpdated()).isAfter(beforeDeleteUpdateDate);
    }

    @Test
    void findWithVersionFilters() throws IOException {
        String tenantId = TestsUtils.randomTenant();
        String namespace = TestsUtils.randomNamespace();
        String path = "test/ns/file";
        NamespaceFileMetadata metadata = NamespaceFileMetadata.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .path(path)
            .size(1L)
            .build();

        assertThat(metadata.getRevision()).isNull();
        assertThat(namespaceFileMetadataRepositoryInterface.save(metadata).getRevision()).isEqualTo(1);
        // Resaving will increment version
        metadata = namespaceFileMetadataRepositoryInterface.save(metadata);
        assertThat(metadata.getRevision()).isEqualTo(2);

        assertThat(namespaceFileMetadataRepositoryInterface.find(Pageable.from(1, 1), tenantId, Collections.emptyList(), false).getTotal()).isEqualTo(1);
        assertThat(namespaceFileMetadataRepositoryInterface.find(Pageable.from(1, 1), tenantId, Collections.emptyList(), false, FetchVersion.ALL).getTotal()).isEqualTo(2);
        assertThat(namespaceFileMetadataRepositoryInterface.find(Pageable.from(1, 1), tenantId, Collections.emptyList(), true).getTotal()).isEqualTo(1);
        assertThat(namespaceFileMetadataRepositoryInterface.find(Pageable.from(1, 1), tenantId, Collections.emptyList(), true, FetchVersion.ALL).getTotal()).isEqualTo(2);

        namespaceFileMetadataRepositoryInterface.delete(metadata);

        ArrayListTotal<NamespaceFileMetadata> found = namespaceFileMetadataRepositoryInterface.find(Pageable.from(1, 1), tenantId, Collections.emptyList(), false);
        assertThat(found).hasSize(0);
        assertThat(found.getTotal()).isEqualTo(0);

        found = namespaceFileMetadataRepositoryInterface.find(Pageable.from(1, 1), tenantId, Collections.emptyList(), false, FetchVersion.ALL);
        assertThat(found.getTotal()).isEqualTo(1);
        assertThat(found.getFirst().getRevision()).isEqualTo(1);
        assertThat(found.getFirst().isDeleted()).isEqualTo(false);

        found = namespaceFileMetadataRepositoryInterface.find(Pageable.from(1, 1), tenantId, Collections.emptyList(), true);
        assertThat(found.getTotal()).isEqualTo(1);
        assertThat(found.getFirst().getRevision()).isEqualTo(2);
        assertThat(found.getFirst().isDeleted()).isEqualTo(true);

        found = namespaceFileMetadataRepositoryInterface.find(Pageable.from(1, 1), tenantId, Collections.emptyList(), true, FetchVersion.ALL);
        assertThat(found.getTotal()).isEqualTo(2);
    }

    private static Stream<Arguments> filtersSource() {
        String path = "/test/ns/file";

        NamespaceFileMetadata namespaceFileMetadataNamespace = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataNotNamespace = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataQuery = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataNotQuery = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataPath = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataNotPath = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataParentPath = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataParentNotPath = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataVersion = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataVersion2 = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataVersion3 = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataVersion4 = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataNotVersion = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataUpdated = nsFileMetadata(path);
        NamespaceFileMetadata namespaceFileMetadataNotUpdated = nsFileMetadata(path);
        return Stream.of(
            // region NAMESPACE
            Arguments.of(
                namespaceFileMetadataNamespace.getTenantId(),
                List.of(namespaceFileMetadataNamespace),
                List.of(QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(QueryFilter.Op.EQUALS).value(namespaceFileMetadataNamespace.getNamespace()).build()),
                List.of(namespaceFileMetadataNamespace.toBuilder().revision(1).last(true).build()),
                FetchVersion.ALL
            ),
            Arguments.of(
                namespaceFileMetadataNotNamespace.getTenantId(),
                List.of(namespaceFileMetadataNotNamespace),
                List.of(QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(QueryFilter.Op.NOT_EQUALS).value(namespaceFileMetadataNotNamespace.getNamespace()).build()),
                Collections.emptyList(),
                FetchVersion.ALL
            ),
            // endregion
            // region QUERY
            Arguments.of(
                namespaceFileMetadataQuery.getTenantId(),
                List.of(namespaceFileMetadataQuery),
                List.of(QueryFilter.builder().field(QueryFilter.Field.QUERY).operation(QueryFilter.Op.EQUALS).value("tes").build()),
                List.of(namespaceFileMetadataQuery.toBuilder().revision(1).last(true).build()),
                FetchVersion.ALL
            ),
            // endregion
            // region PATH
            Arguments.of(
                namespaceFileMetadataPath.getTenantId(),
                List.of(namespaceFileMetadataPath),
                List.of(QueryFilter.builder().field(QueryFilter.Field.PATH).operation(QueryFilter.Op.EQUALS).value("/test/ns/file").build()),
                List.of(namespaceFileMetadataPath.toBuilder().revision(1).last(true).build()),
                FetchVersion.ALL
            ),
            Arguments.of(
                namespaceFileMetadataNotPath.getTenantId(),
                List.of(namespaceFileMetadataNotPath),
                List.of(QueryFilter.builder().field(QueryFilter.Field.PATH).operation(QueryFilter.Op.NOT_EQUALS).value("/test/ns/file").build()),
                Collections.emptyList(),
                FetchVersion.ALL
            ),
            // endregion
            // region PARENT PATH
            Arguments.of(
                namespaceFileMetadataParentPath.getTenantId(),
                List.of(namespaceFileMetadataParentPath),
                List.of(QueryFilter.builder().field(QueryFilter.Field.PARENT_PATH).operation(QueryFilter.Op.EQUALS).value("/test/ns/").build()),
                List.of(namespaceFileMetadataParentPath.toBuilder().revision(1).last(true).build()),
                FetchVersion.ALL
            ),
            Arguments.of(
                namespaceFileMetadataParentNotPath.getTenantId(),
                List.of(namespaceFileMetadataParentNotPath),
                List.of(QueryFilter.builder().field(QueryFilter.Field.PARENT_PATH).operation(QueryFilter.Op.NOT_EQUALS).value("/test/ns/").build()),
                Collections.emptyList(),
                FetchVersion.ALL
            ),
            // endregion
            // region VERSION
            Arguments.of(
                namespaceFileMetadataVersion.getTenantId(),
                List.of(namespaceFileMetadataVersion, namespaceFileMetadataVersion),
                List.of(QueryFilter.builder().field(QueryFilter.Field.VERSION).operation(QueryFilter.Op.EQUALS).value(1).build()),
                List.of(namespaceFileMetadataVersion.toBuilder().revision(1).last(false).build()),
                FetchVersion.ALL
            ),
            Arguments.of(
                namespaceFileMetadataVersion2.getTenantId(),
                List.of(namespaceFileMetadataVersion2, namespaceFileMetadataVersion2),
                List.of(QueryFilter.builder().field(QueryFilter.Field.VERSION).operation(QueryFilter.Op.EQUALS).value(2).build()),
                List.of(namespaceFileMetadataVersion2.toBuilder().revision(2).last(true).build()),
                FetchVersion.ALL
            ),
            Arguments.of(
                namespaceFileMetadataVersion3.getTenantId(),
                List.of(namespaceFileMetadataVersion3, namespaceFileMetadataVersion3),
                Collections.emptyList(),
                List.of(namespaceFileMetadataVersion3.toBuilder().revision(2).last(true).build()),
                // FetchVersion null should default to latest
                null
            ),
            Arguments.of(
                namespaceFileMetadataVersion4.getTenantId(),
                List.of(namespaceFileMetadataVersion4, namespaceFileMetadataVersion4),
                Collections.emptyList(),
                List.of(namespaceFileMetadataVersion4.toBuilder().revision(1).last(false).build()),
                FetchVersion.OLD
            ),
            Arguments.of(
                namespaceFileMetadataNotVersion.getTenantId(),
                List.of(namespaceFileMetadataNotVersion, namespaceFileMetadataNotVersion),
                List.of(QueryFilter.builder().field(QueryFilter.Field.VERSION).operation(QueryFilter.Op.NOT_EQUALS).value(2).build()),
                List.of(namespaceFileMetadataNotVersion.toBuilder().revision(1).last(false).build()),
                FetchVersion.ALL
            ),
            // endregion
            // region UPDATED
            Arguments.of(
                namespaceFileMetadataUpdated.getTenantId(),
                List.of(namespaceFileMetadataUpdated),
                List.of(QueryFilter.builder().field(QueryFilter.Field.UPDATED).operation(QueryFilter.Op.GREATER_THAN_OR_EQUAL_TO).value(Instant.now()).build()),
                List.of(namespaceFileMetadataUpdated.toBuilder().revision(1).last(true).build()),
                FetchVersion.ALL
            ),
            Arguments.of(
                namespaceFileMetadataNotUpdated.getTenantId(),
                List.of(namespaceFileMetadataNotUpdated),
                List.of(QueryFilter.builder().field(QueryFilter.Field.UPDATED).operation(QueryFilter.Op.LESS_THAN_OR_EQUAL_TO).value(Instant.now()).build()),
                Collections.emptyList(),
                FetchVersion.ALL
            )
        // endregion
        );
    }

    private static NamespaceFileMetadata nsFileMetadata(String path) {
        return NamespaceFileMetadata.builder()
            .tenantId(TestsUtils.randomTenant())
            .namespace(TestsUtils.randomNamespace())
            .path(path)
            .size(1L)
            .last(false)
            .build();
    }

    @ParameterizedTest
    @MethodSource("filtersSource")
    void findWithFilters(String tenantId, List<NamespaceFileMetadata> initial, List<QueryFilter> queryFilters, List<NamespaceFileMetadata> expected, FetchVersion fetchVersion) {
        initial.forEach(namespaceFileMetadataRepositoryInterface::save);

        ArrayListTotal<NamespaceFileMetadata> result;
        if (fetchVersion == null) {
            result = namespaceFileMetadataRepositoryInterface.find(
                Pageable.unpaged(),
                tenantId,
                queryFilters,
                true
            );
        } else {
            result = namespaceFileMetadataRepositoryInterface.find(
                Pageable.unpaged(),
                tenantId,
                queryFilters,
                true,
                fetchVersion
            );
        }

        Instant now = Instant.now();
        assertThat(result.stream().map(nsFileMetadata -> nsFileMetadata.toBuilder().created(now).updated(null).build()).toList())
            .containsExactlyInAnyOrderElementsOf(expected.stream().map(nsFileMetadata -> nsFileMetadata.toBuilder().created(now).updated(null).build()).toList());
    }

    @Test
    void concurrentSavesOfTheSamePathKeepASingleLiveRevision() {
        String tenantId = TestsUtils.randomTenant();
        String namespace = TestsUtils.randomNamespace();
        String path = "dist/bundle.mjs";
        int writers = 4;
        CountDownLatch start = new CountDownLatch(1);

        List<CompletableFuture<NamespaceFileMetadata>> saves = IntStream.range(0, writers)
            .mapToObj(i -> CompletableFuture.supplyAsync(() ->
            {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                return namespaceFileMetadataRepositoryInterface.save(
                    NamespaceFileMetadata.builder().tenantId(tenantId).namespace(namespace).path(path).size(1L).build()
                );
            }))
            .toList();
        start.countDown();
        List<Integer> revisions = saves.stream().map(CompletableFuture::join).map(NamespaceFileMetadata::getRevision).toList();

        List<NamespaceFileMetadata> all = namespaceFileMetadataRepositoryInterface
            .find(Pageable.unpaged(), tenantId, Collections.emptyList(), true, FetchVersion.ALL)
            .stream()
            .filter(m -> m.getPath().endsWith(path))
            .toList();

        assertThat(revisions).as("revisions returned to writers").doesNotHaveDuplicates();
        assertThat(all.stream().filter(NamespaceFileMetadata::isLast)).as("live rows").hasSize(1);
        assertThat(all).as("rows kept").hasSize(writers);
    }

    @Test
    void findDistinctNamespace() throws IOException {
        String tenantId = TestsUtils.randomTenant();
        String namespace1 = TestsUtils.randomNamespace();
        String namespace2 = TestsUtils.randomNamespace();
        String deletedNamespace = TestsUtils.randomNamespace();

        namespaceFileMetadataRepositoryInterface.save(
            NamespaceFileMetadata.builder()
                .tenantId(tenantId).namespace(namespace1).path("file1.txt").size(1L).build()
        );
        namespaceFileMetadataRepositoryInterface.save(
            NamespaceFileMetadata.builder()
                .tenantId(tenantId).namespace(namespace2).path("file2.txt").size(1L).build()
        );
        NamespaceFileMetadata deletedEntry = namespaceFileMetadataRepositoryInterface.save(
            NamespaceFileMetadata.builder()
                .tenantId(tenantId).namespace(deletedNamespace).path("file3.txt").size(1L).build()
        );
        namespaceFileMetadataRepositoryInterface.delete(deletedEntry);

        Set<String> namespaces = namespaceFileMetadataRepositoryInterface.findDistinctNamespace(tenantId);

        assertThat(namespaces).containsExactlyInAnyOrder(namespace1, namespace2);
        assertThat(namespaces).doesNotContain(deletedNamespace);
    }

    @Test
    void purgeAllVersions() throws IOException {
        String tenantId = TestsUtils.randomTenant();
        String namespace = TestsUtils.randomNamespace();
        String path = "test/ns/file";
        NamespaceFileMetadata metadata = NamespaceFileMetadata.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .path(path)
            .size(1L)
            .build();

        assertThat(metadata.getRevision()).isNull();
        assertThat(namespaceFileMetadataRepositoryInterface.save(metadata).getRevision()).isEqualTo(1);
        metadata = namespaceFileMetadataRepositoryInterface.save(metadata);
        assertThat(metadata.getRevision()).isEqualTo(2);

        Integer purgedAmount = namespaceFileMetadataRepositoryInterface.purge(
            List.of(
                NamespaceFileMetadata.builder()
                    .tenantId(tenantId)
                    .namespace(namespace)
                    .path(path).build()
            )
        );

        assertThat(purgedAmount).isEqualTo(2);

        assertThat(namespaceFileMetadataRepositoryInterface.findByPath(tenantId, namespace, path).isPresent()).isFalse();
    }
}

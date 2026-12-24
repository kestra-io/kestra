package io.kestra.core.storages;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;

import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.ConflictException;
import io.kestra.core.models.namespaces.files.NamespaceFileMetadata;
import io.kestra.core.namespace.NamespaceFileMetadataStateStore;
import io.kestra.core.utils.PathMatcherPredicate;
import io.kestra.core.utils.TestsUtils;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MicronautTest
@Slf4j
class InternalNamespaceTest {

    private static final Path COLLIDING_FILE = Path.of("/queries/report.sql");
    private static final String COLLIDING_FILE_CONTENT = "SELECT 1";

    @Inject
    private StorageInterface storageInterface;

    @Inject
    private NamespaceFileMetadataStateStore namespaceFileMetadataStateStore;

    @Test
    void shouldGetAllNamespaceFiles() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        // When
        namespace.putFile(Path.of("/sub/dir/file1.txt"), new ByteArrayInputStream("1".getBytes()));
        namespace.putFile(Path.of("/sub/dir/file2.txt"), new ByteArrayInputStream("2".getBytes()));
        namespace.putFile(Path.of("/sub/dir/file3.txt"), new ByteArrayInputStream("3".getBytes()));

        // Then
        assertThat(namespace.all()).containsExactlyInAnyOrder(
            NamespaceFile.of(namespaceId, Path.of("sub/dir/file1.txt")),
            NamespaceFile.of(namespaceId, Path.of("sub/dir/file2.txt")),
            NamespaceFile.of(namespaceId, Path.of("sub/dir/file3.txt"))
        );
    }

    @Test
    void shouldPutFileGivenNoTenant() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        // When
        List<NamespaceFile> namespaceFiles = namespace.putFile(Path.of("/sub/dir/file.txt"), new ByteArrayInputStream("1".getBytes()));

        // Then
        assertThat(namespaceFiles).containsExactlyInAnyOrder(
            NamespaceFile.of(namespaceId, "/", 1),
            NamespaceFile.of(namespaceId, "sub/", 1),
            NamespaceFile.of(namespaceId, "sub/dir/", 1),
            NamespaceFile.of(namespaceId, "sub/dir/file.txt", 1)
        );

        // Then
        NamespaceFile fileEntry = namespaceFiles.stream().filter(namespaceFile -> namespaceFile.path().endsWith("file.txt")).findFirst().get();
        try (InputStream is = namespace.getFileContent(Path.of(fileEntry.path()))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("1");
        }
    }

    @Test
    void shouldSucceedPutFileGivenExistingFileForConflictOverwrite() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        NamespaceFile namespaceFile = namespace.get(Path.of("/sub/dir/file.txt"));

        namespace.putFile(namespaceFile, new ByteArrayInputStream("1".getBytes()));

        // When
        namespace.putFile(namespaceFile, new ByteArrayInputStream("2".getBytes()), Namespace.Conflicts.OVERWRITE);

        // Then
        try (InputStream is = namespace.getFileContent(Path.of(namespaceFile.path()))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("2");
        }
    }

    @Test
    void shouldFailPutFileGivenExistingFileForError() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        NamespaceFile namespaceFile = namespace.get(Path.of("/sub/dir/file.txt"));

        namespace.putFile(namespaceFile, new ByteArrayInputStream("1".getBytes()));

        // When - Then
        Assertions.assertThrows(
            IOException.class,
            () -> namespace.putFile(namespaceFile, new ByteArrayInputStream("2".getBytes()), Namespace.Conflicts.ERROR)
        );
    }

    @Test
    void shouldIgnorePutFileGivenExistingFileForSkip() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        NamespaceFile namespaceFile = namespace.get(Path.of("/sub/dir/file.txt"));

        namespace.putFile(namespaceFile, new ByteArrayInputStream("1".getBytes()));

        // When
        namespace.putFile(namespaceFile, new ByteArrayInputStream("2".getBytes()), Namespace.Conflicts.SKIP);

        // Then
        try (InputStream is = namespace.getFileContent(Path.of(namespaceFile.path()))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("1");
        }
    }

    @Test
    void shouldFindAllMatchingGivenNoTenant() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        // When
        namespace.putFile(Path.of("/a/b/c/1.sql"), new ByteArrayInputStream("1".getBytes()));
        namespace.putFile(Path.of("/a/2.sql"), new ByteArrayInputStream("2".getBytes()));
        namespace.putFile(Path.of("/b/c/d/3.sql"), new ByteArrayInputStream("3".getBytes()));
        namespace.putFile(Path.of("/b/d/4.sql"), new ByteArrayInputStream("4".getBytes()));
        namespace.putFile(Path.of("/c/5.sql"), new ByteArrayInputStream("5".getBytes()));

        List<NamespaceFile> namespaceFiles = namespace.findAllFilesMatching(
            PathMatcherPredicate.builder()
                .includes(List.of("/a/**", "c/**"))
                .excludes(List.of("**/2.sql"))
                .build()
        );

        // Then
        assertThat(namespaceFiles.stream().map(NamespaceFile::path).toList()).containsExactlyInAnyOrder("a/b/c/1.sql", "b/c/d/3.sql", "c/5.sql");
    }

    @Test
    void shouldFindAllGivenTenant() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespaceTenant1 = new InternalNamespace(log, "tenant1", namespaceId, storageInterface, namespaceFileMetadataStateStore);
        NamespaceFile namespaceFile1 = namespaceTenant1.putFile(Path.of("/a/b/c/test.txt"), new ByteArrayInputStream("1".getBytes())).stream()
            .filter(namespaceFile -> namespaceFile.path().endsWith("test.txt"))
            .findFirst().get();

        final InternalNamespace namespaceTenant2 = new InternalNamespace(log, "tenant2", namespaceId, storageInterface, namespaceFileMetadataStateStore);
        NamespaceFile namespaceFile2 = namespaceTenant2.putFile(Path.of("/a/b/c/test.txt"), new ByteArrayInputStream("1".getBytes())).stream()
            .filter(namespaceFile -> namespaceFile.path().endsWith("test.txt"))
            .findFirst().get();

        // When - Then
        List<NamespaceFile> allTenant1 = namespaceTenant1.all();
        assertThat(allTenant1.size()).isEqualTo(1);
        assertThat(allTenant1).containsExactlyInAnyOrder(namespaceFile1);

        List<NamespaceFile> allTenant2 = namespaceTenant2.all();
        assertThat(allTenant2.size()).isEqualTo(1);
        assertThat(allTenant2).containsExactlyInAnyOrder(namespaceFile2);
    }

    @Test
    void shouldReturnNoNamespaceFileForEmptyNamespace() throws IOException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        List<NamespaceFile> namespaceFiles = namespace.findAllFilesMatching((unused) -> true);
        assertThat(namespaceFiles.size()).isZero();
    }

    @Test
    void shouldMoveFolderWithFilesIntoAnotherFolder() throws Exception {
        // Given: folder1 with 2 files, folder2 with 2 files
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        namespace.putFile(Path.of("/folder1/file1.txt"), new ByteArrayInputStream("content1".getBytes()));
        namespace.putFile(Path.of("/folder1/file2.txt"), new ByteArrayInputStream("content2".getBytes()));
        namespace.putFile(Path.of("/folder2/file3.txt"), new ByteArrayInputStream("content3".getBytes()));
        namespace.putFile(Path.of("/folder2/file4.txt"), new ByteArrayInputStream("content4".getBytes()));

        // When: move folder2 into folder1
        List<Pair<NamespaceFile, NamespaceFile>> moved = namespace.move(Path.of("/folder2"), Path.of("/folder1/folder2"));

        // Then: folder2 and its files were moved
        assertThat(moved).isNotEmpty();

        // folder1's original files are untouched
        assertThat(namespace.exists(Path.of("/folder1/file1.txt"))).isTrue();
        assertThat(namespace.exists(Path.of("/folder1/file2.txt"))).isTrue();
        try (InputStream is = namespace.getFileContent(Path.of("/folder1/file1.txt"))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("content1");
        }
        try (InputStream is = namespace.getFileContent(Path.of("/folder1/file2.txt"))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("content2");
        }

        // folder2 now exists as a nested directory inside folder1
        assertThat(namespace.exists(Path.of("/folder1/folder2"))).isTrue();

        // folder2's files are accessible at the new paths with correct content
        assertThat(namespace.exists(Path.of("/folder1/folder2/file3.txt"))).isTrue();
        assertThat(namespace.exists(Path.of("/folder1/folder2/file4.txt"))).isTrue();
        try (InputStream is = namespace.getFileContent(Path.of("/folder1/folder2/file3.txt"))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("content3");
        }
        try (InputStream is = namespace.getFileContent(Path.of("/folder1/folder2/file4.txt"))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("content4");
        }

        // folder2 no longer exists at the old location
        assertThat(namespace.exists(Path.of("/folder2"))).isFalse();
        assertThat(namespace.exists(Path.of("/folder2/file3.txt"))).isFalse();
        assertThat(namespace.exists(Path.of("/folder2/file4.txt"))).isFalse();
    }

    @Test
    void shouldRejectMoveWhenTargetIsSourceDescendant() throws Exception {
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        final Path source = Path.of("/work");
        final Path target = Path.of("/work/nested");

        namespace.putFile(Path.of("/work/file.txt"), new ByteArrayInputStream("content".getBytes()));

        assertThatThrownBy(() -> namespace.move(source, target))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining(source.toString())
            .hasMessageContaining(target.toString());

        assertThat(namespace.exists(source)).isTrue();
        assertThat(namespace.exists(Path.of("/work/file.txt"))).isTrue();
        try (InputStream is = namespace.getFileContent(Path.of("/work/file.txt"))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("content");
        }
        assertThat(namespace.exists(target)).isFalse();
        assertThat(namespace.exists(Path.of("/work/nested/file.txt"))).isFalse();

        namespace.move(source, Path.of("/work2"));

        assertThat(namespace.exists(Path.of("/work2/file.txt"))).isTrue();
        try (InputStream is = namespace.getFileContent(Path.of("/work2/file.txt"))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("content");
        }
    }

    @Test
    void shouldRollbackMoveWhenCopyFails() throws Exception {
        // Given: folder1 with 2 files, folder2 with 2 files
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        namespace.putFile(Path.of("/folder1/file1.txt"), new ByteArrayInputStream("content1".getBytes()));
        namespace.putFile(Path.of("/folder1/file2.txt"), new ByteArrayInputStream("content2".getBytes()));
        namespace.putFile(Path.of("/folder2/file3.txt"), new ByteArrayInputStream("content3".getBytes()));
        List<NamespaceFile> file4Result = namespace.putFile(Path.of("/folder2/file4.txt"), new ByteArrayInputStream("content4".getBytes()));

        // Corrupt file4 in the underlying storage so that reading it during move will fail
        NamespaceFile file4 = file4Result.stream().filter(f -> f.path().endsWith("file4.txt")).findFirst().orElseThrow();
        storageInterface.delete(MAIN_TENANT, namespaceId, file4.storagePath().toUri());

        // When: move folder2 into folder1 — should fail because file4.txt can't be read
        Assertions.assertThrows(
            IOException.class, () -> namespace.move(Path.of("/folder2"), Path.of("/folder1/folder2"))
        );

        // Then: rollback should have cleaned up any partially-created target entries
        assertThat(namespace.exists(Path.of("/folder1/folder2"))).isFalse();
        assertThat(namespace.exists(Path.of("/folder1/folder2/file3.txt"))).isFalse();
        assertThat(namespace.exists(Path.of("/folder1/folder2/file4.txt"))).isFalse();

        // Source files are still intact at original locations
        assertThat(namespace.exists(Path.of("/folder2"))).isTrue();
        assertThat(namespace.exists(Path.of("/folder2/file3.txt"))).isTrue();

        // folder1's original files are untouched
        assertThat(namespace.exists(Path.of("/folder1/file1.txt"))).isTrue();
        assertThat(namespace.exists(Path.of("/folder1/file2.txt"))).isTrue();
        try (InputStream is = namespace.getFileContent(Path.of("/folder1/file1.txt"))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("content1");
        }
        try (InputStream is = namespace.getFileContent(Path.of("/folder1/file2.txt"))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("content2");
        }
    }

    @Test
    void shouldCreateDirectory() throws IOException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        // When
        NamespaceFile directory = namespace.createDirectory(Path.of("my-directory"));

        // Then
        assertThat(directory.isDirectory()).isTrue();
        assertThat(directory.uri().toString()).matches(uri -> uri.endsWith("my-directory/"));
    }

    @Test
    void shouldCreateMissingParentDirectoriesWhenCreatingANestedDirectory() throws IOException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        // When
        NamespaceFile directory = namespace.createDirectory(Path.of("parent/child"));

        // Then the parent is listed at the root, so the new directory is reachable instead of being
        // orphaned under an ancestor that was never created.
        assertThat(directory.path()).isEqualTo("parent/child/");
        assertThat(namespace.children("/", false).stream().map(NamespaceFileMetadata::getPath)).containsExactly("/parent/");
        assertThat(namespace.children("/parent/", false).stream().map(NamespaceFileMetadata::getPath)).containsExactly("/parent/child/");
    }

    @Test
    void shouldServeLatestAvailableRevisionWhenLatestRevisionObjectIsMissing() throws IOException, URISyntaxException {
        // Given a file with two revisions whose latest-revision object has been removed from storage
        // out-of-band, leaving the metadata index ahead of storage (the drift that produced 404s).
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        namespace.putFile(Path.of("/a.txt"), new ByteArrayInputStream("v1".getBytes()));
        namespace.putFile(Path.of("/a.txt"), new ByteArrayInputStream("v2".getBytes())); // OVERWRITE -> revision 2

        URI latestRevisionUri = NamespaceFile.of(namespaceId, Path.of("a.txt"), 2).storagePath().toUri();
        storageInterface.delete(MAIN_TENANT, namespaceId, latestRevisionUri);

        // When
        String content;
        try (InputStream is = namespace.getFileContent(Path.of("/a.txt"), null)) {
            content = new String(is.readAllBytes());
        }

        // Then it falls back to the latest revision still present in storage instead of throwing
        assertThat(content).isEqualTo("v1");
    }

    @Test
    void shouldNotServeARevisionFromBeforeTheDeletionWhenLatestRevisionObjectIsMissing() throws IOException, URISyntaxException {
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(Path.of("/a.txt"), new ByteArrayInputStream("before deletion".getBytes()));
        namespace.delete(Path.of("/a.txt"));
        namespace.putFile(Path.of("/a.txt"), new ByteArrayInputStream("after deletion".getBytes()));
        URI recreatedRevisionUri = namespace.get(Path.of("/a.txt")).storagePath().toUri();
        storageInterface.delete(MAIN_TENANT, namespaceId, recreatedRevisionUri);

        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/a.txt"), null)).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldRefuseToCreateAPathContainingAColon() throws IOException, URISyntaxException {
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, TestsUtils.randomNamespace(), storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(Path.of("/a.txt"), new ByteArrayInputStream("a".getBytes()));

        assertThatThrownBy(() -> namespace.putFile(Path.of("/a.txt:"), new ByteArrayInputStream("b".getBytes()))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> namespace.createDirectory(Path.of("/dir:"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> namespace.move(Path.of("/a.txt"), Path.of("/b.txt:"))).isInstanceOf(IllegalArgumentException.class);
        try (InputStream is = namespace.getFileContent(Path.of("/a.txt"))) {
            assertThat(new String(is.readAllBytes())).isEqualTo("a");
        }
    }

    @Test
    void shouldRefuseToMoveADirectoryHoldingAPathWithAColon() throws IOException {
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.createDirectory(Path.of("/dir"));
        // Saved directly, as a file created before colons were refused, or on a storage that keeps them.
        namespaceFileMetadataStateStore.save(NamespaceFileMetadata.builder().tenantId(MAIN_TENANT).namespace(namespaceId).path("/dir/a:b.txt").size(1L).build());

        assertThatThrownBy(() -> namespace.move(Path.of("/dir"), Path.of("/moved")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("/dir/a:b.txt");
        assertThat(namespace.exists(Path.of("/moved"))).isFalse();
    }

    @Test
    void shouldRefuseToReadAFileOfAnotherNamespace() throws IOException, URISyntaxException {
        final String otherNamespaceId = TestsUtils.randomNamespace();
        final InternalNamespace otherNamespace = new InternalNamespace(log, MAIN_TENANT, otherNamespaceId, storageInterface, namespaceFileMetadataStateStore);
        otherNamespace.putFile(Path.of("/secret.txt"), new ByteArrayInputStream("secret".getBytes()));
        NamespaceFile otherFile = otherNamespace.get(Path.of("/secret.txt"));

        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, TestsUtils.randomNamespace(), storageInterface, namespaceFileMetadataStateStore);

        assertThatThrownBy(() -> namespace.getFileContent(otherFile)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldThrowWhenNoRevisionObjectExistsInStorage() throws IOException, URISyntaxException {
        // Given a file whose every revision object has been removed from storage
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        namespace.putFile(Path.of("/a.txt"), new ByteArrayInputStream("v1".getBytes()));
        namespace.putFile(Path.of("/a.txt"), new ByteArrayInputStream("v2".getBytes())); // OVERWRITE -> revision 2
        storageInterface.delete(MAIN_TENANT, namespaceId, NamespaceFile.of(namespaceId, Path.of("a.txt"), 1).storagePath().toUri());
        storageInterface.delete(MAIN_TENANT, namespaceId, NamespaceFile.of(namespaceId, Path.of("a.txt"), 2).storagePath().toUri());

        // When / Then
        Assertions.assertThrows(FileNotFoundException.class, () -> namespace.getFileContent(Path.of("/a.txt"), null));
    }

    @Test
    void shouldNotServeDeletedFileContentGivenAnEarlierRevision() throws IOException, URISyntaxException {
        // Given a file that was overwritten once, so revision 1 has an entry of its own, then deleted
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v1".getBytes()));
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v2".getBytes())); // OVERWRITE -> revision 2

        // When
        namespace.delete(Path.of("/file.txt"));

        // Then no revision the file ever held returns any content
        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/file.txt"), null)).isInstanceOf(FileNotFoundException.class);
        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/file.txt"), 1)).isInstanceOf(FileNotFoundException.class);
        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/file.txt"), 2)).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldNotServeRevisionsThatPredateADeletionOnceThePathIsRecreated() throws IOException, URISyntaxException {
        // Given a file with two revisions, deleted, then re-created at the same path
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v1".getBytes()));
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v2".getBytes())); // OVERWRITE -> revision 2
        namespace.delete(Path.of("/file.txt"));

        // When
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v3".getBytes())); // revision 3

        // Then the revisions that predate the deletion stay unreadable, and only the new one is served
        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/file.txt"), 1)).isInstanceOf(FileNotFoundException.class);
        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/file.txt"), 2)).isInstanceOf(FileNotFoundException.class);

        try (InputStream is = namespace.getFileContent(Path.of("/file.txt"), 3)) {
            assertThat(new String(is.readAllBytes())).isEqualTo("v3");
        }
        try (InputStream is = namespace.getFileContent(Path.of("/file.txt"), null)) {
            assertThat(new String(is.readAllBytes())).isEqualTo("v3");
        }
    }

    @Test
    void shouldNotResolveADeletedFileToARevisionThatStillHasAnObject() throws IOException, URISyntaxException {
        // Given a file with two revisions, then deleted
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v1".getBytes()));
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v2".getBytes())); // OVERWRITE -> revision 2
        namespace.delete(Path.of("/file.txt"));

        // Then resolving it does not fall back to a revision whose object is still in storage
        assertThatThrownBy(() -> namespace.get(Path.of("/file.txt"))).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldReadFromStorageUriAFileWhoseNameEndsLikeARevision() throws IOException, URISyntaxException {
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(Path.of("/schema.v2"), new ByteArrayInputStream("first".getBytes()));
        URI first = namespace.get(Path.of("/schema.v2")).uri();
        namespace.putFile(Path.of("/schema.v2"), new ByteArrayInputStream("second".getBytes()));
        URI second = namespace.get(Path.of("/schema.v2")).uri();

        try (InputStream is = namespace.getFileContentFromStorageUri(first)) {
            assertThat(new String(is.readAllBytes())).isEqualTo("first");
        }
        try (InputStream is = namespace.getFileContentFromStorageUri(second)) {
            assertThat(new String(is.readAllBytes())).isEqualTo("second");
        }

        namespace.delete(Path.of("/schema.v2"));

        assertThatThrownBy(() -> namespace.getFileContentFromStorageUri(first)).isInstanceOf(FileNotFoundException.class).hasMessageContaining("Revision 2 of file '/schema'");
        assertThatThrownBy(() -> namespace.getFileContentFromStorageUri(second)).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldReadFromStorageUriOnlyWhenALiveFileHoldsTheRevision() throws IOException, URISyntaxException {
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v1".getBytes()));
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v2".getBytes()));
        URI untracked = NamespaceFile.of(namespaceId, Path.of("untracked.txt"), 1).uri();
        storageInterface.put(MAIN_TENANT, namespaceId, untracked, new ByteArrayInputStream("written to the storage directly".getBytes()));

        try (InputStream is = namespace.getFileContentFromStorageUri(NamespaceFile.of(namespaceId, Path.of("file.txt"), 2).uri())) {
            assertThat(new String(is.readAllBytes())).isEqualTo("v2");
        }
        try (InputStream is = namespace.getFileContentFromStorageUri(NamespaceFile.of(namespaceId, Path.of("file.txt"), 1).uri())) {
            assertThat(new String(is.readAllBytes())).isEqualTo("v1");
        }
        assertThatThrownBy(() -> namespace.getFileContentFromStorageUri(untracked)).isInstanceOf(FileNotFoundException.class);
        URI hugeRevision = URI.create(NamespaceFile.of(namespaceId, Path.of("file.txt"), 1).uri() + ".v99999999999");
        assertThatThrownBy(() -> namespace.getFileFromStorageUri(hugeRevision)).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldNotReadFromStorageUriARevisionThatPredatesADeletion() throws IOException, URISyntaxException {
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("deleted".getBytes()));
        URI deleted = namespace.get(Path.of("/file.txt")).uri();
        namespace.delete(Path.of("/file.txt"));

        assertThat(storageInterface.exists(MAIN_TENANT, namespaceId, deleted)).isTrue();
        assertThatThrownBy(() -> namespace.getFileContentFromStorageUri(deleted)).isInstanceOf(FileNotFoundException.class);

        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("recreated".getBytes()));
        URI recreated = namespace.get(Path.of("/file.txt")).uri();

        assertThat(recreated).isNotEqualTo(deleted);
        assertThatThrownBy(() -> namespace.getFileContentFromStorageUri(deleted)).isInstanceOf(FileNotFoundException.class);
        try (InputStream is = namespace.getFileContentFromStorageUri(recreated)) {
            assertThat(new String(is.readAllBytes())).isEqualTo("recreated");
        }
    }

    @Test
    void shouldCheckTheMetadataWhenTheStorageUriSpellsTheFolderInAnotherCase() throws IOException, URISyntaxException {
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("content".getBytes()));
        URI upperCaseFolder = URI.create(namespace.get(Path.of("/file.txt")).uri().toString().replace("/_files/", "/_FILES/"));

        assertThat(namespace.getFileFromStorageUri(upperCaseFolder)).isEqualTo(NamespaceFile.of(namespaceId, Path.of("file.txt"), 1));
        namespace.delete(Path.of("/file.txt"));
        assertThatThrownBy(() -> namespace.getFileFromStorageUri(upperCaseFolder)).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldNotServeAnotherRevisionFromStorageUriWhenItsObjectIsMissing() throws IOException, URISyntaxException {
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v1".getBytes()));
        namespace.putFile(Path.of("/file.txt"), new ByteArrayInputStream("v2".getBytes()));
        URI secondRevision = NamespaceFile.of(namespaceId, Path.of("file.txt"), 2).uri();
        storageInterface.delete(MAIN_TENANT, namespaceId, secondRevision);

        assertThatThrownBy(() -> namespace.getFileContentFromStorageUri(secondRevision)).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldResolveAPathThatHoldsNoFileToItsFirstRevision() throws IOException, URISyntaxException {
        // Callers build the URI of a file still to be written from a path that holds nothing yet
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        assertThat(namespace.get(Path.of("/never-written.txt")).revision()).isEqualTo(1);
    }

    @Test
    void shouldNotCopyRevisionsThatPredateADeletionWhenMovingAFile() throws Exception {
        // Given a file deleted and then re-created at the same path
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        namespace.putFile(Path.of("/source.txt"), new ByteArrayInputStream("v1".getBytes()));
        namespace.putFile(Path.of("/source.txt"), new ByteArrayInputStream("v2".getBytes()));
        namespace.delete(Path.of("/source.txt"));
        namespace.putFile(Path.of("/source.txt"), new ByteArrayInputStream("v3".getBytes()));

        // When it is renamed
        namespace.move(Path.of("/source.txt"), Path.of("/target.txt"));

        // Then only what was written after the deletion travels with it: the destination carries no
        // deletion of its own, so anything copied into it would be readable and listed again
        try (InputStream is = namespace.getFileContent(Path.of("/target.txt"), null)) {
            assertThat(new String(is.readAllBytes())).isEqualTo("v3");
        }
        assertThat(namespaceFileMetadataStateStore.findAllVersionsByPaths(MAIN_TENANT, namespaceId, List.of("/target.txt")))
            .as("only the revision written after the deletion is copied")
            .hasSize(1);
        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/target.txt"), 2)).isInstanceOf(FileNotFoundException.class);
        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/target.txt"), 3)).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldNotReviveADeletedFileWhenMovingIt() throws Exception {
        // Given a file that is currently deleted
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);

        namespace.putFile(Path.of("/gone.txt"), new ByteArrayInputStream("v1".getBytes()));
        namespace.delete(Path.of("/gone.txt"));

        // When it is renamed
        namespace.move(Path.of("/gone.txt"), Path.of("/revived.txt"));

        // Then nothing is copied, and the destination does not hold the deleted content
        assertThat(namespace.exists(Path.of("/revived.txt"))).isFalse();
        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/revived.txt"), null)).isInstanceOf(FileNotFoundException.class);
        assertThatThrownBy(() -> namespace.getFileContent(Path.of("/revived.txt"), 1)).isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldCreateReadableFirstRevisionWhenNothingCollides() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.createDirectory(Path.of("/queries"));

        // When
        namespace.putFile(COLLIDING_FILE, new ByteArrayInputStream(COLLIDING_FILE_CONTENT.getBytes()));

        // Then
        assertCollidingFileIsUsable(namespace, namespaceId);
    }

    @Test
    void shouldRejectPutFileWhenADirectoryHoldsThePath() throws IOException {
        // Given a directory occupying the path of the file about to be written. Path lookups match
        // '<path>' and '<path>/' alike, so without the kind check the directory entry is taken as the
        // file's previous revision: the content lands one revision ahead of the indexed one and the
        // file can never be read back.
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.createDirectory(COLLIDING_FILE);

        // When / Then
        assertThatThrownBy(() -> namespace.putFile(COLLIDING_FILE, new ByteArrayInputStream(COLLIDING_FILE_CONTENT.getBytes())))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("a directory already exists at this path");

        assertThat(collidingFileObjectExists(namespaceId, 2)).as("no revision 2 object written").isFalse();
        assertThat(storageInterface.getAttributes(MAIN_TENANT, namespaceId, collidingFileUri(namespaceId, 1)).getType())
            .as("nothing was written over the directory in storage")
            .isEqualTo(FileAttributes.FileType.Directory);
        assertThat(namespace.getFileMetadata(COLLIDING_FILE).getType())
            .as("the directory entry is left untouched in the index")
            .isEqualTo(FileAttributes.FileType.Directory);
    }

    @Test
    void shouldRejectCreateDirectoryWhenAFileHoldsThePath() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(COLLIDING_FILE, new ByteArrayInputStream(COLLIDING_FILE_CONTENT.getBytes()));

        // When / Then
        assertThatThrownBy(() -> namespace.createDirectory(COLLIDING_FILE))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("a file already exists at this path");

        assertCollidingFileIsUsable(namespace, namespaceId);
    }

    @Test
    void shouldCreateTheFileWhenOnlyADeletedDirectoryHoldsThePath() throws IOException, URISyntaxException {
        // Given a soft-deleted directory entry left behind at the file's path, as an instance is left
        // after deleting such an entry through the API: deletion only marks it deleted, so it used to
        // keep the path hostage and break every subsequent creation of that file.
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        seedDeletedDirectoryAtCollidingPath(namespaceId);

        // When
        namespace.putFile(COLLIDING_FILE, new ByteArrayInputStream(COLLIDING_FILE_CONTENT.getBytes()));

        // Then
        assertCollidingFileIsUsable(namespace, namespaceId);
    }

    @Test
    void shouldCreateTheDirectoryWhenOnlyADeletedFileHoldsThePath() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(COLLIDING_FILE, new ByteArrayInputStream(COLLIDING_FILE_CONTENT.getBytes()));
        namespace.delete(COLLIDING_FILE);

        // When
        namespace.createDirectory(COLLIDING_FILE);

        // Then
        assertThat(namespace.getFileMetadata(COLLIDING_FILE).getType()).isEqualTo(FileAttributes.FileType.Directory);
    }

    @Test
    void shouldCreateTheFileOnceTheCollidingDirectoryHasBeenDeleted() throws IOException, URISyntaxException {
        // Given a live directory at the file's path, then deleted. The write below can only succeed if
        // the stale directory was removed from storage as well as from the index.
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.createDirectory(COLLIDING_FILE);

        // When
        namespace.delete(COLLIDING_FILE);
        namespace.putFile(COLLIDING_FILE, new ByteArrayInputStream(COLLIDING_FILE_CONTENT.getBytes()));

        // Then
        assertCollidingFileIsUsable(namespace, namespaceId);
    }

    @Test
    void shouldRecreateTheFileAfterItHasBeenDeleted() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        seedDeletedDirectoryAtCollidingPath(namespaceId);
        namespace.putFile(COLLIDING_FILE, new ByteArrayInputStream(COLLIDING_FILE_CONTENT.getBytes()));

        // When
        namespace.delete(COLLIDING_FILE);
        namespace.putFile(COLLIDING_FILE, new ByteArrayInputStream(COLLIDING_FILE_CONTENT.getBytes()));

        // Then
        try (InputStream is = namespace.getFileContent(COLLIDING_FILE, null)) {
            assertThat(new String(is.readAllBytes())).isEqualTo(COLLIDING_FILE_CONTENT);
        }
        assertThat(namespace.getFileMetadata(COLLIDING_FILE).getType()).isEqualTo(FileAttributes.FileType.File);
    }

    @Test
    void shouldKeepAFileNamedLikeARevisionApartFromThatRevision() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(Path.of("/report.txt"), new ByteArrayInputStream("first".getBytes()));
        namespace.putFile(Path.of("/report.txt"), new ByteArrayInputStream("second".getBytes()));

        // When
        namespace.putFile(Path.of("/report.txt.v2"), new ByteArrayInputStream("other".getBytes()));

        // Then
        assertThat(read(namespace.getFileContent(Path.of("/report.txt"), null))).isEqualTo("second");
        assertThat(read(namespace.getFileContent(Path.of("/report.txt"), 1))).isEqualTo("first");
        assertThat(read(namespace.getFileContent(Path.of("/report.txt.v2"), null))).isEqualTo("other");
    }

    @Test
    void shouldReadAFileNamedLikeARevisionWhereItWasStoredBeforeItsFirstRevisionGotASuffix() throws IOException, URISyntaxException {
        // Given
        final String namespaceId = TestsUtils.randomNamespace();
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, namespaceId, storageInterface, namespaceFileMetadataStateStore);
        namespace.putFile(Path.of("/model.v2"), new ByteArrayInputStream("legacy".getBytes()));
        URI storedUri = namespace.get(Path.of("/model.v2")).storagePath().toUri();
        URI legacyUri = NamespaceFile.ofStorageObject(namespaceId, "model.v2").storagePath().toUri();
        try (InputStream content = storageInterface.get(MAIN_TENANT, namespaceId, storedUri)) {
            storageInterface.put(MAIN_TENANT, namespaceId, legacyUri, content);
        }
        storageInterface.delete(MAIN_TENANT, namespaceId, storedUri);

        // When / Then
        assertThat(read(namespace.getFileContent(Path.of("/model.v2"), null))).isEqualTo("legacy");
    }

    private static String read(InputStream content) throws IOException {
        try (content) {
            return new String(content.readAllBytes());
        }
    }

    /**
     * Writes a directory entry straight to the index, as an object-storage folder marker picked up by a
     * metadata back-fill would, then soft-deletes it as a deletion through the API does.
     */
    @Test
    void shouldRejectPutFileGivenAnUnrenderedNamespaceWithoutPersistingAnything() {
        // Given
        final String unrenderedNamespace = "{{ flow.namespace | default('" + TestsUtils.randomNamespace() + "') }}";
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, unrenderedNamespace, storageInterface, namespaceFileMetadataStateStore);

        // When / Then
        assertThatThrownBy(() -> namespace.putFile(Path.of("/sub/file.txt"), new ByteArrayInputStream("1".getBytes())))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(unrenderedNamespace);
        assertThat(namespaceFileMetadataStateStore.findAll(MAIN_TENANT, unrenderedNamespace, null)).isEmpty();
    }

    @Test
    void shouldRejectCreateDirectoryGivenAnInvalidNamespaceWithoutPersistingAnything() {
        // Given
        final String invalidNamespace = "Invalid Namespace";
        final InternalNamespace namespace = new InternalNamespace(log, MAIN_TENANT, invalidNamespace, storageInterface, namespaceFileMetadataStateStore);

        // When / Then
        assertThatThrownBy(() -> namespace.createDirectory(Path.of("my-directory")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(invalidNamespace);
        assertThat(namespaceFileMetadataStateStore.findAll(MAIN_TENANT, invalidNamespace, null)).isEmpty();
    }

    private void seedDeletedDirectoryAtCollidingPath(String namespaceId) {
        NamespaceFileMetadata directory = namespaceFileMetadataStateStore.save(
            NamespaceFileMetadata.builder()
                .tenantId(MAIN_TENANT)
                .namespace(namespaceId)
                .path(COLLIDING_FILE + "/")
                .size(0L)
                .build()
        );
        namespaceFileMetadataStateStore.save(directory.toDeleted());
    }

    /** Asserts the invariants a usable namespace file holds: one revision, backed by storage, readable, typed as a file. */
    private void assertCollidingFileIsUsable(InternalNamespace namespace, String namespaceId) throws IOException {
        int indexedRevision = namespace.get(COLLIDING_FILE).revision();

        assertThat(indexedRevision).as("a brand-new file is revision 1").isEqualTo(1);
        assertThat(collidingFileObjectExists(namespaceId, indexedRevision))
            .as("the revision recorded in the index (%s) exists in storage", indexedRevision)
            .isTrue();
        assertThat(collidingFileObjectExists(namespaceId, 2)).as("no revision 2 object for a brand-new file").isFalse();
        try (InputStream is = namespace.getFileContent(COLLIDING_FILE, null)) {
            assertThat(new String(is.readAllBytes())).isEqualTo(COLLIDING_FILE_CONTENT);
        }
        assertThat(namespace.getFileMetadata(COLLIDING_FILE).getType()).isEqualTo(FileAttributes.FileType.File);
    }

    private boolean collidingFileObjectExists(String namespaceId, int revision) throws IOException {
        return storageInterface.exists(MAIN_TENANT, namespaceId, collidingFileUri(namespaceId, revision));
    }

    private URI collidingFileUri(String namespaceId, int revision) {
        return NamespaceFile.of(namespaceId, COLLIDING_FILE, revision).storagePath().toUri();
    }
}

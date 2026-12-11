package io.kestra.core.events;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;

import io.kestra.core.runners.RunContext;
import io.kestra.core.storages.StorageContext;

import jakarta.inject.Singleton;

/**
 * Copies the attachments of every event under the {@code _events} folder of the producer's namespace, in its tenant storage.
 */
@Singleton
public class DefaultEventAttachmentStorage implements EventAttachmentStorage {
    @Override
    public URI store(RunContext runContext, String eventId, String name, URI file, boolean shareable) throws IOException {
        URI target = URI.create(StorageContext.namespaceRootUri(runContext.flowInfo().namespace()) + "_events/" + eventId + "/" + fileName(name, file));
        try (InputStream inputStream = runContext.storage().getFile(file)) {
            return runContext.storage().putFile(inputStream, target);
        }
    }

    /** The attachment name, with the extension of the source file. */
    public static String fileName(String name, URI file) {
        String sourceName = file.getPath().substring(file.getPath().lastIndexOf('/') + 1);
        int dot = sourceName.lastIndexOf('.');
        return name + (dot > 0 ? sourceName.substring(dot) : "");
    }
}

package io.kestra.core.events;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;

import io.kestra.core.runners.RunContext;

import jakarta.annotation.Nullable;

/**
 * Where the Emit task copies the files attached to an event.
 */
public interface EventAttachmentStorage {
    /**
     * Copies the file of an attachment of the event.
     *
     * @return the URI the event carries for that attachment
     */
    URI store(RunContext runContext, String eventId, String name, URI file) throws IOException;

    /**
     * Copies the file of an attachment that other tenants may receive. The returned URI stops opening the file at
     * {@code expiresAt}, or never when it is null. Without event sharing, this is the same as {@link #store}.
     *
     * @return the URI the event carries for that attachment
     */
    default URI storeShared(RunContext runContext, String eventId, String name, URI file, @Nullable Instant expiresAt) throws IOException {
        return store(runContext, eventId, name, file);
    }

    /**
     * Throws when the attachments of an event of the given type cannot be shared in this context.
     */
    default void checkCanShareAttachments(RunContext runContext, String type) {
    }
}

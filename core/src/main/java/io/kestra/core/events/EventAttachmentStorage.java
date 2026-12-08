package io.kestra.core.events;

import java.io.IOException;
import java.net.URI;

import io.kestra.core.runners.RunContext;

/**
 * Where the Emit task copies the files attached to an event.
 */
public interface EventAttachmentStorage {
    /**
     * Copies the file of an attachment of the event.
     *
     * @return the URI the event carries for that attachment
     */
    URI store(RunContext runContext, String eventId, String name, URI file, boolean shareable) throws IOException;

    /**
     * Throws when an event of the given type cannot be marked shareable in this context.
     */
    default void checkShareable(RunContext runContext, String type) {
    }
}

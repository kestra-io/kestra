package io.kestra.core.models.triggers;

/**
 * A trigger Kestra starts executions with on its own, such as an operation run from an asset page, which no flow declares.
 * The trigger type of such an execution is the name of the implementing class, and the scheduler keeps no state for it.
 * The class may ship with Kestra or in a plugin: its type is resolved through the plugin registry first.
 */
public interface InternalTrigger {
}

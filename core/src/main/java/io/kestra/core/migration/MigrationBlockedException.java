package io.kestra.core.migration;

import java.time.Duration;
import java.util.List;

import io.kestra.core.exceptions.KestraRuntimeException;

public class MigrationBlockedException extends KestraRuntimeException {

    private static final long serialVersionUID = 1L;

    public MigrationBlockedException(final String scriptId, final List<String> services, final Duration livenessTimeout) {
        super(
            ("Cannot run migration '%s' while services of another Kestra version are still running: %s. "
                + "Stop every Kestra service before upgrading. A service that was stopped without a clean shutdown "
                + "stops counting as running %s after its last heartbeat. If you are sure that none of them is running, "
                + "set '%s' to true to run the migration anyway, then remove it.")
                .formatted(scriptId, String.join(", ", services), livenessTimeout, OtherVersionGuard.SKIP_PROPERTY)
        );
    }
}

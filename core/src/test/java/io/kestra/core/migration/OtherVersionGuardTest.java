package io.kestra.core.migration;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

import io.kestra.core.serializers.JacksonMapper;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OtherVersionGuardTest {

    private static final Instant NOW = Instant.now();
    private static final Duration TIMEOUT = Duration.ofMinutes(1);

    @Test
    void shouldBlockWhenAServiceOfAnotherVersionIsRunning() throws Exception {
        List<JsonNode> instances = List.of(instance("EXECUTOR", "RUNNING", "2.1.3", NOW.minusSeconds(10)));

        assertThatThrownBy(() -> guard(false).ensureNoOtherVersionRunning("2.2.01-test", instances))
            .isInstanceOf(MigrationBlockedException.class)
            .hasMessageContaining("EXECUTOR")
            .hasMessageContaining("2.1.3")
            .hasMessageContaining("kestra.migration.skip-version-check");
    }

    @Test
    void shouldBlockWhenAServiceOfAnotherVersionIsStillDraining() throws Exception {
        List<JsonNode> instances = List.of(instance("WORKER", "TERMINATING", "2.1.3", NOW.minusSeconds(10)));

        assertThatThrownBy(() -> guard(false).ensureNoOtherVersionRunning("2.2.01-test", instances))
            .isInstanceOf(MigrationBlockedException.class)
            .hasMessageContaining("WORKER");
    }

    @Test
    void shouldIgnoreAServiceWhoseHeartbeatExpiredOrThatRunsTheSameVersion() throws Exception {
        List<JsonNode> instances = List.of(
            instance("EXECUTOR", "RUNNING", "2.1.3", NOW.minus(TIMEOUT).minusSeconds(1)),
            instance("SCHEDULER", "TERMINATED_GRACEFULLY", "2.1.3", NOW.minusSeconds(10)),
            instance("WEBSERVER", "RUNNING", "2.2.0", NOW.minusSeconds(10))
        );

        assertThatCode(() -> guard(false).ensureNoOtherVersionRunning("2.2.01-test", instances))
            .doesNotThrowAnyException();
    }

    @Test
    void shouldNotBlockWhenTheCheckIsSkipped() throws Exception {
        List<JsonNode> instances = List.of(instance("EXECUTOR", "RUNNING", "2.1.3", NOW.minusSeconds(10)));

        assertThatCode(() -> guard(true).ensureNoOtherVersionRunning("2.2.01-test", instances)).doesNotThrowAnyException();
    }

    private static OtherVersionGuard guard(boolean skip) {
        return new OtherVersionGuard("2.2.0", TIMEOUT, skip);
    }

    private static JsonNode instance(String type, String state, String version, Instant updatedAt) throws Exception {
        return JacksonMapper.ofJson().readTree("""
            {"id": "%s-id", "type": "%s", "state": "%s", "server": {"version": "%s"}, "updatedAt": "%s"}
            """.formatted(type, type, state, version, updatedAt));
    }
}

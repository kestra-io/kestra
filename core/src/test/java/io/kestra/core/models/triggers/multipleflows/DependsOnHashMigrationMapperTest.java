package io.kestra.core.models.triggers.multipleflows;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DependsOnHashMigrationMapperTest {
    @Test
    void shouldKeepResultsWhenTheStoredFlowIsUnreadable() {
        Map<String, Object> window = new HashMap<>(Map.of("conditionId", "depends_on_all_loaded", "results", Map.of("hash", true)));
        Map<String, Object> dependency = Map.of("flowId", "orders_load", "states", Arrays.asList("SUCCESS", null));
        Map<String, Object> flow = Map.of("id", "report", "triggers", List.of(Map.of("id", "all_loaded", "dependsOn", List.of(dependency))));

        DependsOnHashMigrationMapper.rewriteResults(window, flow);

        assertThat(window.get("results")).isEqualTo(Map.of("hash", true));
    }
}

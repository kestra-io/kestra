package io.kestra.plugin.core.state;

import java.io.FileNotFoundException;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class StateTest {
    @Inject
    TestRunContextFactory runContextFactory;

    @Test
    void run() throws Exception {
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Get get = Get.builder()
            .id(IdUtils.create())
            .type(Get.class.getName())
            .build();

        RunContext runContext = TestsUtils.mockRunContext(
            tenant, runContextFactory, get, Map.of(
                "key", "test",
                "inc", 1
            )
        );

        Get.Output getOutput = get.run(runContext);
        assertThat(getOutput.getCount()).isZero();

        Set set = Set.builder()
            .id(IdUtils.create())
            .type(Set.class.toString())
            .data(Property.ofExpression("{\"{{ inputs.key }}\": \"{{ inputs.inc }}\"}"))
            .build();
        Set.Output setOutput = set.run(runContext);
        assertThat(setOutput.getCount()).isEqualTo(1);

        get = Get.builder()
            .id(IdUtils.create())
            .type(Get.class.toString())
            .build();
        getOutput = get.run(runContext);
        assertThat(getOutput.getCount()).isEqualTo(1);
        assertThat(getOutput.getData().get("test")).isEqualTo("1");

        set = Set.builder()
            .id(IdUtils.create())
            .type(Set.class.toString())
            .data(Property.ofExpression("{\"{{ inputs.key }}\": \"2\", \"test2\": \"3\"}"))
            .build();

        setOutput = set.run(runContext);
        assertThat(setOutput.getCount()).isEqualTo(2);

        get = Get.builder()
            .id(IdUtils.create())
            .type(Get.class.toString())
            .build();

        getOutput = get.run(runContext);

        assertThat(getOutput.getCount()).isEqualTo(2);
        assertThat(getOutput.getData().get("test")).isEqualTo("2");
        assertThat(getOutput.getData().get("test2")).isEqualTo("3");

        Delete delete = Delete.builder()
            .id(IdUtils.create())
            .type(Get.class.toString())
            .build();

        Delete.Output deleteRun = delete.run(runContext);
        assertThat(deleteRun.getDeleted()).isTrue();

        get = Get.builder()
            .id(IdUtils.create())
            .type(Get.class.toString())
            .build();

        getOutput = get.run(runContext);

        assertThat(getOutput.getCount()).isZero();
    }

    @Test
    void shouldNotRenderDataTwice() throws Exception {
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Set set = Set.builder()
            .id(IdUtils.create())
            .type(Set.class.getName())
            .data(Property.ofExpression("{\"text\": \"{{ inputs.data }}\"}"))
            .build();
        RunContext runContext = TestsUtils.mockRunContext(
            tenant, runContextFactory, set, Map.of("marker", "rendered", "data", "{{ inputs.marker }}")
        );

        set.run(runContext);

        Get get = Get.builder()
            .id(IdUtils.create())
            .type(Get.class.getName())
            .build();
        assertThat(get.run(runContext).getData().get("text")).isEqualTo("{{ inputs.marker }}");
    }

    @Test
    void deleteThrow() {
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Delete task = Delete.builder()
            .id(IdUtils.create())
            .type(Get.class.getName())
            .name(Property.ofValue(IdUtils.create()))
            .errorOnMissing(Property.ofValue(true))
            .build();

        assertThrows(FileNotFoundException.class, () -> task.run(TestsUtils.mockRunContext(tenant, runContextFactory, task, Map.of())));
    }

    @Test
    void getThrow() {
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Get task = Get.builder()
            .id(IdUtils.create())
            .type(Get.class.getName())
            .name(Property.ofValue(IdUtils.create()))
            .errorOnMissing(Property.ofValue(true))
            .build();

        assertThrows(FileNotFoundException.class, () -> task.run(TestsUtils.mockRunContext(tenant, runContextFactory, task, Map.of())));
    }
}
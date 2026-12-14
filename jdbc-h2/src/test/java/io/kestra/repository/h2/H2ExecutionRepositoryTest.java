package io.kestra.repository.h2;

import java.util.List;
import java.util.Map;

import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.repositories.AbstractExecutionRepositoryTest;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;

import jakarta.inject.Inject;
import jakarta.inject.Named;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class H2ExecutionRepositoryTest extends AbstractExecutionRepositoryTest {
    @Inject
    @Named("executions")
    H2Repository<Execution> executions;

    @Test
    void shouldFailFindAsyncWhenARowCannotBeRead() throws Exception {
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String id = IdUtils.create();
        String value = JacksonMapper.ofJson().writeValueAsString(Map.of(
            "id", id,
            "tenantId", tenant,
            "namespace", "io.kestra.unittest",
            "flowId", "unreadable",
            "deleted", false,
            "state", Map.of("current", "SUCCESS"),
            "originalId", Map.of("not", "a string")
        ));
        executions.getDslContextWrapper().transaction(configuration -> DSL.using(configuration)
            .insertInto(executions.getTable())
            .set(DSL.field(DSL.quotedName("key")), id)
            .set(DSL.field(DSL.quotedName("value")), value)
            .execute());

        assertThatThrownBy(() -> executionRepository.findAsync(tenant, List.of()).collectList().block())
            .hasStackTraceContaining("originalId");
    }
    @Test
    @Override
    protected void mappingConflict() {

    }
}

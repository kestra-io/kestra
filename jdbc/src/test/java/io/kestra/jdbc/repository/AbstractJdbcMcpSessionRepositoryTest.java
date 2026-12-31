package io.kestra.jdbc.repository;

import java.sql.Timestamp;
import java.time.Instant;

import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;

import io.kestra.core.mcp.models.McpSession;
import io.kestra.core.mcp.repositories.AbstractMcpSessionRepositoryTest;
import io.kestra.core.mcp.repositories.McpSessionRepositoryInterface;
import io.kestra.core.utils.IdUtils;
import io.kestra.jdbc.JooqDSLContextWrapper;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class AbstractJdbcMcpSessionRepositoryTest extends AbstractMcpSessionRepositoryTest {

    @Inject
    private JooqDSLContextWrapper dslContextWrapper;

    @Inject
    private McpSessionRepositoryInterface mcpSessionRepository;

    @Test
    void shouldFindASessionOfThePlatformServerWithNoTenant() {
        McpSession saved = mcpSessionRepository.save(new McpSession(null, "server-" + IdUtils.create(), IdUtils.create(), "node-1", "user", false));

        assertThat(mcpSessionRepository.find(null, saved.serverId(), saved.sessionId())).contains(saved);
    }

    @Override
    protected void backdateCreatedAt(String sessionId, Instant timestamp) {
        dslContextWrapper.transaction(
            config -> DSL.using(config)
                .update(DSL.table("mcp_session"))
                .set(DSL.field(DSL.name("created_at")), Timestamp.from(timestamp))
                .where(DSL.field(DSL.name("session_id")).eq(sessionId))
                .execute()
        );
    }
}

package io.kestra.jdbc.repository;

import java.sql.SQLException;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.jooq.Condition;
import org.jooq.Configuration;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.RecordMapper;
import org.jooq.SQLDialect;
import org.jooq.SelectConditionStep;
import org.jooq.TransactionContext;
import org.jooq.TransactionProvider;
import org.jooq.conf.ParamType;
import org.jooq.conf.Settings;
import org.jooq.impl.DSL;
import org.jooq.tools.jdbc.MockConnection;
import org.jooq.tools.jdbc.MockDataProvider;
import org.jooq.tools.jdbc.MockExecuteContext;
import org.jooq.tools.jdbc.MockResult;
import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.executions.MetricEntry;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.utils.DateUtils;
import io.kestra.jdbc.AbstractJdbcRepository;
import io.kestra.jdbc.JdbcTableConfig;
import io.kestra.jdbc.JooqDSLContextWrapper;
import io.kestra.jdbc.services.JdbcFilterService;

import io.micronaut.data.model.Pageable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class BatchedPurgeTransactionTest {
    private static final Pattern LIMIT_PATTERN = Pattern.compile("\\blimit\\s+(\\d+)\\b", Pattern.CASE_INSENSITIVE);

    @Test
    void shouldRunEachMySqlLogPurgeBatchInSeparateTransaction() {
        var harness = Harness.create(SQLDialect.MYSQL, 5, null);
        var logStore = newLogStore(harness.wrapper());

        int deleted = logStore.deleteByQuery("tenant", null, null, null, null, null, ZonedDateTime.now(), true, true, 2);

        assertThat(deleted).isEqualTo(5);
        assertThat(harness.txProvider().begins()).hasValue(3);
        assertThat(harness.txProvider().commits()).hasValue(3);
        assertThat(harness.txProvider().rollbacks()).hasValue(0);
        assertThat(harness.executedSqls())
            .hasSize(3)
            .allMatch(sql -> sql.toLowerCase(Locale.ROOT).contains("limit 2"));
    }

    @Test
    void shouldRunEachMySqlMetricPurgeBatchInSeparateTransaction() {
        var harness = Harness.create(SQLDialect.MYSQL, 5, null);
        var metricRepository = newMetricRepository(harness.wrapper());

        int deleted = metricRepository.purge("tenant", null, null, null, null, ZonedDateTime.now(), 2);

        assertThat(deleted).isEqualTo(5);
        assertThat(harness.txProvider().begins()).hasValue(3);
        assertThat(harness.txProvider().commits()).hasValue(3);
        assertThat(harness.txProvider().rollbacks()).hasValue(0);
        assertThat(harness.executedSqls())
            .hasSize(3)
            .allMatch(sql -> sql.toLowerCase(Locale.ROOT).contains("limit 2"));
    }

    @Test
    void shouldRetryOnlyFailingMySqlBatchOnDeadlockWithoutRollingBackCommittedBatches() {
        var harness = Harness.create(SQLDialect.MYSQL, 5, 2);
        var metricRepository = newMetricRepository(harness.wrapper());

        int deleted = metricRepository.purge("tenant", null, null, null, null, ZonedDateTime.now(), 2);

        assertThat(deleted).isEqualTo(5);
        assertThat(harness.txProvider().commits()).hasValue(3);
        assertThat(harness.txProvider().rollbacks()).hasValue(1);
        assertThat(harness.txProvider().begins()).hasValue(4);
    }

    @Test
    void shouldDeleteInSingleTransactionWhenBatchSizeIsNullOnMySql() {
        var harness = Harness.create(SQLDialect.MYSQL, 5, null);
        var logStore = newLogStore(harness.wrapper());

        int deleted = logStore.deleteByQuery("tenant", null, null, null, null, null, ZonedDateTime.now(), true, true, null);

        assertThat(deleted).isEqualTo(5);
        assertThat(harness.txProvider().begins()).hasValue(1);
        assertThat(harness.txProvider().commits()).hasValue(1);
        assertThat(harness.executedSqls())
            .hasSize(1)
            .noneMatch(sql -> sql.toLowerCase(Locale.ROOT).contains("limit"));
    }

    @Test
    void shouldDeleteInSingleTransactionOnNonMySqlDialectEvenWhenBatchSizeIsSet() {
        var harness = Harness.create(SQLDialect.POSTGRES, 5, null);
        var metricRepository = newMetricRepository(harness.wrapper());

        int deleted = metricRepository.purge("tenant", null, null, null, null, ZonedDateTime.now(), 2);

        assertThat(deleted).isEqualTo(5);
        assertThat(harness.txProvider().begins()).hasValue(1);
        assertThat(harness.txProvider().commits()).hasValue(1);
        assertThat(harness.executedSqls())
            .hasSize(1)
            .noneMatch(sql -> sql.toLowerCase(Locale.ROOT).contains("limit"));
    }

    @Test
    void shouldRejectNonPositiveBatchSizeOnMySql() {
        var harness = Harness.create(SQLDialect.MYSQL, 5, null);
        var logStore = newLogStore(harness.wrapper());

        assertThatThrownBy(() -> logStore.deleteByQuery("tenant", null, null, null, null, null, ZonedDateTime.now(), true, true, 0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("batchSize");
        assertThat(harness.txProvider().begins()).hasValue(0);
    }

    private static AbstractJdbcLogDataStore newLogStore(JooqDSLContextWrapper wrapper) {
        return new AbstractJdbcLogDataStore(stubRepository(new JdbcTableConfig("logs", LogEntry.class, "logs"), wrapper), mock(JdbcFilterService.class)) {
            @Override
            protected Condition findCondition(String query) {
                return DSL.noCondition();
            }

            @Override
            protected Field<Date> formatDateField(String dateField, DateUtils.GroupType groupType) {
                return DSL.field("timestamp", Date.class);
            }
        };
    }

    private static AbstractJdbcMetricRepository newMetricRepository(JooqDSLContextWrapper wrapper) {
        return new AbstractJdbcMetricRepository(stubRepository(new JdbcTableConfig("metrics", MetricEntry.class, "metrics"), wrapper), mock(JdbcFilterService.class)) {
            @Override
            protected Field<Date> formatDateField(String dateField, DateUtils.GroupType groupType) {
                return DSL.field("timestamp", Date.class);
            }
        };
    }

    private static <T> AbstractJdbcRepository<T> stubRepository(JdbcTableConfig config, JooqDSLContextWrapper wrapper) {
        return new AbstractJdbcRepository<>(config, wrapper) {
            @Override
            public Condition fullTextCondition(List<String> fields, String query) {
                return DSL.noCondition();
            }

            @Override
            public <R extends Record, E> ArrayListTotal<E> fetchPage(DSLContext context, SelectConditionStep<R> select, Pageable pageable, RecordMapper<R, E> mapper) {
                return new ArrayListTotal<>(List.of(), 0);
            }
        };
    }

    private record Harness(JooqDSLContextWrapper wrapper, RecordingTransactionProvider txProvider, List<String> executedSqls) {
        static Harness create(SQLDialect dialect, int initialRows, Integer deadlockOnExecuteCall) {
            var remaining = new AtomicInteger(initialRows);
            var executeAttempts = new AtomicInteger();
            var executedSqls = new ArrayList<String>();
            var txProvider = new RecordingTransactionProvider();

            MockDataProvider provider = (MockExecuteContext context) -> {
                int attempt = executeAttempts.incrementAndGet();
                if (deadlockOnExecuteCall != null && attempt == deadlockOnExecuteCall) {
                    throw new SQLException("Deadlock found when trying to get lock", "40001", 1213);
                }
                String sql = context.sql();
                executedSqls.add(sql);
                Matcher matcher = LIMIT_PATTERN.matcher(sql);
                Integer limit = matcher.find() ? Integer.parseInt(matcher.group(1)) : null;

                int current = remaining.get();
                int deleted = limit != null ? Math.min(current, limit) : current;
                remaining.set(current - deleted);
                return new MockResult[]{new MockResult(deleted)};
            };

            Settings settings = new Settings().withParamType(ParamType.INLINED);
            Configuration configuration = DSL.using(new MockConnection(provider), dialect, settings)
                .configuration()
                .derive(txProvider);

            var wrapper = new JooqDSLContextWrapper(DSL.using(configuration), mock(DataSource.class));
            return new Harness(wrapper, txProvider, executedSqls);
        }
    }

    private static final class RecordingTransactionProvider implements TransactionProvider {
        private final AtomicInteger begins = new AtomicInteger();
        private final AtomicInteger commits = new AtomicInteger();
        private final AtomicInteger rollbacks = new AtomicInteger();

        @Override
        public void begin(TransactionContext ctx) {
            begins.incrementAndGet();
        }

        @Override
        public void commit(TransactionContext ctx) {
            commits.incrementAndGet();
        }

        @Override
        public void rollback(TransactionContext ctx) {
            rollbacks.incrementAndGet();
        }

        AtomicInteger begins() {
            return begins;
        }

        AtomicInteger commits() {
            return commits;
        }

        AtomicInteger rollbacks() {
            return rollbacks;
        }
    }
}

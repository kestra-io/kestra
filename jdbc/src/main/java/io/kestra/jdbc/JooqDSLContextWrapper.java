package io.kestra.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;

import javax.sql.DataSource;

import org.jooq.Configuration;
import org.jooq.ConnectionProvider;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.ResultQuery;
import org.jooq.SQLDialect;
import org.jooq.TransactionalCallable;
import org.jooq.TransactionalRunnable;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultConnectionProvider;
import org.jooq.impl.DefaultTransactionProvider;

import io.kestra.core.models.tasks.retrys.Random;
import io.kestra.core.utils.RetryUtils;

import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.data.connection.ConnectionDefinition;
import io.micronaut.data.connection.ConnectionOperations;
import io.micronaut.data.connection.ConnectionStatus;
import io.micronaut.data.connection.ConnectionSynchronization;
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource;
import io.micronaut.data.connection.jdbc.exceptions.CannotGetJdbcConnectionException;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

@Slf4j
@Singleton
public class JooqDSLContextWrapper {
    private static final Random RETRY_POLICY = Random.builder()
        .minInterval(Duration.ofMillis(50))
        .maxAttempts(-1)
        .maxDuration(Duration.ofSeconds(60))
        .maxInterval(Duration.ofMillis(1000))
        .build();

    private static final DeadlockPredicate DEADLOCK_PREDICATE = new DeadlockPredicate();
    private static final int STREAM_FETCH_SIZE = 100;

    private final DSLContext dslContext;
    private final DataSource rawDataSource;
    private final ConnectionOperations<Connection> connectionOperations;

    /**
     * @param dataSource used by {@link #requireNewTransaction(TransactionalRunnable)}, and an
     *        explicit dependency to ensure Micronaut destroys this bean before the DataSource.
     *        Without it, the @EachBean-derived DSLContext/Configuration may be destroyed
     *        together with the DataSource, leaving this wrapper with a stale DSLContext.
     */
    public JooqDSLContextWrapper(DSLContext dslContext, DataSource dataSource) {
        this(dslContext, dataSource, null);
    }

    /**
     * @param connectionOperations used by {@link #joinTransactionIfPresent(TransactionalRunnable)}, it is {@code null} for a wrapper over a plain
     *        pool, where jOOQ can acquire a connection without any surrounding context.
     */
    @Inject
    public JooqDSLContextWrapper(DSLContext dslContext, DataSource dataSource, @Nullable ConnectionOperations<Connection> connectionOperations) {
        this.connectionOperations = connectionOperations;
        this.dslContext = dslContext;
        // Unwrap any Micronaut Data AOP proxy: the wrapped DataSource hands back the current
        // thread's transaction-bound connection instead of a new one.
        this.rawDataSource = DelegatingDataSource.unwrapDataSource(dataSource);
    }

    /**
     * Shared retryer for every transaction run by this wrapper, built once at class initialisation.
     * <p>
     * Building it per call rebuilt the retry policy, the fallback and their two listeners on every
     * database operation, which is the hottest path in the application.
     */
    private static final RetryUtils.Retryer DEADLOCK_RETRYER = RetryUtils
        .<Object, RuntimeException> of(RETRY_POLICY)
        .retryerIf(DEADLOCK_PREDICATE);

    public void transaction(TransactionalRunnable transactional) {
        if (isTransactionBound()) {
            runTransaction(transactional);
            return;
        }

        DEADLOCK_RETRYER.<Void> run(
            () ->
            {
                runTransaction(transactional);
                return null;
            }
        );
    }

    /**
     * A transaction joined to the one already bound to the thread is never retried here: after a deadlock the
     * database has aborted the whole transaction, so a retry can only fail again. The failure propagates to the
     * code that owns the transaction, which retries it from the start.
     */
    private boolean isTransactionBound() {
        return connectionOperations != null && connectionOperations.findConnectionStatus().isPresent();
    }

    private void runTransaction(TransactionalRunnable transactional) {
        try {
            dslContext.transaction(transactional);
        } catch (RuntimeException e) {
            throw connectionFailure(e);
        }
    }

    private <T> T runTransactionResult(TransactionalCallable<T> transactional) {
        try {
            return dslContext.transactionResult(transactional);
        } catch (RuntimeException e) {
            throw connectionFailure(e);
        }
    }

    /**
     * Runs the given work without opening a transaction of its own, so a single statement costs one round trip
     * instead of BEGIN, the statement and COMMIT: it is committed as soon as it runs.
     * <p>
     * When a connection is already bound to the calling thread, the work joins it through {@link #transaction(TransactionalRunnable)},
     * so a failure still marks the surrounding transaction as rollback-only.
     */
    public void joinTransactionIfPresent(TransactionalRunnable transactional) {
        if (isTransactionBound()) {
            transaction(transactional);
            return;
        }

        DEADLOCK_RETRYER.<Void> run(
            () ->
            {
                try {
                    Configuration configuration = dslContext.configuration();
                    if (connectionOperations == null) {
                        runWork(transactional, configuration);
                    } else {
                        // Micronaut hands out a connection only inside a context, so open an autocommit one.
                        connectionOperations.execute(ConnectionDefinition.DEFAULT, status ->
                        {
                            runWork(transactional, configuration);
                            return null;
                        });
                    }
                } catch (RuntimeException e) {
                    throw connectionFailure(e);
                }
                return null;
            }
        );
    }

    /**
     * Runs the action once the transaction bound to the calling thread has ended, whether it was committed or
     * rolled back, or immediately when there is none.
     */
    public void runAfterTransaction(Runnable action) {
        if (!isTransactionBound()) {
            action.run();
            return;
        }

        // code that reuses the connection gets a status of its own that is never closed, only the one that opened it is
        PropagatedContext.getOrEmpty()
            .findAll(ConnectionStatus.class)
            .filter(status -> status.isNew() && isManaged(status))
            .findFirst()
            .ifPresentOrElse(
                status -> status.registerSynchronization(new ConnectionSynchronization() {
                    @Override
                    public void afterClosed() {
                        action.run();
                    }
                }),
                action
            );
    }

    @SuppressWarnings("unchecked")
    private boolean isManaged(ConnectionStatus<?> status) {
        return connectionOperations.managesConnection((ConnectionStatus<Connection>) status);
    }

    private static void runWork(TransactionalRunnable transactional, Configuration configuration) {
        try {
            transactional.run(configuration);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new DataAccessException("Unable to run the work outside of a transaction", e);
        }
    }

    public <T> T transactionResult(TransactionalCallable<T> transactional) {
        if (isTransactionBound()) {
            return runTransactionResult(transactional);
        }

        return DEADLOCK_RETRYER.run(() -> runTransactionResult(transactional));
    }

    /**
     * Micronaut's jOOQ transaction provider opens a transaction by asking the transaction manager for a
     * connection, so a pool failure surfaces as a {@link CannotGetJdbcConnectionException} whose message
     * never mentions the real reason. jOOQ then rolls back the transaction that was never opened, which
     * NPEs inside the provider and is attached as a suppressed exception, burying the pool error deeper.
     *
     * @return the pool's own error when no connection could be obtained, {@code e} for any other failure
     */
    private static RuntimeException connectionFailure(RuntimeException e) {
        if (!(e instanceof CannotGetJdbcConnectionException failure) || failure.getCause() == null) {
            return e;
        }

        Throwable cause = failure.getCause();
        return new DataAccessException("Unable to obtain a database connection: %s".formatted(cause.getMessage()), cause);
    }

    /**
     * Runs the given work in a transaction on a dedicated connection acquired directly from the
     * underlying pool, so it is committed before this method returns and immediately visible to
     * other connections — even when a transaction is already open on the current thread.
     * <p>
     * Regular {@link #transaction(TransactionalRunnable)} calls are bound to the calling thread
     * and silently join a caller-owned transaction (e.g. the dispatch-queue poll transaction),
     * deferring their writes until that transaction commits.
     * <p>
     * When the calling thread already has a connection checked out, this briefly holds a second
     * one — keep the work short.
     */
    public void requireNewTransaction(TransactionalRunnable transactional) {
        DEADLOCK_RETRYER.<Void> run(
            () ->
            {
                try (Connection connection = rawDataSource.getConnection()) {
                    // Same configuration (dialect, settings, execute listeners), but jOOQ-managed
                    // transactions on this connection instead of the thread-bound ones.
                    ConnectionProvider connectionProvider = new DefaultConnectionProvider(connection);
                    DSL.using(
                        dslContext.configuration()
                            .derive(connectionProvider)
                            .derive(new DefaultTransactionProvider(connectionProvider))
                    )
                        .transaction(transactional);
                } catch (SQLException e) {
                    throw new DataAccessException("Unable to run a transaction on a new connection", e);
                }
                return null;
            }
        );
    }

    /**
     * Streams the result of the query, reading it from the database only as the subscriber requests rows, on a
     * connection taken from the pool for the whole stream and released once the stream completes, fails or is cancelled.
     * The query is a single statement, so the stream is one consistent snapshot.
     * <p>
     * A subscriber that stops requesting keeps the connection, and on Postgres an open transaction, so callers paced
     * by a client must bound how long it can stall, for example with {@link Flux#timeout(Duration)}.
     */
    public <R extends Record> Flux<R> stream(Function<DSLContext, ResultQuery<R>> query) {
        return Flux.defer(() -> {
            // One thread reads the rows and releases the connection, so a cancel never closes the result set during a fetch.
            Scheduler worker = Schedulers.single(Schedulers.boundedElastic());
            return Flux.using(
                this::openStreamConnection,
                connection -> Flux.fromStream(
                    () -> query.apply(DSL.using(dslContext.configuration().derive(new DefaultConnectionProvider(connection))))
                        .fetchSize(streamFetchSize())
                        .stream()
                ),
                JooqDSLContextWrapper::closeStreamConnection
            )
                .subscribeOn(worker)
                .cancelOn(worker)
                // Delayed so a cancel racing the end of the stream still finds the worker running.
                .doFinally(signal -> worker.schedule(worker::dispose, 1, TimeUnit.SECONDS));
        });
    }

    // Postgres reads a cursor in batches only inside a transaction, otherwise it loads the whole result.
    private Connection openStreamConnection() throws SQLException {
        Connection connection = rawDataSource.getConnection();
        try {
            connection.setAutoCommit(false);
            return connection;
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
    }

    // Closing the pooled connection rolls back the read-only transaction and restores autocommit.
    private static void closeStreamConnection(Connection connection) {
        try {
            connection.close();
        } catch (SQLException e) {
            log.warn("Unable to close the connection of a streamed query", e);
        }
    }

    // MySQL Connector/J loads the whole result into memory for any other fetch size, unless the URL sets useCursorFetch.
    private int streamFetchSize() {
        return SQLDialect.MYSQL == dslContext.dialect().family() ? Integer.MIN_VALUE : STREAM_FETCH_SIZE;
    }

    /**
     * @return whether the failure is a deadlock, a serialization failure or a lock wait timeout, as retried by the wrapper
     */
    public static boolean isDeadlock(Throwable e) {
        return DEADLOCK_PREDICATE.test(e);
    }

    /**
     * Predicate that matches retryable database deadlock exceptions.
     */
    static final class DeadlockPredicate implements Predicate<Throwable> {
        @Override
        public boolean test(Throwable e) {
            // Walk the whole exception graph, not just the cause chain:
            // - the thrown exception itself can already be the SQLException;
            // - once Postgres aborts a transaction after a deadlock, a later statement in the same
            //   failed attempt surfaces a secondary "current transaction is aborted" exception that
            //   wraps the original deadlock one level deeper;
            // - MySQL rolls the transaction back server-side on a deadlock, so the rollback jOOQ
            //   then attempts can fail and be attached as a suppressed exception;
            // - drivers chain secondary SQLExceptions on getNextException(), which is neither the
            //   cause nor a suppressed exception.
            // Track visited throwables by identity to stop on a cyclic or diamond-shaped graph.
            Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            Deque<Throwable> pending = new ArrayDeque<>();
            pending.add(e);

            while (!pending.isEmpty()) {
                Throwable current = pending.poll();
                if (!seen.add(current)) {
                    continue;
                }

                if (isDeadlockOrLockTimeout(current)) {
                    return true;
                }

                if (current.getCause() != null) {
                    pending.add(current.getCause());
                }
                Collections.addAll(pending, current.getSuppressed());
                // JDBC chains secondary failures on their own list rather than as causes
                if (current instanceof SQLException sqlException && sqlException.getNextException() != null) {
                    pending.add(sqlException.getNextException());
                }
            }
            return false;
        }

        private static boolean isDeadlockOrLockTimeout(Throwable cause) {
            if (!(cause instanceof SQLException sqlException)) {
                return false;
            }

            // MySQL/MariaDB vendor codes:
            // 1213 = ER_LOCK_DEADLOCK
            // 1205 = ER_LOCK_WAIT_TIMEOUT
            int vendorCode = sqlException.getErrorCode();
            if (vendorCode == 1213 || vendorCode == 1205) {
                return true;
            }

            return
            // standard deadlock
            "40001".equals(sqlException.getSQLState()) ||
            // postgres deadlock
                "40P01".equals(sqlException.getSQLState());
        }
    }
}

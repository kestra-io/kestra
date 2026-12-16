package io.kestra.core.models.flows;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.kestra.core.models.tasks.Task;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;

@Value
@Slf4j
public class State {
    @NotNull
    @JsonInclude
    Type current;

    @NotNull
    @Valid
    List<History> histories;

    public State() {
        this.current = Type.CREATED;
        this.histories = new ArrayList<>();
        this.histories.add(new History(this.current, Instant.now()));
    }

    public State(Type type) {
        this.current = type;
        this.histories = new ArrayList<>();
        this.histories.add(new History(this.current, Instant.now()));
    }

    public State(State state, Type type) {
        this.current = type;
        this.histories = new ArrayList<>(state.histories);
        this.histories.add(new History(this.current, Instant.now()));
    }

    public State(Type state, State actual) {
        this.current = state;
        this.histories = new ArrayList<>(actual.histories);
        this.histories.add(new History(this.current, Instant.now()));
    }

    public State(Type type, List<History> histories) {
        this.current = type;
        this.histories = histories;
    }

    public static State of(Type state, List<History> histories) {
        State result = new State(state);

        result.histories.removeIf(history -> true);
        result.histories.addAll(histories);

        return result;
    }

    public State withState(Type state) {
        if (this.current == state) {
            log.warn("Can't change state, already {}", current);
            return this;
        }

        return new State(state, this);
    }

    public State reset() {
        return new State(
            Type.CREATED,
            List.of(this.histories.getFirst())
        );
    }

    /**
     * non-terminated execution duration is hard to provide in SQL, so we set it to null when endDate is empty
     */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public Optional<Duration> getDuration() {
        if (this.getEndDate().isPresent()) {
            return Optional.of(Duration.between(this.getStartDate(), this.getEndDate().get()));
        } else {
            return Optional.empty();
        }
    }

    /**
     * @return either the Duration persisted in database, or calculate it on the fly for non-terminated executions
     */
    @JsonIgnore
    public Duration getDurationOrComputeIt() {
        return this.getDuration().orElseGet(() -> Duration.between(this.getStartDate(), Instant.now()));
    }

    /**
     * Duration from the most recent {@link Type#RUNNING} transition to the terminal date — how long the last
     * attempt actually ran. Empty if it never entered RUNNING or hasn't ended. Unlike {@link #getDuration()}
     * (start → end), this excludes pre-RUNNING time and earlier retry attempts.
     */
    @JsonIgnore
    public Optional<Duration> lastRunningDuration() {
        Optional<Instant> end = this.getEndDate();
        if (end.isEmpty()) {
            return Optional.empty();
        }
        Instant runningAt = null;
        for (History history : this.histories) {
            if (history.getState() == Type.RUNNING) {
                runningAt = history.getDate();
            }
        }
        return runningAt == null ? Optional.empty() : Optional.of(Duration.between(runningAt, end.get()));
    }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public Instant getStartDate() {
        // this specifically might happen for dynamic task runs
        if (this.histories.isEmpty()) {
            return null;
        }

        return this.histories.getFirst().getDate();
    }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @JsonInclude(JsonInclude.Include.NON_EMPTY) // otherwise empty optional will be included as null
    public Optional<Instant> getEndDate() {
        if (!this.isTerminated() && !this.isPaused()) {
            return Optional.empty();
        }

        if (this.histories.isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(this.histories.getLast().getDate());
    }

    public String humanDuration() {
        try {
            return formatHoursMinutesSeconds(getDurationOrComputeIt().toMillis());
        } catch (Throwable e) {
            return getDuration().toString();
        }
    }

    /**
     * Same output as commons-lang3's {@code formatDurationHMS} ({@code HH:mm:ss.SSS}, hours not capped, negative
     * rejected) without tokenizing a format string on every call: see StateHumanDurationBenchmark in jmh-benchmarks.
     */
    private static String formatHoursMinutesSeconds(long millis) {
        if (millis < 0) {
            throw new IllegalArgumentException("The duration must not be negative.");
        }
        long hours = millis / 3_600_000L;
        millis -= hours * 3_600_000L;
        long minutes = millis / 60_000L;
        millis -= minutes * 60_000L;
        long seconds = millis / 1_000L;
        millis -= seconds * 1_000L;

        StringBuilder builder = new StringBuilder(12);
        if (hours < 10) {
            builder.append('0');
        }
        builder.append(hours).append(':');
        appendPadded(builder, minutes, 2).append(':');
        appendPadded(builder, seconds, 2).append('.');
        return appendPadded(builder, millis, 3).toString();
    }

    private static StringBuilder appendPadded(StringBuilder builder, long value, int digits) {
        String digitsText = Long.toString(value);
        for (int i = digitsText.length(); i < digits; i++) {
            builder.append('0');
        }
        return builder.append(digitsText);
    }

    public Instant maxDate() {
        if (this.histories.isEmpty()) {
            return Instant.now();
        }

        return this.histories.getLast().getDate();
    }

    public Instant minDate() {
        if (this.histories.isEmpty()) {
            return Instant.now();
        }

        return this.histories.getFirst().getDate();
    }

    @JsonIgnore
    public boolean isTerminated() {
        return this.current.isTerminated();
    }

    /**
     * A PAUSED execution cannot be restarted: it must be resumed or killed instead.
     * Restarting it would resume the Pause task without any resume information, leading to a failed execution.
     */
    @JsonIgnore
    public boolean canBeRestarted() {
        return this.current.isFailed();
    }

    @JsonIgnore
    public boolean canChangeStatus() {
        return this.current.isTerminated() && !this.current.isKilled();
    }

    @JsonIgnore
    public boolean isTerminatedNoFail() {
        return this.current.isTerminatedNoFail();
    }

    @JsonIgnore
    public boolean isRunning() {
        return this.current.isRunning();
    }

    @JsonIgnore
    public boolean isCreated() {
        return this.current.isCreated();
    }

    @JsonIgnore
    // Used in EE
    public static Type[] runningTypes() {
        return Arrays.stream(Type.values())
            .filter(type -> type.isRunning() || type.isCreated())
            .toArray(Type[]::new);
    }

    @JsonIgnore
    public boolean isFailed() {
        return this.current.isFailed();
    }

    @JsonIgnore
    public boolean isPaused() {
        return this.current.isPaused();
    }

    @JsonIgnore
    public boolean isBreakpoint() {
        return this.current.isBreakpoint();
    }

    @JsonIgnore
    public boolean isQueued() {
        return this.current.isQueued();
    }

    @JsonIgnore
    public boolean isRetrying() {
        return this.current.isRetrying();
    }

    @JsonIgnore
    public boolean isSuccess() {
        return this.current.isSuccess();
    }

    /**
     * Checks whether the state is restarted after being paused.
     *
     * @return {@code true} if resuming. Otherwise {@code false}.
     */
    // Used in EE
    @JsonIgnore
    public boolean isResumingAfterPause() {
        if (!this.current.equals(Type.RESTARTED) || this.histories.size() < 2) {
            return false;
        }
        return this.histories.get(this.histories.size() - 2).state.isPaused();
    }

    /**
     * Checks whether the state is resuming after being suspended at a breakpoint.
     *
     * @return {@code true} if resuming from a breakpoint. Otherwise {@code false}.
     */
    @JsonIgnore
    public boolean isResumingFromBreakpoint() {
        if (!this.current.isCreated() || this.histories.size() < 2) {
            return false;
        }
        return this.histories.get(this.histories.size() - 2).state.isBreakpoint();
    }

    /**
     * Return true if the execution has failed, then was restarted.
     * This is to disambiguate between a RESTARTED after PAUSED and RESTARTED after FAILED state.
     */
    public boolean failedThenRestarted() {
        return this.current == Type.RESTARTED && this.histories.get(this.histories.size() - 2).state.isFailed();
    }

    /**
     * The terminal state this state had reached before it was last restarted, ignoring {@link Type#RETRIED}
     * as a retried execution is replaced by a new one. Empty when it was never restarted after terminating,
     * for instance when it was only paused and resumed.
     */
    @JsonIgnore
    public Optional<Type> terminalStateBeforeLastRestart() {
        for (int i = this.histories.size() - 1; i >= 0; i--) {
            if (this.histories.get(i).state != Type.RESTARTED) {
                continue;
            }
            for (int j = i - 1; j >= 0; j--) {
                Type previous = this.histories.get(j).state;
                if (previous.isTerminated() && previous != Type.RETRIED) {
                    return Optional.of(previous);
                }
            }
            return Optional.empty();
        }
        return Optional.empty();
    }

    public enum Type {
        CREATED,
        SUBMITTED,
        RUNNING,
        PAUSING,
        PAUSED,
        RESTARTED,
        KILLING,
        SUCCESS,
        WARNING,
        FAILED,
        KILLED,
        CANCELLED,
        QUEUED,
        RETRYING,
        RETRIED,
        SKIPPED,
        BREAKPOINT,
        RESUBMITTED;

        public boolean isTerminated() {
            return this == Type.FAILED || this == Type.WARNING || this == Type.SUCCESS || this == Type.KILLED || this == Type.CANCELLED || this == Type.RETRIED || this == Type.SKIPPED
                || this == Type.RESUBMITTED;
        }

        public boolean isTerminatedNoFail() {
            return this == Type.WARNING || this == Type.SUCCESS || this == Type.RETRIED || this == Type.SKIPPED || this == Type.RESUBMITTED;
        }

        public boolean isTerminatedInError() {
            return this == Type.FAILED || this == Type.KILLED || this == Type.CANCELLED;
        }

        public boolean isCreated() {
            return this == Type.CREATED || this == Type.RESTARTED;
        }

        public boolean isRunning() {
            return this == Type.RUNNING || this == Type.KILLING || this == Type.PAUSING;
        }

        public boolean onlyRunning() {
            return this == Type.RUNNING;
        }

        public boolean isFailed() {
            return this == Type.FAILED;
        }

        public boolean isPaused() {
            return this == Type.PAUSED;
        }

        public boolean isBreakpoint() {
            return this == Type.BREAKPOINT;
        }

        public boolean isRetrying() {
            return this == Type.RETRYING || this == Type.RETRIED;
        }

        public boolean isSuccess() {
            return this == Type.SUCCESS;
        }

        public boolean isKilled() {
            return this == Type.KILLED;
        }

        public boolean isQueued() {
            return this == Type.QUEUED;
        }

        public boolean isCancelled() {
            return this == Type.CANCELLED;
        }

        /**
         * @return states that are terminal to an execution
         */
        public static List<Type> terminatedTypes() {
            return Stream.of(Type.values()).filter(type -> type.isTerminated()).toList();
        }

        /**
         * Compute the final 'failure' of a task depending on <code>allowFailure</code> and <code>allowWarning</code>:
         * - if both are true -> SUCCESS
         * - if only <code>allowFailure</code> is true -> WARNING
         * - if none -> FAILED
         */
        public static State.Type fail(Task task) {
            return task.isAllowFailure() ? (task.isAllowWarning() ? State.Type.SUCCESS : State.Type.WARNING) : State.Type.FAILED;
        }
    }

    @Value
    public static class History {
        @NotNull
        Type state;

        @NotNull
        Instant date;
    }
}

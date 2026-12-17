package io.kestra.plugin.core.trigger;

import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.cronutils.model.time.ExecutionTime;

import io.kestra.core.exceptions.InvalidTriggerConfigurationException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.Label;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.Type;
import io.kestra.core.models.flows.input.MultiselectInput;
import io.kestra.core.models.flows.input.StringInput;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.Backfill;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.models.triggers.TriggerEvaluationResult;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.RunContextInitializer;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.debug.Return;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
class ScheduleTest {

    private static final String TEST_CRON_EVERYDAY_AT_8 = "0 8 * * *";

    @Inject
    RunContextFactory runContextFactory;

    @Inject
    RunContextInitializer runContextInitializer;

    @Test
    void failed() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("1 1 1 1 1").build();

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            TriggerContext.builder()
                .date(ZonedDateTime.now().withSecond(2))
                .build()
        );

        assertThat(evaluate.isPresent()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "0 2 * * *, America/New_York, 2025-03-08T02:00-05:00[America/New_York], 2025-03-09T03:00-04:00[America/New_York], 2025-03-10T02:00-04:00[America/New_York]",
        "30 2 * * *, Europe/Paris, 2025-03-29T02:30+01:00[Europe/Paris], 2025-03-30T03:30+02:00[Europe/Paris], 2025-03-31T02:30+02:00[Europe/Paris]",
        "15 2 * * *, Australia/Lord_Howe, 2025-10-04T02:15+10:30[Australia/Lord_Howe], 2025-10-05T02:45+11:00[Australia/Lord_Howe], 2025-10-06T02:15+11:00[Australia/Lord_Howe]",
        "*/15 2 * * *, America/New_York, 2025-03-08T02:45-05:00[America/New_York], 2025-03-09T03:00-04:00[America/New_York], 2025-03-10T02:00-04:00[America/New_York]"
    })
    void shouldRunOnceAfterTheGapWhenSpringForwardSkipsTheCronTime(String cron, String timezone, String last, String catchUp, String after) throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron(cron).timezone(timezone).build();

        ZonedDateTime next = trigger.nextEvaluationDate(conditionContext(trigger), Optional.of(triggerContext(ZonedDateTime.parse(last), trigger)));
        ZonedDateTime following = trigger.nextEvaluationDate(conditionContext(trigger), Optional.of(triggerContext(next, trigger)));

        assertThat(next).isEqualTo(ZonedDateTime.parse(catchUp));
        assertThat(following).isEqualTo(ZonedDateTime.parse(after));
    }

    @ParameterizedTest
    @CsvSource({
        "0 * * * *, 2025-03-09T01:00-05:00[America/New_York], 2025-03-09T03:00-04:00[America/New_York]",
        "0 * * * *, 2025-03-09T03:00-04:00[America/New_York], 2025-03-09T04:00-04:00[America/New_York]",
        "'0 2,3 * * *', 2025-03-08T03:00-05:00[America/New_York], 2025-03-09T03:00-04:00[America/New_York]",
        "'0 2,3 * * *', 2025-03-09T03:00-04:00[America/New_York], 2025-03-10T02:00-04:00[America/New_York]",
        "30 1 * * *, 2025-11-01T01:30-04:00[America/New_York], 2025-11-02T01:30-04:00[America/New_York]",
        "30 1 * * *, 2025-11-02T01:30-04:00[America/New_York], 2025-11-03T01:30-05:00[America/New_York]"
    })
    void shouldNotAddARunWhenTheDaylightSavingChangeIsAlreadyCovered(String cron, String last, String expected) throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron(cron).timezone("America/New_York").build();

        ZonedDateTime next = trigger.nextEvaluationDate(conditionContext(trigger), Optional.of(triggerContext(ZonedDateTime.parse(last), trigger)));

        assertThat(next).isEqualTo(ZonedDateTime.parse(expected));
    }

    @Test
    void shouldReportTheSpringForwardRunWhenEvaluatedAtIt() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 2 * * *").timezone("America/New_York").build();
        ZonedDateTime catchUp = ZonedDateTime.parse("2025-03-09T03:00-04:00[America/New_York]");

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(conditionContext(trigger), triggerContext(catchUp, trigger));

        assertThat(evaluate).isPresent();
        var vars = evaluate.get().trigger().getVariables();
        assertThat(dateFromVars((String) vars.get("date"), catchUp)).isEqualTo(catchUp);
        assertThat(dateFromVars((String) vars.get("previous"), catchUp)).isEqualTo(ZonedDateTime.parse("2025-03-08T02:00-05:00[America/New_York]"));
        assertThat(dateFromVars((String) vars.get("next"), catchUp)).isEqualTo(ZonedDateTime.parse("2025-03-10T02:00-04:00[America/New_York]"));
    }

    private static TriggerContext triggerContext(ZonedDateTime date, Schedule schedule) {
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .namespace("io.kestra.unittest")
            .revision(1)
            .variables(Map.of("custom_var", "VARIABLE VALUE"))
            .tasks(
                Collections.singletonList(
                    Return.builder()
                        .id("test")
                        .type(Return.class.getName())
                        .format(Property.ofValue("test"))
                        .build()
                )
            )
            .build();

        return TriggerContext.builder()
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .triggerId(schedule.getId())
            .date(date)
            .build();
    }

    @Test
    void success() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 1 * *").build();

        ZonedDateTime date = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(0)
            .withMinute(0)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        assertThat(evaluate.get().labels()).hasSize(2);
        assertTrue(evaluate.get().labels().stream().anyMatch(label -> label.key().equals(Label.CORRELATION_ID)));
        assertTrue(evaluate.get().labels().stream().anyMatch(label -> label.equals(new Label(Label.FROM, "trigger"))));
        var vars = evaluate.get().trigger().getVariables();
        var inputs = evaluate.get().inputs();

        assertThat(dateFromVars((String) vars.get("date"), date)).isEqualTo(date);
        assertThat(dateFromVars((String) vars.get("next"), date)).isEqualTo(date.plusMonths(1));
        assertThat(dateFromVars((String) vars.get("previous"), date)).isEqualTo(date.minusMonths(1));
        // the flow's labels are deliberately absent: the execution takes them from the flow processed for
        // runtime when it is created, so carrying the raw flow's here would let them override governance
        assertThat(evaluate.get().labels()).doesNotContain(
            new Label("flow-label-1", "flow-label-1"),
            new Label("flow-label-2", "flow-label-2")
        );
        assertThat(inputs.size()).isEqualTo(2);
        assertThat(inputs.get("input1")).isNull();
        assertThat(inputs.get("input2")).isEqualTo("default");
    }

    @Test
    void successWithInput() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 1 * *").inputs(Map.of("input1", "input1")).build();

        ZonedDateTime date = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(0)
            .withMinute(0)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        assertThat(evaluate.get().labels()).hasSize(2);
        assertTrue(evaluate.get().labels().stream().anyMatch(label -> label.key().equals(Label.CORRELATION_ID)));
        assertTrue(evaluate.get().labels().stream().anyMatch(label -> label.equals(new Label(Label.FROM, "trigger"))));
        var inputs = evaluate.get().inputs();

        assertThat(inputs.size()).isEqualTo(2);
        assertThat(inputs.get("input1")).isEqualTo("input1");
        assertThat(inputs.get("input2")).isEqualTo("default");
    }

    @Test
    void success_withLabels() throws Exception {
        var scheduleTrigger = Schedule.builder()
            .id("schedule").type(Schedule.class.getName())
            .cron("0 0 1 * *")
            .labels(
                List.of(
                    new Label("trigger-label-1", "trigger-label-1"),
                    new Label("trigger-label-2", "{{ 'trigger-label-2' }}"),
                    new Label("trigger-label-3", "{{ null }}"),
                    new Label("system.replay", "replay"),
                    new Label("system.test", "test")
                )
            )
            .build();
        var conditionContext = conditionContext(scheduleTrigger);
        var date = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(0)
            .withMinute(0)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);
        var triggerContext = triggerContext(date, scheduleTrigger);

        Optional<TriggerEvaluationResult> evaluate = scheduleTrigger.eval(conditionContext, triggerContext);

        assertThat(evaluate.isPresent()).isTrue();
        assertThat(evaluate.get().labels()).doesNotContain(new Label("system.replay", "replay"));
        assertThat(evaluate.get().labels()).doesNotContain(new Label("system.test", "test"));
        assertThat(evaluate.get().labels()).contains(new Label("trigger-label-1", "trigger-label-1"));
        assertThat(evaluate.get().labels()).contains(new Label("trigger-label-2", "trigger-label-2"));
        assertThat(evaluate.get().labels()).doesNotContain(new Label("trigger-label-3", ""));
    }

    @ParameterizedTest
    @ValueSource(strings = { "date", "next", "previous" })
    void shouldRenderScheduleInputsWithTriggerDates(String field) throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("* * * * *")
            .timezone("America/New_York")
            .inputs(Map.of("input1", "{{ trigger." + field + " }}"))
            .build();
        ZonedDateTime date = ZonedDateTime.parse("2025-01-15T08:00:00-05:00[America/New_York]");

        Optional<TriggerEvaluationResult> result = trigger.eval(conditionContext(trigger), triggerContext(date, trigger));

        assertThat(result).isPresent();
        ZonedDateTime expected = switch (field) {
            case "next" -> date.plusMinutes(1);
            case "previous" -> date.minusMinutes(1);
            default -> date;
        };
        assertThat(dateFromVars((String) result.get().inputs().get("input1"), date)).isEqualTo(expected);
        assertThat(result.get().inputs()).containsEntry("input2", "default");
    }

    @Test
    void shouldRenderBackfillInputsWithHistoricalTriggerDatesAndOverrideScheduleInputs() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("* * * * *")
            .timezone("America/New_York")
            .inputs(Map.of("input1", "{{ trigger.date }}", "input2", "schedule value"))
            .build();
        ZonedDateTime date = ZonedDateTime.parse("2025-01-15T08:00:00-05:00[America/New_York]");
        TriggerContext context = triggerContext(ZonedDateTime.now(), trigger).toBuilder()
            .backfill(
                Backfill.builder()
                    .currentDate(date)
                    .end(date.plusHours(1))
                    .inputs(Map.of("input2", "{{ trigger.previous }}"))
                    .build()
            )
            .build();

        Optional<TriggerEvaluationResult> result = trigger.eval(conditionContext(trigger), context);

        assertThat(result).isPresent();
        assertThat(dateFromVars((String) result.get().inputs().get("input1"), date)).isEqualTo(date);
        assertThat(dateFromVars((String) result.get().inputs().get("input2"), date)).isEqualTo(date.minusMinutes(1));
    }

    @Test
    void everyMinute() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("* * * * *").build();

        ZonedDateTime date = ZonedDateTime.now()
            .minus(Duration.ofMinutes(1))
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .plus(Duration.ofMinutes(1));

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var vars = evaluate.get().trigger().getVariables();

        assertThat(dateFromVars((String) vars.get("date"), date)).isEqualTo(date);
        assertThat(dateFromVars((String) vars.get("next"), date)).isEqualTo(date.plus(Duration.ofMinutes(1)));
        assertThat(dateFromVars((String) vars.get("previous"), date)).isEqualTo(date.minus(Duration.ofMinutes(1)));
    }

    @Test
    void everySecond() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("* * * * * *").withSeconds(true).build();

        ZonedDateTime date = ZonedDateTime.now()
            .truncatedTo(ChronoUnit.SECONDS)
            .minus(Duration.ofSeconds(1));

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var vars = evaluate.get().trigger().getVariables();

        assertThat(dateFromVars((String) vars.get("date"), date)).isEqualTo(date);
        assertThat(dateFromVars((String) vars.get("next"), date)).isEqualTo(date.plus(Duration.ofSeconds(1)));
        assertThat(dateFromVars((String) vars.get("previous"), date)).isEqualTo(date.minus(Duration.ofSeconds(1)));
    }

    @Test
    void shouldNotReturnExecutionForBackFillWhenCurrentDateIsBeforeScheduleDate() throws Exception {
        // Given
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron(TEST_CRON_EVERYDAY_AT_8).build();
        ZonedDateTime now = ZonedDateTime.now();
        TriggerContext triggerContext = triggerContext(now, trigger).toBuilder()
            .backfill(
                Backfill
                    .builder()
                    .currentDate(now.with(LocalTime.MIN))
                    .end(now.with(LocalTime.MAX))
                    .build()
            ).build();
        // When
        Optional<TriggerEvaluationResult> result = trigger.eval(conditionContext(trigger), triggerContext);
        // Then
        assertThat(result.isEmpty()).isTrue();
    }

    @Test
    void shouldReturnExecutionForBackFillWhenCurrentDateIsAfterScheduleDate() throws Exception {
        // Given
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron(TEST_CRON_EVERYDAY_AT_8).build();
        ZonedDateTime now = ZonedDateTime.of(2025, 1, 1, 0, 0, 0, 0, ZoneId.systemDefault());
        TriggerContext triggerContext = triggerContext(now, trigger).toBuilder()
            .backfill(
                Backfill
                    .builder()
                    .currentDate(now.with(LocalTime.MIN).plus(Duration.ofHours(8)))
                    .end(now.with(LocalTime.MAX))
                    .build()
            )
            .build();
        // When
        Optional<TriggerEvaluationResult> result = trigger.eval(conditionContext(trigger), triggerContext);

        // Then
        assertThat(result.isPresent()).isTrue();
    }

    @Test
    void shouldThrowWhenCronHasNoValidCalendarDate() {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("0 0 30 2 *")
            .build();

        assertThatThrownBy(trigger::nextEvaluationDate)
            .isInstanceOf(InvalidTriggerConfigurationException.class)
            .hasMessageContaining("0 0 30 2 *");

        assertThatThrownBy(() -> trigger.nextEvaluationDate(conditionContext(trigger), Optional.empty()))
            .isInstanceOf(InvalidTriggerConfigurationException.class)
            .hasMessageContaining("0 0 30 2 *");
    }

    @Test
    void shouldReturnEmptyWhenEvaluatingWithNullDate() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("0 0 * * *")
            .build();

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            TriggerContext.builder().date(null).build()
        );

        assertThat(evaluate).isEmpty();
    }

    @Test
    void noBackfillNextDate() {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 * * *").build();
        ZonedDateTime next = trigger.nextEvaluationDate(conditionContext(trigger), Optional.empty());

        assertThat(next.getDayOfMonth()).isEqualTo(ZonedDateTime.now().plusDays(1).getDayOfMonth());
    }

    @Test
    void noBackfillNextDateContext() {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 * * *").timezone("Europe/Paris").build();
        ZonedDateTime date = ZonedDateTime.parse("2020-01-01T00:00:00+01:00[Europe/Paris]");
        ZonedDateTime next = trigger.nextEvaluationDate(conditionContext(trigger), Optional.of(triggerContext(date, trigger)));

        assertThat(next.format(DateTimeFormatter.ISO_LOCAL_DATE)).isEqualTo(date.plusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE));
    }

    @Test
    void systemBackfillChangedFromCronExpression() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("30 0 1 * *").build();

        ZonedDateTime date = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(0)
            .withMinute(45)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);

        ZonedDateTime expected = date.withMinute(30)
            .plusMonths(1);

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var vars = evaluate.get().trigger().getVariables();
        assertThat(dateFromVars((String) vars.get("date"), expected)).isEqualTo(expected);
        assertThat(dateFromVars((String) vars.get("next"), expected)).isEqualTo(expected.plusMonths(1));
        assertThat(dateFromVars((String) vars.get("previous"), expected)).isEqualTo(expected.minusMonths(1));
    }

    @Test
    void conditions() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("0 12 * * 1")
            .timezone("Europe/Paris")
            .when("{{isDayWeekInMonth(trigger.date, 'MONDAY', 'FIRST')}}")
            .build();

        ZonedDateTime date = ZonedDateTime.parse("2021-08-02T12:00:00+02:00");
        ZonedDateTime previous = ZonedDateTime.parse("2021-07-05T12:00:00+02:00");
        ZonedDateTime next = ZonedDateTime.parse("2021-09-06T12:00:00+02:00");

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var execution = evaluate.get();
        if (execution.trigger() != null && execution.trigger().getVariables() != null) {
            var vars = execution.trigger().getVariables();
            assertThat(dateFromVars((String) vars.get("date"), date)).isEqualTo(date);
            assertThat(dateFromVars((String) vars.get("next"), next)).isEqualTo(next);
            assertThat(dateFromVars((String) vars.get("previous"), previous)).isEqualTo(previous);
        }
    }

    @ParameterizedTest
    @CsvSource(
        {
            "2024-02-29T11:00:00+05:30, 2024-01-31T11:00:00+05:30, 2024-03-31T11:00:00+05:30",
            "2025-02-28T11:00:00+05:30, 2025-01-31T11:00:00+05:30, 2025-03-31T11:00:00+05:30",
            "2025-04-30T11:00:00+05:30, 2025-03-31T11:00:00+05:30, 2025-05-31T11:00:00+05:30"
        }
    )
    void shouldWalkPreviousAndNextMonthEndsWhenUsingAWhenCondition(String current, String previous, String next) throws Exception {
        // Daily cron deliberately exercises the when condition's previous/next walk; monthly schedules use cron L.
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("0 11 * * *")
            .timezone("Asia/Kolkata")
            .when("{{ isLastDayOfMonth(trigger.date) }}")
            .build();
        ZonedDateTime date = ZonedDateTime.parse(current);
        var evaluated = trigger.eval(conditionContext(trigger), triggerContext(date, trigger));

        assertThat(evaluated).isPresent();
        var variables = evaluated.orElseThrow().trigger().getVariables();
        assertThat(dateFromVars((String) variables.get("date"), date)).isEqualTo(date);
        assertThat(dateFromVars((String) variables.get("previous"), ZonedDateTime.parse(previous))).isEqualTo(ZonedDateTime.parse(previous));
        assertThat(dateFromVars((String) variables.get("next"), ZonedDateTime.parse(next))).isEqualTo(ZonedDateTime.parse(next));
    }

    @Test
    void isDateBetweenConditions() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("0 12 * * 1")
            .timezone("Europe/Paris")
            .when("{{ isDateBetween(trigger.date, '2021-07-27T00:00:00Z', '2021-08-03T00:00:00Z') }}")
            .build();

        ZonedDateTime date = ZonedDateTime.parse("2021-08-02T12:00:00+02:00");

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var vars = evaluate.get().trigger().getVariables();
        assertThat(dateFromVars((String) vars.get("date"), date)).isEqualTo(date);
        assertThat(vars).doesNotContainKeys("previous", "next");
    }

    @Test
    void shouldReturnAFailedExecutionWhenTheWhenConditionCannotBeRendered() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("0 0 1 * *")
            .when("{{ nonExistingFunction() }}")
            .build();

        ZonedDateTime date = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(0)
            .withMinute(0)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate).isPresent();
        assertThat(evaluate.orElseThrow().stateType()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void impossibleNextConditions() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("0 12 * * 1")
            .timezone("Europe/Paris")
            .when("{{trigger.date < '2021-08-02T12:00:00+02:00'}}")
            .build();

        ZonedDateTime date = ZonedDateTime.parse("2021-08-02T12:00:00+02:00");
        ZonedDateTime previous = ZonedDateTime.parse("2021-07-26T12:00:00+02:00");

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var execution = evaluate.get();
        var vars = execution.trigger().getVariables();
        if (vars != null) {
            assertThat(dateFromVars((String) vars.get("date"), date)).isEqualTo(date);
            assertThat(dateFromVars((String) vars.get("previous"), previous)).isEqualTo(previous);
            assertThat(vars.containsKey("next")).isFalse();
        }
    }

    @Test
    void neverMatchingWhenOnFrequentCronDoesNotHangTheEvaluation() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("* * * * * *")
            .withSeconds(true)
            .when("{{ false }}")
            .build();

        AtomicInteger tickCount = new AtomicInteger();
        Optional<ZonedDateTime> next = trigger.findNextDateMatchingConditions(
            countingExecutionTime(trigger.executionTime(), tickCount),
            conditionContext(trigger),
            ZonedDateTime.now()
        );

        assertThat(next).isEmpty();
        // A 10-year lookahead on a per-second cron would otherwise walk ~315M ticks (3 calls/tick
        // internally): bounding against the cap, with margin for that internal call count, proves
        // the iteration bound kicked in rather than the year bound.
        assertThat(tickCount.get())
            .as("the tick walk must be bounded by an iteration cap, not just a 10-year lookahead")
            .isBetween(Schedule.MAX_WHEN_CONDITION_ITERATIONS, Schedule.MAX_WHEN_CONDITION_ITERATIONS * 10);
    }

    private static ExecutionTime countingExecutionTime(ExecutionTime delegate, AtomicInteger counter) {
        return new ExecutionTime() {
            @Override
            public Optional<ZonedDateTime> nextExecution(ZonedDateTime date) {
                counter.incrementAndGet();
                return delegate.nextExecution(date);
            }

            @Override
            public Optional<Duration> timeToNextExecution(ZonedDateTime date) {
                return delegate.timeToNextExecution(date);
            }

            @Override
            public Optional<ZonedDateTime> lastExecution(ZonedDateTime date) {
                return delegate.lastExecution(date);
            }

            @Override
            public Optional<Duration> timeFromLastExecution(ZonedDateTime date) {
                return delegate.timeFromLastExecution(date);
            }

            @Override
            public boolean isMatch(ZonedDateTime date) {
                return delegate.isMatch(date);
            }
        };
    }

    @Test
    void lateMaximumDelay() {
        Schedule trigger = Schedule.builder()
            .id("schedule").type(Schedule.class.getName())
            .cron("* * * * *")
            .lateMaximumDelay(Duration.ofMinutes(5))
            .build();

        ZonedDateTime date = ZonedDateTime.now().minusMinutes(15);
        ZonedDateTime expected = ZonedDateTime.now().minusMinutes(4)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS);

        ZonedDateTime evaluate = trigger.nextEvaluationDate(
            conditionContext(trigger),
            Optional.of(
                TriggerContext.builder()
                    .date(date)
                    .build()
            )
        );

        assertThat(evaluate).isEqualTo(expected);

    }

    @Test
    void hourly() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule").type(Schedule.class.getName())
            .cron("@hourly")
            .build();

        ZonedDateTime date = ZonedDateTime.now().minusHours(1).withMinute(0).withSecond(0).withNano(0);

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            TriggerContext.builder()
                .date(date)
                .namespace("io.kestra.tests")
                .flowId(IdUtils.create())
                .build()
        );

        assertThat(evaluate.isPresent()).isTrue();
        var vars = evaluate.get().trigger().getVariables();
        assertThat(dateFromVars((String) vars.get("date"), date)).isEqualTo(date);
    }

    @Test
    void timezone() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("12 9 1 * *").timezone("America/New_York").build();

        ZonedDateTime date = ZonedDateTime.now()
            .withZoneSameLocal(ZoneId.of("America/New_York"))
            .withMonth(5)
            .withDayOfMonth(1)
            .withHour(9)
            .withMinute(12)
            .withSecond(0)
            .withYear(2022)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContext(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var vars = evaluate.get().trigger().getVariables();

        assertThat(dateFromVars((String) vars.get("date"), date)).isEqualTo(date);
        assertThat(ZonedDateTime.parse((String) vars.get("date")).getZone().getId()).isEqualTo("-04:00");
        assertThat(dateFromVars((String) vars.get("next"), date)).isEqualTo(date.plusMonths(1));
        assertThat(dateFromVars((String) vars.get("previous"), date)).isEqualTo(date.minusMonths(1));
    }

    @Test
    void timezone_with_backfile() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule").type(Schedule.class.getName())
            .cron(TEST_CRON_EVERYDAY_AT_8)
            .timezone("America/New_York")
            .build();

        ZonedDateTime fixedDate = ZonedDateTime.parse("2025-01-15T00:00:00-05:00[America/New_York]");
        TriggerContext triggerContext = triggerContext(fixedDate, trigger).toBuilder()
            .backfill(
                Backfill
                    .builder()
                    .currentDate(ZonedDateTime.parse("2025-01-15T08:00-05:00[America/New_York]"))
                    .end(ZonedDateTime.parse("2025-01-16T07:00-05:00[America/New_York]"))
                    .build()
            )
            .build();
        // When
        Optional<TriggerEvaluationResult> result = trigger.eval(conditionContext(trigger), triggerContext);

        // Then
        assertThat(result.isPresent()).isTrue();
    }

    @Test
    void successWithMultiselectInputDefaults() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 1 * *").build();

        ZonedDateTime date = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(0)
            .withMinute(0)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContextWithMultiselectInput(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var inputs = evaluate.get().inputs();

        // Verify MULTISELECT input with explicit defaults works correctly
        assertThat(inputs.get("multiselectInput")).isEqualTo(List.of("option1", "option2"));
    }

    @Test
    void successWithMultiselectInputAutoSelectFirst() throws Exception {
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 1 * *").build();

        ZonedDateTime date = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(0)
            .withMinute(0)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContextWithMultiselectAutoSelectFirst(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var inputs = evaluate.get().inputs();

        // Verify MULTISELECT input with autoSelectFirst defaults to first option
        assertThat(inputs.get("multiselectAutoSelect")).isEqualTo(List.of("first"));
    }

    @Test
    void successWithMultiselectInputProvidedValue() throws Exception {
        // Test that provided values override defaults for MULTISELECT
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("0 0 1 * *")
            .inputs(Map.of("multiselectInput", List.of("option3")))
            .build();

        ZonedDateTime date = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(0)
            .withMinute(0)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);

        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContextWithMultiselectInput(trigger),
            triggerContext(date, trigger)
        );

        assertThat(evaluate.isPresent()).isTrue();
        var inputs = evaluate.get().inputs();

        // Verify provided value overrides defaults
        assertThat(inputs.get("multiselectInput")).isEqualTo(List.of("option3"));
    }

    @Test
    void shouldRenderInputDefaultsReferencingFlowLabels() throws Exception {
        // Given
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 1 * *").build();

        ZonedDateTime date = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(0)
            .withMinute(0)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS)
            .minusMonths(1);

        // When
        Optional<TriggerEvaluationResult> evaluate = trigger.eval(
            conditionContextWithLabelInput(trigger),
            triggerContext(date, trigger)
        );

        // Then
        assertThat(evaluate).isPresent();
        assertThat(evaluate.get().inputs()).containsEntry("labelEcho", "platform/critical");
        // the flow's labels are exposed for rendering only, never carried by the execution the executor creates
        assertThat(evaluate.get().labels()).doesNotContain(new Label("team", "platform"), new Label("app.tier", "critical"));
    }

    private ConditionContext conditionContext(AbstractTrigger trigger) {
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .namespace("io.kestra.tests")
            .labels(
                List.of(
                    new Label("flow-label-1", "flow-label-1"),
                    new Label("flow-label-2", "flow-label-2")
                )
            )
            .variables(Map.of("custom_var", "VARIABLE VALUE"))
            .inputs(
                List.of(
                    StringInput.builder().id("input1").type(Type.STRING).required(false).build(),
                    StringInput.builder().id("input2").type(Type.STRING).defaults(Property.ofValue("default")).build()
                )
            )
            .build();

        TriggerContext triggerContext = TriggerContext.builder()
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .triggerId(trigger.getId())
            .build();

        return ConditionContext.builder()
            .runContext(runContextInitializer.forScheduler((DefaultRunContext) runContextFactory.of(), triggerContext, trigger))
            .flow(flow)
            .build();
    }

    private ConditionContext conditionContextWithMultiselectInput(AbstractTrigger trigger) {
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .namespace("io.kestra.tests")
            .labels(
                List.of(
                    new Label("flow-label-1", "flow-label-1"),
                    new Label("flow-label-2", "flow-label-2")
                )
            )
            .variables(Map.of("custom_var", "VARIABLE VALUE"))
            .inputs(
                List.of(
                    MultiselectInput.builder()
                        .id("multiselectInput")
                        .type(Type.MULTISELECT)
                        .values(
                            List.of(
                                new io.kestra.core.models.flows.input.ValueOption("option1", "option1"),
                                new io.kestra.core.models.flows.input.ValueOption("option2", "option2"),
                                new io.kestra.core.models.flows.input.ValueOption("option3", "option3")
                            )
                        )
                        .defaults(Property.ofValue(List.of("option1", "option2")))
                        .build()
                )
            )
            .build();

        TriggerContext triggerContext = TriggerContext.builder()
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .triggerId(trigger.getId())
            .build();

        return ConditionContext.builder()
            .runContext(
                runContextInitializer.forScheduler(
                    (DefaultRunContext) runContextFactory.of(),
                    triggerContext, trigger
                )
            )
            .flow(flow)
            .build();
    }

    private ConditionContext conditionContextWithMultiselectAutoSelectFirst(AbstractTrigger trigger) {
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .namespace("io.kestra.tests")
            .labels(
                List.of(
                    new Label("flow-label-1", "flow-label-1"),
                    new Label("flow-label-2", "flow-label-2")
                )
            )
            .variables(Map.of("custom_var", "VARIABLE VALUE"))
            .inputs(
                List.of(
                    MultiselectInput.builder()
                        .id("multiselectAutoSelect")
                        .type(Type.MULTISELECT)
                        .values(
                            List.of(
                                new io.kestra.core.models.flows.input.ValueOption("first", "first"),
                                new io.kestra.core.models.flows.input.ValueOption("second", "second"),
                                new io.kestra.core.models.flows.input.ValueOption("third", "third")
                            )
                        )
                        .autoSelectFirst(true)
                        .build()
                )
            )
            .build();

        TriggerContext triggerContext = TriggerContext.builder()
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .triggerId(trigger.getId())
            .build();

        return ConditionContext.builder()
            .runContext(
                runContextInitializer.forScheduler(
                    (DefaultRunContext) runContextFactory.of(),
                    triggerContext, trigger
                )
            )
            .flow(flow)
            .build();
    }

    private ConditionContext conditionContextWithLabelInput(AbstractTrigger trigger) {
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .namespace("io.kestra.tests")
            .labels(
                List.of(
                    new Label("team", "platform"),
                    new Label("app.tier", "critical")
                )
            )
            .inputs(
                List.of(
                    StringInput.builder()
                        .id("labelEcho")
                        .type(Type.STRING)
                        .required(false)
                        // dotted keys are nested by Label.toNestedMap, so dot notation is the only working form
                        .defaults(Property.ofExpression("{{ labels.team }}/{{ labels.app.tier }}"))
                        .build()
                )
            )
            .build();

        TriggerContext triggerContext = TriggerContext.builder()
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .triggerId(trigger.getId())
            .build();

        return ConditionContext.builder()
            .runContext(
                runContextInitializer.forScheduler(
                    (DefaultRunContext) runContextFactory.of(),
                    triggerContext, trigger
                )
            )
            .flow(flow)
            .build();
    }

    private ZonedDateTime dateFromVars(String date, ZonedDateTime expected) {
        return ZonedDateTime.parse(date).withZoneSameInstant(expected.getZone());
    }

    @Test
    void testLastDayCron() throws Exception {
        Schedule trigger = Schedule.builder()
            .id("schedule")
            .type(Schedule.class.getName())
            .cron("0 12 L * *")
            .build();

        ZonedDateTime now = ZonedDateTime.now()
            .withDayOfMonth(1)
            .withHour(12)
            .withMinute(0)
            .withSecond(0)
            .truncatedTo(ChronoUnit.SECONDS);

        ZonedDateTime expected = now
            .withDayOfMonth(now.toLocalDate().lengthOfMonth());

        ZonedDateTime next = trigger.nextEvaluationDate(
            conditionContext(trigger),
            Optional.of(triggerContext(now, trigger))
        );

        assertThat(next).isNotNull();
        assertThat(next.getDayOfMonth()).isEqualTo(expected.getDayOfMonth());
        assertThat(next.getHour()).isEqualTo(12);
        assertThat(next.getMinute()).isEqualTo(0);
        assertThat(next.getSecond()).isEqualTo(0);
    }
}

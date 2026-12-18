<template>
    <div
        v-if="!hideHeader"
        data-test="task-run-line"
        :data-task-run-id="currentTaskRun.id"
        class="taskrun-header"
        :style="{'--depth': depth}"
    >
        <div>
            <KsIcon
                data-test="task-run-line-toggle-show-attempt"
                v-if="!taskRunId && shouldDisplayChevron(currentTaskRun)"
                @click.stop="() => emit('toggleShowAttempt', (attemptUid(currentTaskRun.id, selectedAttemptNumberByTaskRunId[currentTaskRun.id])))"
            >
                <ChevronDown
                    v-if="shownAttemptsUid.includes(attemptUid(currentTaskRun.id, selectedAttemptNumberByTaskRunId[currentTaskRun.id]))"
                />
                <ChevronRight v-else />
            </KsIcon>
        </div>
        <div class="task-icon">
            <TaskIcon
                :cls="taskType(currentTaskRun)"
                v-if="taskType(currentTaskRun)"
                onlyIcon
                :loadIcon="pluginsStore.loadIcon"
            />
        </div>

        <div
            class="task-id"
            :id="`attempt-${selectedAttemptNumberByTaskRunId[currentTaskRun.id]}-${currentTaskRun.id}`"
        >
            <KsTooltip>
                <template #content>
                    {{ $t("from") }} :
                    {{ formatAttemptDate(selectedAttempt(currentTaskRun).state.startDate) }}
                    <br>
                    {{ $t("to") }} :
                    {{ formatAttemptDate(selectedAttempt(currentTaskRun).state.endDate) }}
                    <br>
                    <Clock />
                    <strong>{{ $t("duration") }}:</strong>
                    {{ formatAttemptDuration(selectedAttempt(currentTaskRun).state.duration) }}
                </template>
                <span>
                    <span class="task-id-title">{{ currentTaskRun.taskId }}</span>
                    <small v-if="currentTaskRun.value">
                        {{ currentTaskRun.value }}
                    </small>
                </span>
            </KsTooltip>
        </div>

        <div class="task-duration">
            <small>
                <Duration :histories="currentTaskRun.state.histories" :attemptCount="currentTaskRun.attempts?.length" :subject="currentTaskRun.taskId" :stoppedAt />
            </small>
        </div>

        <div v-if="executionsStore.isReusedTaskRun(followedExecution.id, currentTaskRun.id)">
            <KsTooltip>
                <template #content>
                    <div v-if="reusedSource">
                        {{ $t("playground.reuse.outputs_reused_from", reusedSource) }}
                    </div>
                    <div>{{ $t("reused_task_run.tooltip", {date: formatAttemptDate(currentTaskRun.state.startDate)}) }}</div>
                </template>
                <KsTag size="small" truncate data-test="task-run-reused">
                    {{ reusedSource ? $t("playground.reuse.outputs_reused_from", {...reusedSource, id: reusedSource.id.slice(0, 8)}) : $t("reused_task_run.label") }}
                </KsTag>
            </KsTooltip>
        </div>

        <div class="task-status">
            <KsExecutionStatus
                data-test="task-run-line-navigate-to-state-filter"
                size="small"
                :status="currentTaskRun.state.current"
                clickable
                :aria-label="$t('filter by status', {status: currentTaskRun.state.current})"
                @click.stop="navigateToStateFilter(currentTaskRun.state.current)"
            />
        </div>

        <slot name="buttons" />

        <TaskRunActions
            :taskRun="currentTaskRun"
            :execution="followedExecution"
            :flow="flow"
            :attemptIndex="selectedAttemptNumberByTaskRunId[currentTaskRun.id] ?? 0"
            :forcedAttemptNumber="forcedAttemptNumber"
            :attemptLogs="logsWithIndexByAttemptUid[attemptUid(currentTaskRun.id, selectedAttemptNumberByTaskRunId[currentTaskRun.id])] ?? []"
            @follow="emit('follow', $event)"
            @update-logs="emit('update-logs', $event)"
        />
    </div>
    <div class="attempt-header" :class="{'attempt-header--flush': hideHeader}">
        <KsSelect
            data-test="task-run-line-attempt-select"
            class="attempt-select"
            :modelValue="selectedAttemptNumberByTaskRunId[currentTaskRun.id]"
            @change="emit('swapDisplayedAttempt', {taskRunId: currentTaskRun.id, attemptNumber: $event})"
            :disabled="!currentTaskRun.attempts || currentTaskRun.attempts?.length <= 1"
        >
            <template #label="{value}">
                {{ `${$t('attempt')} ${(value ?? 0) + 1}/${attempts(currentTaskRun).length}` }}
            </template>
            <KsOption
                v-for="(_, index) in attempts(currentTaskRun)"
                :key="`attempt-${index}-${currentTaskRun.id}`"
                :value="index"
                :label="`${$t('attempt')} ${index + 1}`"
            />
        </KsSelect>

        <div v-if="hideHeader || attempts(currentTaskRun).length > 1" class="task-status">
            <KsExecutionStatus size="small" :status="selectedAttempt(currentTaskRun).state.current" />
        </div>

        <div class="task-duration">
            <small>
                <Duration
                    :histories="selectedAttempt(currentTaskRun).state.histories"
                    :subject="`${currentTaskRun.taskId}, ${$t('attempt')} ${(selectedAttemptNumberByTaskRunId[currentTaskRun.id] ?? 0) + 1}`"
                    :stoppedAt
                />
            </small>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import {State, KsExecutionStatus, groupBy} from "@kestra-io/design-system"
    import TaskIcon from "../plugins/TaskIcon.vue"
    import TaskRunActions from "./TaskRunActions.vue"
    import {useStateFilter} from "../filter/composables/useStateFilter"
    import Clock from "vue-material-design-icons/Clock.vue"
    import ChevronRight from "vue-material-design-icons/ChevronRight.vue"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import * as FlowUtils from "../../utils/flowUtils"
    import {Duration} from "@kestra-io/topology"
    import {usePluginsStore} from "../../stores/plugins"
    import {date as dateFilter, humanizeDuration} from "../../utils/filters"
    import type {FlowForExecution, LogEntry, TaskRunAttempt} from "@kestra-io/kestra-sdk"
    import {useExecutionsStore, type Execution} from "../../stores/executions"
    import {useGanttTimeline} from "./ganttTimeline"

    const pluginsStore = usePluginsStore()
    const executionsStore = useExecutionsStore()
    const {navigateToStateFilter} = useStateFilter()
    const {stoppedAt} = useGanttTimeline()

    type ExecutionTaskRun = NonNullable<Execution["taskRunList"]>[number]

    type TaskRunWithOutputs = ExecutionTaskRun & {outputs?: {executionId?: string; [key: string]: unknown}}

    interface Props {
        currentTaskRun: TaskRunWithOutputs
        followedExecution: Execution
        flow?: FlowForExecution
        forcedAttemptNumber?: number
        taskRunId?: string
        selectedAttemptNumberByTaskRunId?: Record<string, number>
        shownAttemptsUid?: string[]
        logs?: LogEntry[]
        filter?: string
        hideHeader?: boolean
        depth?: number
    }

    const props = withDefaults(defineProps<Props>(), {
        flow: undefined,
        forcedAttemptNumber: undefined,
        taskRunId: undefined,
        selectedAttemptNumberByTaskRunId: () => ({}),
        shownAttemptsUid: () => [],
        logs: () => [],
        filter: "",
        hideHeader: false,
        depth: 0,
    })

    const emit = defineEmits<{
        toggleShowAttempt: [uid: string]
        swapDisplayedAttempt: [event: {taskRunId: string; attemptNumber: number}]
        follow: [event: unknown]
        "update-logs": [executionId: string]
    }>()

    // computed
    const reusedSource = computed(() => executionsStore.reusedTaskRunSourceOf(props.followedExecution?.id))

    const currentTaskRuns = computed(() =>
        props.followedExecution?.taskRunList?.filter((tr) => props.taskRunId ? tr.id === props.taskRunId : true) ?? [],
    )

    const taskRunById = computed(() =>
        Object.fromEntries(currentTaskRuns.value.map((taskRun) => [taskRun.id, taskRun])),
    )

    const logsWithIndexByAttemptUid = computed(() => {
        let indexedLogs = props.logs
            .filter((logLine) =>
                (logLine?.message ?? "").toLowerCase().includes(props.filter) || isSubflow(logLine.taskRunId ? taskRunById.value[logLine.taskRunId] : undefined),
            )
            .map((logLine, index) => ({...logLine, index}))

        // Remove duplicate logs based on taskRunId and attemptNumber, keeping the one with the highest index (most recent)
        indexedLogs = Array.from(new Set(indexedLogs))

        return groupBy(indexedLogs, (indexedLog) => attemptUid(indexedLog.taskRunId, indexedLog.attemptNumber))
    })

    // methods
    function attempts(taskRun: TaskRunWithOutputs): TaskRunAttempt[] {
        if (props.followedExecution.state.current === State.RUNNING || props.forcedAttemptNumber === undefined) {
            return taskRun.attempts ?? [{state: taskRun.state}]
        }
        return taskRun.attempts ? [taskRun.attempts[props.forcedAttemptNumber]] : []
    }

    function isSubflow(taskRun: TaskRunWithOutputs | undefined): boolean {
        return !!taskRun?.outputs?.executionId
    }

    function selectedAttempt(taskRun: TaskRunWithOutputs): TaskRunAttempt {
        return attempts(taskRun)[props.selectedAttemptNumberByTaskRunId[taskRun.id] ?? 0]
    }

    function taskType(taskRun: TaskRunWithOutputs | undefined): string | undefined {
        if (!taskRun) return undefined
        const task = FlowUtils.findTaskById(props.flow, taskRun.taskId)
        const parentTaskRunId = taskRun.parentTaskRunId
        if (task === undefined && parentTaskRunId) {
            return taskType(taskRunById.value[parentTaskRunId])
        }
        return task?.type
    }

    function attemptUid(taskRunId: LogEntry["taskRunId"], attemptNumber: LogEntry["attemptNumber"]): string {
        return `${taskRunId}-${attemptNumber}`
    }

    // An attempt that is still running has no end date or final duration yet.
    function formatAttemptDate(value?: string | null): string {
        return value ? dateFilter(value) : ""
    }

    function formatAttemptDuration(value?: string | null): string {
        return value ? humanizeDuration(value) : ""
    }

    function shouldDisplayChevron(taskRun: TaskRunWithOutputs): boolean {
        return shouldDisplayLogs(taskRun.id)
    }

    function shouldDisplayLogs(taskRunId: string): boolean {
        return !!(logsWithIndexByAttemptUid.value[attemptUid(taskRunId, props.selectedAttemptNumberByTaskRunId[taskRunId])])
    }
</script>

<style scoped>
    .taskrun-header,
    .attempt-header {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-1) var(--ks-spacing-4);
        border-bottom: 1px solid var(--ks-border-default);

        & > * {
            display: flex;
            align-items: center;
        }

        small {
            font-family: var(--kel-font-family-monospace);
            font-size: var(--ks-font-size-xs);
        }

        .task-duration {
            display: none;

            @media (min-width: 768px) {
                display: inline-block;
            }

            small {
                white-space: nowrap;
                color: var(--ks-text-secondary);
                line-height: 1;
                margin-inline-end: var(--ks-spacing-1);
            }
        }
    }

    .taskrun-header {
        background-color: var(--ks-bg-surface);
        padding-left: calc(var(--ks-spacing-4) + var(--depth, 0) * var(--ks-spacing-5));

        .task-icon {
            display: none;
            flex-shrink: 0;
            width: var(--ks-spacing-6);
            height: var(--ks-spacing-6);
            border-radius: var(--ks-radius-base);

            @media (min-width: 768px) {
                display: inline-block;
            }
        }

        .task-id {
            flex-grow: 1;
            white-space: nowrap;
            overflow: hidden;
            text-overflow: ellipsis;

            span span {
                color: var(--ks-text-primary);
                font-size: var(--ks-font-size-sm);
            }

            .task-id-title {
                margin-inline-end: var(--ks-spacing-1);
                font-weight: var(--ks-font-weight-bold);
            }
        }
    }

    @media (max-width: 767px) {
        .taskrun-header .task-id {
            white-space: normal;
            overflow: visible;
            overflow-wrap: anywhere;
        }
    }

    .attempt-header.attempt-header--flush {
        border-bottom: none;
        padding: 0;
        padding-bottom: 1rem;
    }

    .attempt-header {
        .attempt-select {
            display: none;

            @media (min-width: 768px) {
                display: inline-block;
            }
        }

        .attempt-select {
            --ks-select-height: 32px;
            width: 115px;
            height: 32px;
        }

        .attempt-number {
            background: var(--ks-bg-tag);
            padding: .375rem .75rem;
            white-space: nowrap;
        }
    }
</style>

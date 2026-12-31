<template>
    <DynamicScroller
        v-if="followedExecution && (currentTaskRuns.length > 0 || executionLogs.length > 0)"
        ref="taskRunScroller"
        :items="currentTaskRuns"
        :minItemSize="50"
        keyField="id"
        class="log-wrapper"
        data-test="task-run-scroller"
        data-scroll-key="task-runs"
        :class="{'full-height': fullHeight}"
        :style="fullHeight && taskRunViewportHeight ? {'--task-run-viewport-height': `${taskRunViewportHeight}px`} : undefined"
        :emitUpdate="true"
        @update="emit('scroller-update')"
        @resize="emit('scroller-update')"
    >
        <template #before>
            <KsCard
                v-if="executionLogs.length > 0"
                class="attempt-wrapper"
                shadow="never"
                :bodyStyle="{padding: '0'}"
                data-test="execution-logs"
            >
                <LogLine
                    v-for="item in executionLogs"
                    :key="item.index"
                    class="line"
                    :cursor="logCursor === `${EXECUTION_LOGS_INDEX}/${item.index}`"
                    :dimmed="!!levelToHighlight && levelToHighlight !== item.level"
                    :level="level"
                    :log="item"
                    :excludeMetas="excludeMetas"
                />
            </KsCard>
        </template>
        <template
            #default="{
                item: currentTaskRun,
                index: currentTaskRunIndex,
                active: isTaskRunActive,
            }"
        >
            <DynamicScrollerItem
                v-if="uniqueTaskRunDisplayFilter(asTaskRun(currentTaskRun))"
                class="run"
                :item="asTaskRun(currentTaskRun)"
                :active="isTaskRunActive"
                :data-index="currentTaskRunIndex"
            >
                <KsCard
                    data-test="task-run-details-collapse-card"
                    class="attempt-wrapper"
                    shadow="never"
                    :class="{'attempt-wrapper--transparent': hideTaskHeader, 'fullscreen-attempt': fullHeight}"
                    :bodyStyle="fullHeight ? FULLSCREEN_CARD_BODY_STYLE : {padding: '0'}"
                >
                    <TaskRunLine
                        :currentTaskRun="currentTaskRun"
                        :depth="asTaskRun(currentTaskRun).depth"
                        :followedExecution="followedExecution"
                        :flow="flow"
                        :forcedAttemptNumber="forcedAttemptNumber"
                        :taskRunId="taskRunId"
                        :selectedAttemptNumberByTaskRunId="
                            selectedAttemptNumberByTaskRunId
                        "
                        :shownAttemptsUid="shownAttemptsUid"
                        :logs="filteredLogs"
                        :hideHeader="hideTaskHeader"
                        @toggle-show-attempt="toggleShowAttempt"
                        @swap-displayed-attempt="swapDisplayedAttempt"
                        @update-logs="loadLogs"
                    >
                        <template #buttons>
                            <div id="buttons" />
                        </template>
                    </TaskRunLine>
                    <DynamicScroller
                        v-if="shouldDisplayLogs(currentTaskRun)"
                        :items="
                            displayItemsByAttemptUid[
                                attemptUid(
                                    asTaskRun(currentTaskRun).id,
                                    selectedAttemptNumberByTaskRunId[
                                        asTaskRun(currentTaskRun).id
                                    ],
                                )
                            ] ?? []
                        "
                        :minItemSize="32"
                        keyField="index"
                        class="log-lines"
                        data-test="task-run-log-scroller"
                        :data-scroll-key="asTaskRun(currentTaskRun).id"
                        :class="{'single-line': currentTaskRuns.length === 1, 'full-height': fullHeight}"
                        :emitUpdate="true"
                        @update="handleLogScrollerUpdate"
                        @visible="emit('scroller-update')"
                        :ref="
                            (el) =>
                                logsScrollerRef(
                                    el,
                                    currentTaskRunIndex,
                                    attemptUid(
                                        asTaskRun(currentTaskRun).id,
                                        selectedAttemptNumberByTaskRunId[
                                            asTaskRun(currentTaskRun).id
                                        ],
                                    ),
                                )
                        "
                        @resize="handleLogScrollerResize"
                        @scroll.passive="rememberScrollTop"
                    >
                        <template #default="{item, active}">
                            <DynamicScrollerItem
                                class="entry"
                                :item="item"
                                :active="active"
                                :data-index="item.index"
                            >
                                <template v-if="isLogGroup(item)">
                                    <LogLine
                                        v-for="member in (isGroupExpanded(currentTaskRunIndex, item) ? item.members : item.members.slice(0, 1))"
                                        :key="member.index"
                                        class="line"
                                        :cursor="logCursor === `${currentTaskRunIndex}/${member.index}`"
                                        :dimmed="!!levelToHighlight && levelToHighlight !== member.level"
                                        :level="level"
                                        :log="member"
                                        :excludeMetas="excludeMetas"
                                    />
                                    <button
                                        data-test="task-run-details-toggle-group"
                                        type="button"
                                        class="log-group-more"
                                        :style="{borderLeftColor: `var(--ks-log-border-${item.level?.toLowerCase()})`, fontSize: `${logsFontSize}px`}"
                                        :aria-expanded="isGroupExpanded(currentTaskRunIndex, item)"
                                        @click="toggleGroup(currentTaskRunIndex, item)"
                                    >
                                        <KsIcon class="log-group-chevron" :class="{collapsed: !isGroupExpanded(currentTaskRunIndex, item)}">
                                            <ChevronDown class="chevron" />
                                        </KsIcon>
                                        <span class="log-group-count">×{{ item.members.length }}</span>
                                        <span class="log-group-label">{{ isGroupExpanded(currentTaskRunIndex, item) ? $t("collapse") : $t("similar lines") }}</span>
                                    </button>
                                </template>
                                <template v-else>
                                    <Teleport v-if="item.logFile" to="#buttons">
                                        <KsButtonGroup class="line">
                                            <KsButton
                                                data-test="task-run-details-download"
                                                type="primary"
                                                tag="a"
                                                :href="fileUrl(item.logFile)"
                                                target="_blank"
                                                size="small"
                                                :icon="Download"
                                                rel="noopener noreferrer"
                                            >
                                                {{ $t("download") }}
                                            </KsButton>
                                            <FilePreview
                                                :value="item.logFile"
                                                :executionId="followedExecution.id"
                                            />
                                            <KsButton
                                                data-test="task-run-details"
                                                disabled
                                                size="small"
                                                type="primary"
                                                v-if="
                                                    logFileSizeByPath[item.logFile]
                                                "
                                            >
                                                ({{
                                                    logFileSizeByPath[item.logFile]
                                                }})
                                            </KsButton>
                                        </KsButtonGroup>
                                    </Teleport>
                                    <LogLine
                                        class="line"
                                        :cursor="
                                            logCursor ===
                                                `${currentTaskRunIndex}/${item.index}`
                                        "
                                        :dimmed="!!levelToHighlight && levelToHighlight !== item.level"
                                        :key="item.index"
                                        :level="level"
                                        :log="item"
                                        :excludeMetas="excludeMetas"
                                        v-else-if="
                                            filter === '' ||
                                                item.message
                                                    ?.toLowerCase()
                                                    .includes(filter.toLowerCase())
                                        "
                                    />
                                    <TaskRunDetails
                                        v-if="
                                            !taskRunId &&
                                                isSubflow(currentTaskRun) &&
                                                shouldDisplaySubflow(
                                                    item.index,
                                                    currentTaskRun,
                                                )
                                        "
                                        :ref="
                                            (el) =>
                                                subflowTaskRunDetailsRef(
                                                    el,
                                                    currentTaskRunIndex +
                                                        '/' +
                                                        item.index,
                                                )
                                        "
                                        :logCursor="
                                            logCursor
                                                ?.split('/')
                                                ?.slice(2)
                                                .join('/')
                                        "
                                        @log-cursor="
                                            emitLogCursor(
                                                currentTaskRunIndex +
                                                    '/' +
                                                    item.index +
                                                    '/' +
                                                    $event,
                                            )
                                        "
                                        @log-indices-by-level="
                                            childLogIndicesByLevel(
                                                currentTaskRunIndex,
                                                item.index,
                                                $event,
                                            )
                                        "
                                        :levelToHighlight="levelToHighlight"
                                        :level="level"
                                        :excludeMetas="[
                                            'namespace',
                                            'flowId',
                                            'taskId',
                                            'executionId',
                                        ]"
                                        :filter="filter"
                                        :allowAutoExpandSubflows="false"
                                        :targetExecutionId="
                                            subflowExecutionId(currentTaskRun)
                                        "
                                        :class="
                                            $el.classList.contains('even')
                                                ? ''
                                                : 'even'
                                        "
                                        :showProgressBar="showProgressBar"
                                        :showLogs="showLogs"
                                    />
                                </template>
                            </DynamicScrollerItem>
                        </template>
                    </DynamicScroller>
                </KsCard>
                <div
                    v-if="taskType(currentTaskRun) === 'io.kestra.plugin.core.flow.Loop' && isTaskRunActive"
                    class="loop-progress"
                >
                    <KsButton
                        data-test="task-run-details-iterations"
                        :tag="RouterLink"
                        :to="loopIterationsRoute(followedExecution, asTaskRun(currentTaskRun).taskId)"
                        size="small"
                    >
                        {{ $t("iterations") }}
                    </KsButton>
                    <TaskRunLoopProgress
                        :currentTaskRunId="asTaskRun(currentTaskRun).id"
                        :loopOutputsByTaskRunId="loopOutputsByTaskRunId"
                        :execution="followedExecution"
                        :taskId="asTaskRun(currentTaskRun).taskId"
                        :loopTaskState="asTaskRun(currentTaskRun).state.current"
                    />
                </div>
            </DynamicScrollerItem>
        </template>
    </DynamicScroller>
</template>

<script setup lang="ts">
    import {computed, ref, watch, onMounted, onBeforeUnmount, nextTick, useTemplateRef, type ComponentPublicInstance, type CSSProperties} from "vue"
    import {logsFontSize} from "../../composables/useLogDisplay"
    import {useI18n} from "vue-i18n"
    import {RouterLink} from "vue-router"
    import {useMutationObserver, useResizeObserver} from "@vueuse/core"
    import Download from "vue-material-design-icons/Download.vue"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import * as OutputsAPI from "@kestra-io/kestra-sdk/outputs"
    import LogLine from "./LogLine.vue"
    import {State, levelToRequestParams, type LevelFilterValue, type Scheduled, groupBy, throttle, dayjs} from "@kestra-io/design-system"
    import "vue-virtual-scroller/dist/vue-virtual-scroller.css"
    import {logDisplayTypes, storageKeys} from "../../utils/constants"
    import {DynamicScroller, DynamicScrollerItem, type DynamicScrollerExposed} from "../../utils/virtualScroller"
    import {useCoreStore} from "../../stores/core"
    import {useExecutionsStore, type Execution} from "../../stores/executions"
    import type {Log} from "../../stores/logs"
    import TaskRunLine from "../executions/TaskRunLine.vue"
    import * as FlowUtils from "../../utils/flowUtils"
    import FilePreview from "../executions/FilePreviewDrawer.vue"
    import {executionFileUrl} from "../../utils/executionUtils"
    import * as Utils from "../../utils/utils"
    import * as LogUtils from "../../utils/logs"
    import {buildTaskRunHierarchy} from "../../utils/taskRunHierarchy"
    import {loadTaskRunOutputs} from "../../composables/useTaskRunOutputs"
    import {isSubflowTaskType} from "../../services/subflowReferences"
    import type {FlowForExecution, LogEntry, TaskRunAttempt} from "@kestra-io/kestra-sdk"
    import * as ExecutionsSDK from "@kestra-io/kestra-sdk/executions"
    import {handledIf} from "../../utils/kestraHttp"
    import {routeQueryToQueryFilters} from "../../utils/queryFilters"

    // Recursive component - self reference
    import TaskRunDetails from "./TaskRunDetails.vue"
    import TaskRunLoopProgress from "./TaskRunLoopProgress.vue"
    import {loopIterationsRoute} from "../../utils/executionUtils"
    import {LOOP_OUTPUTS_REFRESH_MS} from "../executions/gantt/ganttTree"

    const {t} = useI18n()

    type ExecutionTaskRun = NonNullable<Execution["taskRunList"]>[number]

    // The UI taskrun carries a computed `depth` (for nesting) and subflow `outputs`,
    // neither of which the SDK TaskRun type models.
    type TaskRunWithDepth = ExecutionTaskRun & {depth: number; outputs?: {executionId?: string; [key: string]: unknown}}

    // Cast helper for DynamicScroller slot items which lose type info
    function asTaskRun(item: unknown): TaskRunWithDepth {
        return item as TaskRunWithDepth
    }

    // A log file wrapper only carries the attempt it belongs to, so the log fields are optional here.
    type LogLineSource = Partial<Log> & {logFile?: string}
    type LogLineItem = LogLineSource & {index: number}
    type LogGroup = {isGroup: true; index: number; level?: Log["level"]; members: LogLineItem[]}
    type DisplayItem = LogLineItem | LogGroup

    function isLogGroup(item: DisplayItem): item is LogGroup {
        return "isGroup" in item
    }

    type LogsScroller = Pick<DynamicScrollerExposed, "scrollToItem"> & {
        $el?: HTMLElement
    }

    function isLogsScroller(el: unknown): el is LogsScroller {
        return typeof el === "object" && el !== null && "scrollToItem" in el
    }

    type SubflowLogs = {expandAll: () => void; scrollToLog: (logId: string) => void}

    function isSubflowLogs(el: unknown): el is SubflowLogs {
        return typeof el === "object" && el !== null && "expandAll" in el && "scrollToLog" in el
    }

    type LoopOutputs = {iterationCount: number; terminatedIterations?: Record<string, number>; runningIterations?: number}

    function isLoopOutputs(outputs: Record<string, unknown> | null): outputs is LoopOutputs {
        return outputs !== null && typeof outputs.iterationCount === "number"
    }

    const coreStore = useCoreStore()
    const executionsStore = useExecutionsStore()

    // Props
    interface Props {
        logCursor?: string
        levelToHighlight?: string
        levelFilter?: LevelFilterValue
        filter?: string
        taskRunId?: string
        excludeMetas?: (keyof Log)[]
        forcedAttemptNumber?: number
        targetExecutionId?: string
        targetFlow?: FlowForExecution
        allowAutoExpandSubflows?: boolean
        showProgressBar?: boolean
        level?: LogUtils.LevelKey
        showLogs?: boolean
        hideTaskHeader?: boolean
        fullHeight?: boolean
    }

    const props = withDefaults(defineProps<Props & /* @vue-ignore */ {onScroll?: (event: Event) => void}>(), {
        logCursor: undefined,
        levelToHighlight: undefined,
        levelFilter: () => ({value: "INFO", direction: "min" as const}),
        filter: "",
        taskRunId: undefined,
        excludeMetas: () => [],
        forcedAttemptNumber: undefined,
        targetExecutionId: undefined,
        targetFlow: undefined,
        allowAutoExpandSubflows: true,
        showProgressBar: true,
        level: undefined,
        showLogs: undefined,
        hideTaskHeader: false,
        fullHeight: false,
    })

    const emit = defineEmits<{
        "opened-taskruns-count": [count: number]
        follow: [event: unknown]
        "reset-expand-collapse-all-switch": []
        "log-cursor": [cursor: string]
        "log-indices-by-level": [indices: Record<string, string[]>]
        "scroller-update": []
    }>()

    const FULLSCREEN_CARD_BODY_STYLE: CSSProperties = {
        display: "flex",
        flexDirection: "column",
        flex: "1",
        minHeight: "0",
        padding: "0",
    }

    // Reactive state
    const shownAttemptsUid = ref<string[]>([])
    let disposed = false
    const rawLogs = ref<LogEntry[]>([])
    const timer = ref<ReturnType<typeof dayjs> | undefined>(undefined)
    const timeout = ref<ReturnType<typeof setTimeout> | undefined>(undefined)
    const selectedAttemptNumberByTaskRunId = ref<Record<string, number>>({})
    const executionSSE = ref<{close: () => void} | undefined>(undefined)
    const logsSSE = ref<EventSource | undefined>(undefined)
    // Execution `rawLogs` and any open logs SSE belong to, so both can be dropped on a change.
    const logsExecutionId = ref<string | undefined>(undefined)
    const logsCloseTimeout = ref<ReturnType<typeof setTimeout> | undefined>(undefined)
    const retryTimers = new Set<ReturnType<typeof setTimeout>>()
    const loopRefreshTimerByTaskRunId = new Map<string, ReturnType<typeof setTimeout>>()
    const flow = ref<FlowForExecution | undefined>(undefined)
    const logsBuffer = ref<LogEntry[]>([])
    const shownSubflowsIds = ref<{subflowExecutionId: string; taskRunIndex: number}[]>([])
    const logFileSizeByPath = ref<Record<string, string>>({})
    const childrenLogIndicesByLevelByChildUid = ref<Record<string, Record<string, string[]>>>({})
    const logsScrollerRefs = ref<Record<string | number, LogsScroller | undefined>>({})
    const subflowTaskRunDetailsRefs = ref<Record<string, SubflowLogs | undefined>>({})
    const throttledExecutionUpdate = ref<Scheduled<[Execution]> | undefined>(undefined)
    const targetExecution = ref<Execution | undefined>(undefined)
    const loopOutputsByTaskRunId = ref<Record<string, LoopOutputs>>({})
    const subflowExecutionIdByTaskRunId = ref<Record<string, string>>({})
    const requestedSubflowOutputs = new Set<string>()

    // Template ref
    const taskRunScroller = useTemplateRef<ComponentPublicInstance & LogsScroller & Pick<DynamicScrollerExposed, "scrollToPosition">>("taskRunScroller")
    const taskRunViewportHeight = ref(0)
    // Seed the cap before Teleport so virtual rows stay bounded until ResizeObserver measures the dialog.
    watch(() => props.fullHeight, (fullHeight) => {
        if (!fullHeight) return
        const currentHeight = taskRunScroller.value?.$el?.clientHeight
        if (currentHeight) taskRunViewportHeight.value = currentHeight
    }, {flush: "sync"})
    // Virtual task rows are absolutely positioned, so their cards need the measured flex viewport as a bound.
    useResizeObserver(computed(() => props.fullHeight ? taskRunScroller.value?.$el : undefined), ([entry]) => {
        if (entry?.contentRect.height) taskRunViewportHeight.value = entry.contentRect.height
    })

    // Computed
    const followedExecution = computed(() =>
        props.targetExecutionId === undefined
            ? executionsStore.execution
            : targetExecution.value,
    )

    const currentTaskRuns = computed<TaskRunWithDepth[]>(() => {
        const taskRunList = followedExecution.value?.taskRunList ?? []

        if (props.taskRunId) {
            return taskRunList
                .filter((tr) => tr.id === props.taskRunId)
                .map((tr) => ({...tr, depth: 0}))
        }

        // Order taskruns parent → child and annotate depth, so dynamically-generated taskruns
        // (e.g. each Ansible play/task) render indented under their parent taskrun.
        return buildTaskRunHierarchy(taskRunList).map(({task, depth}) => ({...task, depth}))
    })

    const taskRunById = computed(() =>
        Object.fromEntries(
            currentTaskRuns.value.map((taskRun) => [taskRun.id, taskRun]),
        ),
    )

    const logsWithIndexByAttemptUid = computed(() => {
        const logFilesWrappers = currentTaskRuns.value.flatMap((taskRun) =>
            attempts(taskRun).flatMap((attempt, attemptNumber) =>
                attempt.logFile
                    ? [{logFile: attempt.logFile, taskRunId: taskRun.id, attemptNumber}]
                    : [],
            ),
        )

        logFilesWrappers.forEach((logFileWrapper) =>
            fetchAndStoreLogFileSize(logFileWrapper.logFile),
        )

        const lines: LogLineSource[] = [...filteredLogs.value, ...logFilesWrappers]
        const indexedLogs = lines
            .filter(
                (logLine) =>
                    logLine.logFile !== undefined ||
                    props.filter === "" ||
                    (logLine.message ?? "")
                        .toLowerCase()
                        .includes(props.filter.toLowerCase()) ||
                    isSubflow(taskRunOf(logLine)),
            )
            .map((logLine, index): LogLineItem => ({...logLine, index}))

        return groupBy(indexedLogs, (indexedLog) =>
            attemptUid(indexedLog.taskRunId, indexedLog.attemptNumber),
        )
    })

    const expandedGroups = ref<Set<string>>(new Set())

    watch(() => props.filter, () => {
        expandedGroups.value = new Set()
    })

    function taskRunOf(log: LogLineSource): TaskRunWithDepth | undefined {
        return log.taskRunId ? taskRunById.value[log.taskRunId] : undefined
    }

    function isCollapsibleLine(item: LogLineItem): boolean {
        return !!item.message
            && item.logFile === undefined
            && item.level !== "ERROR"
            && item.level !== "WARN"
            && !isSubflow(taskRunOf(item))
    }

    function buildDisplayItems(items: LogLineItem[]): DisplayItem[] {
        const result: DisplayItem[] = []
        let run: LogLineItem[] = []
        let runKey: string | null = null
        const flushRun = () => {
            if (run.length >= LogUtils.COLLAPSE_THRESHOLD) {
                result.push({isGroup: true, index: run[0].index, level: run[0].level, members: run})
            } else {
                result.push(...run)
            }
            run = []
            runKey = null
        }
        for (const item of items) {
            if (!isCollapsibleLine(item)) {
                flushRun()
                result.push(item)
                continue
            }
            const key = LogUtils.normalizeLogTemplate(item.message)
            if (run.length && runKey !== key) {
                flushRun()
            }
            if (!run.length) {
                runKey = key
            }
            run.push(item)
        }
        flushRun()
        return result
    }

    const displayItemsByAttemptUid = computed(() => {
        const source = logsWithIndexByAttemptUid.value
        const result: Record<string, DisplayItem[]> = {}
        for (const uid in source) {
            result[uid] = buildDisplayItems(source[uid])
        }
        return result
    })

    function groupKey(taskRunIndex: number, item: LogGroup): string {
        return `${taskRunIndex}:${item.index}`
    }

    function isGroupExpanded(taskRunIndex: number, item: LogGroup): boolean {
        return expandedGroups.value.has(groupKey(taskRunIndex, item))
    }

    function toggleGroup(taskRunIndex: number, item: LogGroup) {
        const key = groupKey(taskRunIndex, item)
        const next = new Set(expandedGroups.value)
        if (next.has(key)) {
            next.delete(key)
        } else {
            next.add(key)
        }
        expandedGroups.value = next
    }

    const autoExpandTaskRunStates = computed<string[]>(() => {
        switch (
            localStorage.getItem(storageKeys.LOG_DISPLAY) ||
            logDisplayTypes.DEFAULT
        ) {
        case logDisplayTypes.ERROR:
            return [State.FAILED, State.RUNNING, State.PAUSED]
        case logDisplayTypes.ALL:
            return State.arrayAllStates().map((s) => s.name)
        case logDisplayTypes.HIDDEN:
            return []
        default:
            return State.arrayAllStates().map((s) => s.name)
        }
    })

    // Logs written by the executor itself (e.g. a concurrency-limit failure) carry no task run.
    const EXECUTION_LOGS_INDEX = -1

    const executionLogs = computed<LogLineItem[]>(() => {
        if (props.taskRunId) return []
        const search = props.filter.toLowerCase()
        return filteredLogs.value
            .filter((log) => !log.taskRunId && (search === "" || (log.message ?? "").toLowerCase().includes(search)))
            .map((log, index) => ({...log, index}))
    })

    const currentTaskRunsLogIndicesByLevel = computed(() =>
        currentTaskRuns.value.reduce(
            (indicesByLevel: Record<string, string[]>, taskRun, taskRunIndex: number) => {
                if (shouldDisplayLogs(taskRun)) {
                    const currentTaskRunLogs =
                        logsWithIndexByAttemptUid.value[
                            attemptUid(
                                taskRun.id,
                                selectedAttemptNumberByTaskRunId.value[taskRun.id],
                            )
                        ]
                    currentTaskRunLogs?.forEach((log) => {
                        if (log.level) {
                            ;(indicesByLevel[log.level] ??= []).push(
                                taskRunIndex + "/" + log.index,
                            )
                        }
                    })
                }
                return indicesByLevel
            },
            executionLogs.value.reduce((indicesByLevel: Record<string, string[]>, log) => {
                if (log.level) {
                    (indicesByLevel[log.level] ??= []).push(`${EXECUTION_LOGS_INDEX}/${log.index}`)
                }
                return indicesByLevel
            }, {}),
        ),
    )

    const allLogIndicesByLevel = computed(() => {
        const current = {...currentTaskRunsLogIndicesByLevel.value}
        return Object.entries(
            childrenLogIndicesByLevelByChildUid.value,
        ).reduce(
            (allLogIndices: Record<string, string[]>, [logUid, childrenLogIndicesByLevel]: [string, Record<string, string[]>]) => {
                Object.entries(childrenLogIndicesByLevel).forEach(
                    ([lvl, logIndices]) => {
                        const bucket = (allLogIndices[lvl] ??= [])
                        for (const logIndex of logIndices) {
                            bucket.push(logUid + "/" + logIndex)
                        }
                    },
                )
                return allLogIndices
            },
            current,
        )
    })

    // Without a level every level is kept, which is what the lowest level yields.
    const levelOrLower = computed(() =>
        LogUtils.levelOrLower(props.level ?? "TRACE"),
    )

    const filteredLogs = computed(() =>
        [...executionsStore.reusedLogsOf(followedExecution.value?.id, props.levelFilter), ...rawLogs.value].filter((log) =>
            log.level !== undefined && levelOrLower.value.includes(log.level),
        ),
    )

    // Watchers
    watch(
        () => shownAttemptsUid.value.length,
        (openedTaskrunsCount) => {
            emit("opened-taskruns-count", openedTaskrunsCount)
        },
    )

    watch(
        () => props.levelFilter,
        () => {
            rawLogs.value = []
            if (!followedExecution.value) return

            if (logsSSE.value && State.isRunning(followedExecution.value.state.current)) {
                logsBuffer.value = []
                closeLogsSSE()
                followLogs(followedExecution.value.id)
            } else {
                loadLogs(followedExecution.value.id)
            }
        },
    )

    watch(
        currentTaskRuns,
        (taskRuns) => {
            // by default we preselect the last attempt for each task run
            selectedAttemptNumberByTaskRunId.value = Object.fromEntries(
                taskRuns.map((taskRun) => [
                    taskRun.id,
                    props.forcedAttemptNumber ??
                        attempts(taskRun).length - 1,
                ]),
            )
            autoExpandBasedOnSettings()
        },
        {immediate: true, deep: true},
    )

    watch(
        () => props.targetFlow,
        (flowSource) => {
            if (flowSource) {
                flow.value = flowSource
            }
        },
        {immediate: true},
    )

    watch(
        [currentTaskRuns, flow],
        ([taskRuns]) => {
            const executionId = followedExecution.value?.id
            if (!executionId) return
            for (const taskRun of taskRuns) {
                if (subflowExecutionId(taskRun) !== undefined || !isSubflowTaskType(taskType(taskRun))) continue
                const requestKey = `${taskRun.id}-${taskRun.state.current}`
                if (requestedSubflowOutputs.has(requestKey)) continue
                requestedSubflowOutputs.add(requestKey)
                resolveSubflowExecutionId(executionId, taskRun.id)
            }
        },
        {immediate: true},
    )

    watch(
        followedExecution,
        async (newExecution, oldExecution) => {
            if (!newExecution) {
                return
            }

            if (oldExecution && oldExecution.id !== newExecution.id) {
                clearLoopRefreshTimers()
            }

            // Closed here so the `!logsSSE.value` guards below cannot read a stream still following the previous execution as "already covered" (kestra-io/kestra#14018).
            if (logsExecutionId.value !== undefined && logsExecutionId.value !== newExecution.id) {
                closeLogsSSE()
                rawLogs.value = []
                logsBuffer.value = []
            }

            if (!oldExecution) {
                nextTick(() => {
                    const scrollerElement = taskRunScroller.value?.$el
                    const parentScroller = scrollerElement?.parentNode?.closest(
                        ".vue-recycle-scroller",
                    )
                    if (parentScroller) {
                        const scrollerStyles =
                            window.getComputedStyle(parentScroller)
                        const availableHeight = parseFloat(scrollerStyles.getPropertyValue("max-height")) - parentScroller.clientHeight
                        if (availableHeight > 0) scrollerElement.style.maxHeight = `${availableHeight}px`
                    }
                })
            }

            if (!props.targetFlow) {
                flow.value = await executionsStore.loadFlowForExecution(
                    {
                        namespace: newExecution.namespace,
                        flowId: newExecution.flowId,
                        revision: newExecution.flowRevision,
                        store: false,
                    },
                )
            }

            if (disposed) return

            for (const taskRun of currentTaskRuns.value) {
                if (taskType(taskRun) === "io.kestra.plugin.core.flow.Loop") {
                    updateLoopStatus(taskRun.id)
                }
            }

            if (!State.isRunning(newExecution.state.current)) {
                // wait a bit to make sure we don't miss logs as log indexer is asynchronous
                cancelLogsSSEClose()
                logsCloseTimeout.value = setTimeout(() => {
                    closeLogsSSE()
                }, 2000)

                if (!logsSSE.value) {
                    loadLogs(newExecution.id)
                }

                return
            }

            // running or paused
            if (!logsSSE.value) {
                followLogs(newExecution.id)
            }
        },
        {immediate: true},
    )

    watch(allLogIndicesByLevel, (val) => {
        emit("log-indices-by-level", val)
    })

    watch(
        () => props.logCursor,
        (newValue) => {
            if (newValue !== undefined) {
                scrollToLog(newValue)
            }
        },
    )

    // Lifecycle
    onMounted(() => {
        throttledExecutionUpdate.value = throttle((targetExecutionEvent: Execution) => {
            targetExecution.value = targetExecutionEvent
        }, 500)

        if (props.targetExecutionId) {
            followExecution(props.targetExecutionId)
        }

        autoExpandBasedOnSettings()

        for (const taskRun of currentTaskRuns.value) {
            if (taskType(taskRun) === "io.kestra.plugin.core.flow.Loop") {
                updateLoopStatus(taskRun.id)
            }
        }
    })

    onBeforeUnmount(() => {
        disposed = true
        pendingScrollRafByUid.forEach((raf) => cancelAnimationFrame(raf))
        pendingScrollRafByUid.clear()
        alignedAttemptsUid.clear()
        throttledExecutionUpdate.value?.cancel()
        closeLogsSSE()
        closeTargetExecutionSSE()
        clearTimeout(timeout.value)
        retryTimers.forEach((handle) => clearTimeout(handle))
        clearLoopRefreshTimers()
    })

    function retryShortly(callback: () => void) {
        const handle = setTimeout(() => {
            retryTimers.delete(handle)
            callback()
        }, 50)
        retryTimers.add(handle)
    }

    // Methods
    async function updateLoopStatus(taskRunId: string) {
        if (!followedExecution.value) return
        try {
            const outputs = await OutputsAPI.taskRunOutputs({
                executionId: followedExecution.value.id,
                taskRunId,
            })
            if (!isLoopOutputs(outputs) || !outputs.iterationCount) {
                return
            }
            loopOutputsByTaskRunId.value[taskRunId] = outputs
        } catch {
            // ignore fetch errors
        } finally {
            refreshLoopStatusWhileIterationsRun(taskRunId)
        }
    }

    // Once the Loop task run is terminated the execution follow stream may have ended, while iterations already started still report their result.
    function refreshLoopStatusWhileIterationsRun(taskRunId: string) {
        const loopState = taskRunById.value[taskRunId]?.state.current
        if (disposed || loopRefreshTimerByTaskRunId.has(taskRunId) || !loopState || !State.isTerminated(loopState) || !loopOutputsByTaskRunId.value[taskRunId]?.runningIterations) return
        loopRefreshTimerByTaskRunId.set(taskRunId, setTimeout(() => {
            loopRefreshTimerByTaskRunId.delete(taskRunId)
            updateLoopStatus(taskRunId)
        }, LOOP_OUTPUTS_REFRESH_MS / 2))
    }

    function clearLoopRefreshTimers() {
        loopRefreshTimerByTaskRunId.forEach((handle) => clearTimeout(handle))
        loopRefreshTimerByTaskRunId.clear()
    }

    async function resolveSubflowExecutionId(executionId: string, taskRunId: string) {
        try {
            const outputs = await loadTaskRunOutputs(executionId, taskRunId)
            if (typeof outputs.executionId === "string") {
                subflowExecutionIdByTaskRunId.value[taskRunId] = outputs.executionId
            }
        } catch {
            // ignore fetch errors
        }
    }

    function fileUrl(path: string): string {
        return executionFileUrl(followedExecution.value?.id, path)
    }

    async function fetchAndStoreLogFileSize(path: string) {
        if (logFileSizeByPath.value[path] !== undefined) {
            return
        }

        const fileMetadatas = await ExecutionsSDK.fileMetadatasFromExecution({executionId: followedExecution.value?.id ?? "", path}).catch((e) => {
            if (!handledIf(e, [404, 422])) throw e
            return undefined
        })
        if(fileMetadatas){
            logFileSizeByPath.value[path] = Utils.humanFileSize(
                fileMetadatas.size,
            )
        }
    }

    function cancelLogsSSEClose() {
        if (logsCloseTimeout.value) {
            clearTimeout(logsCloseTimeout.value)
            logsCloseTimeout.value = undefined
        }
    }

    function closeLogsSSE() {
        cancelLogsSSEClose()
        if (logsSSE.value) {
            logsSSE.value.close()
            logsSSE.value = undefined
        }
    }

    function toggleExpandCollapseAll() {
        if (shownAttemptsUid.value.length === 0) {
            expandAll()
        } else {
            collapseAll()
        }
    }

    function autoExpandBasedOnSettings() {
        if (disposed) return
        if (autoExpandTaskRunStates.value.length === 0) {
            return
        }

        if (followedExecution.value === undefined) {
            retryShortly(autoExpandBasedOnSettings)
            return
        }
        currentTaskRuns.value.forEach((taskRun) => {
            if (!props.allowAutoExpandSubflows && (isSubflow(taskRun) || isSubflowTaskType(taskType(taskRun)))) {
                return
            }

            if (
                props.taskRunId === taskRun.id ||
                autoExpandTaskRunStates.value.includes(taskRun.state.current)
            ) {
                showAttempt(
                    attemptUid(
                        taskRun.id,
                        selectedAttemptNumberByTaskRunId.value[taskRun.id],
                    ),
                )
            }
        })
    }

    function shouldDisplayLogs(taskRun: TaskRunWithDepth): boolean {
        const uid = attemptUid(
            taskRun.id,
            selectedAttemptNumberByTaskRunId.value[taskRun.id],
        )
        return (
            !!(props.taskRunId || shownAttemptsUid.value.includes(uid)) &&
            (logsWithIndexByAttemptUid.value[uid]?.length ?? 0) > 0
        )
    }

    function closeTargetExecutionSSE() {
        if (executionSSE.value) {
            executionSSE.value.close()
            executionSSE.value = undefined
        }
    }

    function followExecution(executionId: string) {
        closeTargetExecutionSSE()
        executionSSE.value = executionsStore.subscribeToExecution(executionId, {
            onExecution: (targetExecutionEvent) => throttledExecutionUpdate.value!(targetExecutionEvent),
            onEnd: () => {
                throttledExecutionUpdate.value!.flush()
                closeTargetExecutionSSE()
            },
        })
    }

    function refreshLogs() {
        timer.value = dayjs()
        rawLogs.value = deduplicateLogs(rawLogs.value.concat(logsBuffer.value))
        logsBuffer.value = []
        scrollToBottomFailedTask()
    }

    function followLogs(executionId: string) {
        // A replay is RESTARTED, not a running state, so the grace-period close is armed before RUNNING and would otherwise close this stream mid-execution.
        cancelLogsSSEClose()
        logsExecutionId.value = executionId
        executionsStore.followLogs({id: executionId, params: buildLogParams()}).then((sse) => {
            if (disposed) {
                sse.close()
                return
            }
            logsSSE.value = sse

            logsSSE.value.onmessage = (event: MessageEvent<string>) => {
                // we are receiving a first "fake" event to force initializing the connection: ignoring it
                if (event.lastEventId !== "start") {
                    const entries: LogEntry[] = JSON.parse(event.data)
                    logsBuffer.value = logsBuffer.value.concat(entries)
                }

                clearTimeout(timeout.value)
                timeout.value = setTimeout(() => {
                    refreshLogs()
                }, 100)

                // force at least 1 logs refresh / 500ms
                if (dayjs().diff(timer.value, "second") > 0.5) {
                    clearTimeout(timeout.value)
                    refreshLogs()
                }
            }

            logsSSE.value.onerror = () => {
                coreStore.message = {
                    variant: "error",
                    title: t("error"),
                    content: t(
                        "something_went_wrong.loading_execution",
                    ),
                }
            }
        })
    }

    function subflowExecutionId(taskRun: TaskRunWithDepth | undefined): string | undefined {
        if (!taskRun) return undefined
        return taskRun.outputs?.executionId || subflowExecutionIdByTaskRunId.value[taskRun.id]
    }

    function isSubflow(taskRun: TaskRunWithDepth | undefined): boolean {
        return subflowExecutionId(taskRun) !== undefined
    }

    function shouldDisplaySubflow(taskRunIndex: number, taskRun: TaskRunWithDepth): boolean {
        const childExecutionId = subflowExecutionId(taskRun)
        if (!childExecutionId) {
            return false
        }
        const index = shownSubflowsIds.value.findIndex(
            (item) => item.subflowExecutionId === childExecutionId,
        )
        if (index === -1) {
            shownSubflowsIds.value.push({
                subflowExecutionId: childExecutionId,
                taskRunIndex: taskRunIndex,
            })
            return true
        } else {
            return (
                shownSubflowsIds.value[index].taskRunIndex === taskRunIndex
            )
        }
    }

    function expandAll() {
        if (!followedExecution.value) {
            retryShortly(expandAll)
            return
        }

        shownAttemptsUid.value = currentTaskRuns.value.map((taskRun) =>
            attemptUid(
                taskRun.id,
                selectedAttemptNumberByTaskRunId.value[taskRun.id] ?? 0,
            ),
        )
        shownAttemptsUid.value.forEach((uid) => {
            const items = displayItemsByAttemptUid.value[uid] ?? []
            if (items.length > 0) {
                scrollScrollerToEnd(uid, items.length - 1)
            }
        })

        expandSubflows()
    }

    function expandSubflows() {
        if (
            currentTaskRuns.value.some((taskRun) => isSubflow(taskRun))
        ) {
            const subflowLogsElements = Object.values(
                subflowTaskRunDetailsRefs.value,
            )
            if (subflowLogsElements.length === 0) {
                retryShortly(expandSubflows)
            }

            subflowLogsElements.forEach((subflowLogs) =>
                subflowLogs?.expandAll(),
            )
        }
    }

    function collapseAll() {
        shownAttemptsUid.value = []
        pendingScrollRafByUid.forEach((raf) => cancelAnimationFrame(raf))
        pendingScrollRafByUid.clear()
        alignedAttemptsUid.clear()
    }

    function attemptUid(taskRunId: LogEntry["taskRunId"], attemptNumber: LogEntry["attemptNumber"]): string {
        return `${taskRunId}-${attemptNumber}`
    }

    const MAX_SCROLL_ATTEMPTS = 30
    const SCROLL_BOTTOM_TOLERANCE_PX = 5
    const pendingScrollRafByUid = new Map<string, number>()
    const alignedAttemptsUid = new Set<string>()

    function cancelPendingScroll(uid: string) {
        const existingRaf = pendingScrollRafByUid.get(uid)
        if (existingRaf !== undefined) {
            cancelAnimationFrame(existingRaf)
            pendingScrollRafByUid.delete(uid)
        }
    }

    function isScrollerAtBottom(el?: HTMLElement): boolean {
        if (!el) return false
        const maxScroll = el.scrollHeight - el.clientHeight
        return maxScroll > 0 && el.scrollTop >= maxScroll - SCROLL_BOTTOM_TOLERANCE_PX
    }

    function scrollScrollerToEnd(uid: string, targetIndex: number, attempt = 0) {
        if (disposed) return
        if (attempt === 0 && pendingScrollRafByUid.has(uid)) {
            return
        }

        const scroller = logsScrollerRefs.value[uid]
        if (!scroller) {
            if (attempt < MAX_SCROLL_ATTEMPTS) {
                const rafId = requestAnimationFrame(() => {
                    pendingScrollRafByUid.delete(uid)
                    scrollScrollerToEnd(uid, targetIndex, attempt + 1)
                })
                pendingScrollRafByUid.set(uid, rafId)
            } else {
                pendingScrollRafByUid.delete(uid)
            }
            return
        }

        scroller.scrollToItem(targetIndex, {align: "end"})

        if (attempt < MAX_SCROLL_ATTEMPTS) {
            const rafId = requestAnimationFrame(() => {
                pendingScrollRafByUid.delete(uid)
                const currentEl = scroller.$el
                if (!currentEl) return
                if (isScrollerAtBottom(currentEl)) {
                    alignedAttemptsUid.add(uid)
                    return
                }
                scroller.scrollToItem(targetIndex, {align: "end"})
                scrollScrollerToEnd(uid, targetIndex, attempt + 1)
            })
            pendingScrollRafByUid.set(uid, rafId)
        } else {
            pendingScrollRafByUid.delete(uid)
            if (scroller.$el && isScrollerAtBottom(scroller.$el)) {
                alignedAttemptsUid.add(uid)
            }
        }
    }

    function scrollToBottomFailedTask(fromScrollerUpdate = false) {
        const currentState = followedExecution.value?.state.current
        if (
            currentState !== undefined &&
            autoExpandTaskRunStates.value.includes(currentState)
        ) {
            currentTaskRuns.value.forEach((taskRun) => {
                if (
                    taskRun.state.current === State.FAILED ||
                    taskRun.state.current === State.RUNNING
                ) {
                    const attemptNumber =
                        selectedAttemptNumberByTaskRunId.value[taskRun.id] ??
                        (taskRun.attempts
                            ? taskRun.attempts.length - 1
                            : (props.forcedAttemptNumber ?? 0))
                    const uid = attemptUid(taskRun.id, attemptNumber)
                    if (shownAttemptsUid.value.includes(uid)) {
                        if (fromScrollerUpdate && alignedAttemptsUid.has(uid)) {
                            const scroller = logsScrollerRefs.value[uid]
                            if (scroller?.$el && !isScrollerAtBottom(scroller.$el)) {
                                return
                            }
                        }
                        const items = displayItemsByAttemptUid.value[uid] ?? []
                        if (items.length > 0) {
                            scrollScrollerToEnd(uid, items.length - 1)
                        }
                    }
                }
            })
        }
    }

    function handleLogScrollerUpdate() {
        if (disposed) return
        emit("scroller-update")
        scrollToBottomFailedTask(true)
    }

    function handleLogScrollerResize() {
        if (disposed) return
        emit("scroller-update")
        scrollToBottomFailedTask()
    }

    function uniqueTaskRunDisplayFilter(currentTaskRun: TaskRunWithDepth): boolean {
        return !(props.taskRunId && props.taskRunId !== currentTaskRun.id)
    }

    function buildLogParams(): Record<string, unknown> {
        const p: Record<string, unknown> = {...levelToRequestParams(props.levelFilter)}
        const taskId = taskRunById.value[props.taskRunId as string]?.taskId
        if (taskId) {
            p["filters[taskId][EQUALS]"] = taskId
        }
        // Logs default to NORMAL kind on the backend; surface this execution's own kind when it
        // isn't NORMAL (e.g. PLAYGROUND) so its logs still load.
        const kind = followedExecution.value?.kind
        if (kind && kind !== "NORMAL") {
            p["filters[kind][IN]"] = kind
        }
        return p
    }

    function loadLogs(executionId?: string) {
        const id = executionId ?? followedExecution.value?.id
        if (!id) {
            return
        }
        logsExecutionId.value = id
        const p = buildLogParams()
        executionsStore
            .loadLogs({
                executionId: id,
                filters: routeQueryToQueryFilters(p),
            })
            .then((logs) => {
                // A response for an execution the view has since left would overwrite the current one's logs.
                if (logsExecutionId.value !== id) {
                    return
                }
                rawLogs.value = logs
                // Discard any buffered SSE logs to prevent duplicates after the full REST fetch replaces `rawLogs`.
                logsBuffer.value = []
                nextTick(() => {
                    scrollToBottomFailedTask()
                })
            })
    }

    function attempts(taskRun: TaskRunWithDepth): TaskRunAttempt[] {
        if (
            followedExecution.value?.state.current === State.RUNNING ||
            props.forcedAttemptNumber === undefined
        ) {
            return taskRun.attempts ?? [{state: taskRun.state}]
        }

        return taskRun.attempts
            ? [taskRun.attempts[props.forcedAttemptNumber]]
            : []
    }

    function showAttempt(uid: string) {
        if (!shownAttemptsUid.value.includes(uid)) {
            shownAttemptsUid.value.push(uid)
        }
    }

    function toggleShowAttempt(uid: string) {
        if (shownAttemptsUid.value.includes(uid)) {
            cancelPendingScroll(uid)
            alignedAttemptsUid.delete(uid)
            shownAttemptsUid.value = shownAttemptsUid.value.filter((shown) => shown !== uid)
        } else {
            shownAttemptsUid.value = [...shownAttemptsUid.value, uid]
        }
    }

    function swapDisplayedAttempt(event: {taskRunId: string; attemptNumber: number}) {
        const {taskRunId, attemptNumber: newDisplayedAttemptNumber} = event
        shownAttemptsUid.value = shownAttemptsUid.value.map((uid) =>
            uid.startsWith(`${taskRunId}-`)
                ? attemptUid(taskRunId, newDisplayedAttemptNumber)
                : uid,
        )

        selectedAttemptNumberByTaskRunId.value[taskRunId] =
            newDisplayedAttemptNumber
    }

    function taskType(taskRun: TaskRunWithDepth | undefined): string | undefined {
        if (!taskRun) return undefined

        const task = FlowUtils.findTaskById(flow.value, taskRun.taskId)
        const parentTaskRunId = taskRun.parentTaskRunId
        if (task === undefined && parentTaskRunId) {
            return taskType(taskRunById.value[parentTaskRunId])
        }
        return task?.type
    }

    function emitLogCursor(cursor: string) {
        emit("log-cursor", cursor)
    }

    function childLogIndicesByLevel(taskRunIndex: number, logIndex: number, logIndicesByLevel: Record<string, string[]>) {
        childrenLogIndicesByLevelByChildUid.value[
            `${taskRunIndex}/${logIndex}`
        ] = logIndicesByLevel
    }

    const scrollTopByScrollerEl = new WeakMap<HTMLElement, number>()

    function rememberScrollTop(event: Event) {
        if (event.target instanceof HTMLElement) {
            scrollTopByScrollerEl.set(event.target, event.target.scrollTop)
        }
    }

    /** The task run scroller reorders its rows after an update, and moving a row in the DOM resets its log scroller to the top without a scroll event. */
    useMutationObserver(
        () => taskRunScroller.value?.$el,
        () => Object.values(logsScrollerRefs.value).forEach((scroller) => {
            const el = scroller?.$el
            const scrollTop = el ? scrollTopByScrollerEl.get(el) : undefined
            if (el && scrollTop !== undefined && el.scrollTop === 0 && scrollTop > 0) {
                el.scrollTop = scrollTop
            }
        }),
        {childList: true, subtree: true},
    )

    function logsScrollerRef(el: Element | ComponentPublicInstance | null, ...ids: Array<string | number>) {
        const scroller = isLogsScroller(el) ? el : undefined
        ids.forEach((id) => (logsScrollerRefs.value[id] = scroller))
    }

    function subflowTaskRunDetailsRef(el: Element | ComponentPublicInstance | null, id: string) {
        subflowTaskRunDetailsRefs.value[id] = isSubflowLogs(el) ? el : undefined
    }

    function scrollToLog(logId: string) {
        const split = logId.split("/")
        const taskRunIndex = Number(split[0])
        const globalIndex = Number(split[1])
        if (taskRunIndex === EXECUTION_LOGS_INDEX) {
            taskRunScroller.value?.scrollToPosition(0)
            return
        }
        taskRunScroller.value?.scrollToItem(taskRunIndex)

        const taskRun = currentTaskRuns.value[taskRunIndex]
        const uid = taskRun
            ? attemptUid(taskRun.id, selectedAttemptNumberByTaskRunId.value[taskRun.id])
            : undefined
        const items: DisplayItem[] = (uid && displayItemsByAttemptUid.value[uid]) || []

        let position = -1
        for (let i = 0; i < items.length; i++) {
            const item = items[i]
            if (isLogGroup(item)) {
                if (item.members.some((member) => member.index === globalIndex)) {
                    position = i
                    if (!isGroupExpanded(taskRunIndex, item)) {
                        toggleGroup(taskRunIndex, item)
                    }
                    break
                }
            } else if (item.index === globalIndex) {
                position = i
                break
            }
        }

        nextTick(() => {
            logsScrollerRefs.value[taskRunIndex]?.scrollToItem(position >= 0 ? position : 0)
            if (split.length > 2) {
                subflowTaskRunDetailsRefs.value[
                    taskRunIndex + "/" + globalIndex
                ]?.scrollToLog(split.slice(2).join("/"))
            }
        })
    }

    function deduplicateLogs(logs: LogEntry[]): LogEntry[] {
        const list = new Set<string>()

        return logs.filter((log) => {
            const key = `${log.taskRunId}-${log.attemptNumber}-${log.timestamp}-${log.message}`

            if (list.has(key)) return false

            list.add(key)

            return true
        })
    }

    // Expose public methods for parent refs
    defineExpose({
        toggleExpandCollapseAll,
        expandAll,
        scrollToLog,
    })
</script>

<style scoped>

.log-group-more {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
    width: 100%;
    padding: var(--ks-spacing-1) var(--ks-spacing-3) var(--ks-spacing-1) 4.5rem;
    background: none;
    border: none;
    border-left: 2px solid transparent;
    cursor: pointer;
    color: var(--ks-text-dim);
    font-family: var(--ks-font-family-sans);
    text-align: left;

    &:hover {
        color: var(--ks-text-secondary);
        background: var(--ks-bg-hover);
    }

    & .chevron {
        display: inline-flex;
        align-items: center;
        line-height: 0;
    }
}

.log-group-chevron {
    flex: none;
    transition: transform 0.15s ease;

    &.collapsed {
        transform: rotate(-90deg);
    }
}

.log-group-count {
    flex: none;
    background: var(--ks-bg-tag);
    color: var(--ks-text-primary);
    font-weight: 600;
    border-radius: var(--ks-radius-sm);
    padding: var(--ks-spacing-px) var(--ks-spacing-2);
}

.log-group-label {
    color: var(--ks-text-dim);
}

.log-wrapper {
  & .run {
    padding-bottom: 1rem;
  }

  & .line {
    padding-left: 0;
  }

  .loop-progress {
    display: flex;
    gap: var(--ks-spacing-3);
    margin-block: var(--ks-spacing-3);
  }

  .attempt-wrapper {
    background-color: var(--ks-bg-input);
    margin-bottom: 0;
    border: 1px solid var(--ks-border-default);

    &.attempt-wrapper--transparent {
      background-color: transparent;
      border: none;
      overflow: visible;

      .line {
        border-top: none;
      }
    }

    .attempt-wrapper & {
      border-radius: var(--ks-radius-base);
    }

    tbody:last-child & {
      border-bottom: 1px solid var(--ks-border-default);
    }

    .attempt-header {
      padding: 0 0.5rem 0.5rem;
      border-bottom: 1px solid var(--ks-border-default);
    }
  }

  .output {
    margin-right: 0.3125rem;
  }

  pre {
    border: 1px solid var(--light);
    background-color: var(--ks-scrollbar-content);
    padding: 0.625rem;
    margin-top: 0.3125rem;
    margin-bottom: var(--ks-font-size-lg);
  }

  .log-lines {
    transition: max-height 0.2s ease-out;
    max-height: 300px;

    & .entry {
      min-height: 2rem;
    }

    &.single-line {
      max-height: calc(100vh - 250px);
      max-height: calc(100dvh - 250px);
    }

    & .line {
      padding: var(--ks-spacing-1) var(--ks-spacing-3);

      &.cursor {
        background-color: var(--ks-border-default);
      }
    }
  }
}

.log-wrapper.full-height,
.log-wrapper .log-lines.full-height {
  flex: 1;
  min-height: 0;
}

.log-wrapper .log-lines.full-height {
  max-height: none;
}

.fullscreen-attempt {
  display: flex;
  flex-direction: column;
  max-height: var(--task-run-viewport-height, none);
}
</style>

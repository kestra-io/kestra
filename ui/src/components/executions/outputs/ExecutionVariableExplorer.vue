<template>
    <div class="variable-explorer">
        <DefineViewer>
            <div class="viewer" :class="{'viewer--fill': isRawEditor}">
                <div v-if="isMobile" class="viewer__header viewer__header--mobile">
                    <KsIconButton :aria-label="$t('back')" data-test="variable-back" @click="closeDetail">
                        <ArrowLeft :size="20" />
                    </KsIconButton>
                    <KsText class="viewer__breadcrumb" truncated>
                        {{ selectedBase.split('.').join(' › ') }}
                    </KsText>
                    <KsTag v-if="selectedSearchable" type="warning" size="small" data-test="searchable-tag">
                        {{ $t("variable_explorer.searchable") }}
                    </KsTag>
                    <KsIconButton
                        v-if="selectedValue !== undefined && !fileSelectedOutput"
                        :aria-label="$t('copy')"
                        @click="copyValue"
                    >
                        <ContentCopy :size="16" />
                    </KsIconButton>
                    <KsSegmented
                        v-if="isExpandableValue && !fileSelectedOutput"
                        v-model="viewMode"
                        :options="viewModes"
                        size="small"
                        class="viewer__modes"
                    />
                </div>
                <div v-else class="viewer__header">
                    <KsSegmented
                        v-if="isExpandableValue && !fileSelectedOutput"
                        v-model="viewMode"
                        :options="viewModes"
                        size="small"
                    />
                    <span v-else-if="selectedBase" class="viewer__title" data-test="viewer-title">
                        {{ selectedBase.split('.').join(' > ') }}
                        <KsTag v-if="selectedSearchable" type="warning" size="small" data-test="searchable-tag">
                            {{ $t("variable_explorer.searchable") }}
                        </KsTag>
                    </span>
                    <KsIconButton
                        v-if="selectedValue !== undefined && !fileSelectedOutput"
                        :aria-label="$t('copy')"
                        @click="copyValue"
                    >
                        <ContentCopy :size="16" />
                    </KsIconButton>
                </div>

                <LoopIterationsNotice
                    v-if="selectedLoopTaskId"
                    kind="outputs"
                    :taskId="selectedLoopTaskId"
                    class="viewer-notice"
                />

                <template v-if="selectedValue === undefined">
                    <KsNoData
                        :title="$t('variable_explorer.select_prompt')"
                        :description="$t('variable_explorer.select_hint')"
                    />
                </template>

                <template v-else-if="isRawEditor">
                    <div v-if="rawPreview.truncated" class="truncated-banner">
                        <KsAlert type="warning" :closable="false" data-test="raw-value-truncated">
                            <template #title>
                                <div class="truncated-row">
                                    <span>{{ $t('large_outputs.value_truncated', {size: rawValueSize}) }}</span>
                                    <KsButton size="small" :icon="Download" data-test="download-raw" @click="downloadValue">
                                        {{ $t('download') }}
                                    </KsButton>
                                </div>
                            </template>
                        </KsAlert>
                    </div>
                    <KsEditor
                        v-bind="editorBindings"
                        :readOnly="true"
                        :inline="true"
                        :navbar="false"
                        :modelValue="rawPreviewText"
                        lang="json"
                    />
                </template>

                <div class="file-preview" v-else-if="fileSelectedOutput && execution?.id">
                    <FilePreview
                        :key="fileSelectedOutput"
                        :path="fileSelectedOutput"
                        :executionId="execution.id"
                    />
                </div>

                <template v-else-if="customViewer || isExpandableValue">
                    <component
                        :is="customViewer"
                        v-if="customViewer"
                        :value="selectedValue"
                    />
                    <KsJsonTree
                        v-if="isExpandableValue"
                        :value="selectedValue"
                        :basePath="selectedBase"
                        :selectedPath="expressionPath"
                        defaultExpanded
                        @select="onSelectPath"
                    />
                </template>

                <template v-else>
                    <div v-if="isRawTruncated" class="truncated-banner">
                        <KsAlert type="warning" :closable="false" data-test="raw-value-truncated">
                            <template #title>
                                <div class="truncated-row">
                                    <span>{{ $t('large_outputs.value_truncated', {size: rawValueSize}) }}</span>
                                    <KsButton size="small" :icon="Download" data-test="download-raw" @click="downloadValue">
                                        {{ $t('download') }}
                                    </KsButton>
                                </div>
                            </template>
                        </KsAlert>
                    </div>
                    <div class="viewer__scalar">
                        <code>{{ scalarDisplay }}</code>
                    </div>
                </template>
            </div>
        </DefineViewer>

        <div v-if="isMobile" class="variable-explorer__mobile">
            <div class="variable-explorer__mobile-main">
                <SidebarList
                    v-show="!detailOpen"
                    :sections="sections"
                    :selectedExpression="selectedBase"
                    @select="selectItem"
                    @search-change="onSearchChange"
                />
                <ReuseViewer v-if="detailOpen" />
            </div>
            <KsCollapse v-if="!hideDebugger" v-model="debugOpen" class="variable-explorer__mobile-debug">
                <KsCollapseItem name="expression" :title="$t('variable_explorer.expression')">
                    <ExpressionDebugger
                        hideTitle
                        :execution="execution"
                        :expression="expression"
                        :fileUri="debuggedFileUri"
                    />
                </KsCollapseItem>
            </KsCollapse>
        </div>

        <KsSplitter v-else layout="horizontal" class="variable-explorer__splitter">
            <!-- Left + Center: searchable list and tree/raw viewer as a single unified block -->
            <KsSplitterPanel class="variable-explorer__panel variable-explorer__panel--main">
                <KsSplitter layout="horizontal" class="variable-explorer__inner-splitter">
                    <!-- Left: searchable list of context variables grouped by source -->
                    <KsSplitterPanel v-model:size="leftWidth" :min="'25%'" :max="'60%'" class="variable-explorer__panel variable-explorer__panel--sidebar">
                        <SidebarList
                            :sections="sections"
                            :selectedExpression="selectedBase"
                            @select="selectItem"
                            @search-change="onSearchChange"
                        />
                    </KsSplitterPanel>

                    <!-- Center: tree / raw JSON of the selected value -->
                    <KsSplitterPanel class="variable-explorer__panel variable-explorer__panel--viewer">
                        <ReuseViewer />
                    </KsSplitterPanel>
                </KsSplitter>
            </KsSplitterPanel>

            <!-- Right: evaluate a Pebble expression against the live execution -->
            <KsSplitterPanel v-if="!hideDebugger" v-model:size="rightWidth" :min="'20%'" :max="'40%'" class="variable-explorer__panel variable-explorer__panel--debug">
                <div class="debug">
                    <ExpressionDebugger
                        :execution="execution"
                        :expression="expression"
                        :fileUri="debuggedFileUri"
                    />
                </div>
            </KsSplitterPanel>
        </KsSplitter>
    </div>
</template>

<script setup lang="ts">
    import {ref, computed, watch} from "vue"
    import {createReusableTemplate, useDebounceFn} from "@vueuse/core"
    import {useI18n} from "vue-i18n"
    import {useRoute} from "vue-router"

    import {
        KsSplitter,
        KsSplitterPanel,
        KsSegmented,
        KsIconButton,
        KsCollapse,
        KsCollapseItem,
        KsText,
        KsAlert,
        KsButton,
        KsEditor,
        KsJsonTree,
        KsTag,
        copyToClipboard,
        isPlainObject,
    } from "@kestra-io/design-system"
    import * as OutputsAPI from "@kestra-io/kestra-sdk/outputs"

    import ArrowLeft from "vue-material-design-icons/ArrowLeft.vue"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"
    import Download from "vue-material-design-icons/Download.vue"

    import {useExecutionsStore, type Execution} from "../../../stores/executions"
    import {loadExecutionOutputs, loadTaskRunOutputs} from "../../../composables/useTaskRunOutputs"
    import {handledIf} from "../../../utils/kestraHttp"
    import {useEditorBindings} from "../../../composables/useEditorBindings"
    import {useIsMobile} from "../../../composables/useIsMobile"
    import {useToast} from "../../../utils/toast"

    import SidebarList, {ExplorerItem, ExplorerSection} from "./SidebarList.vue"
    import ExpressionDebugger from "./ExpressionDebugger.vue"
    import {taskOutputLabel} from "./explorerSearch"
    import * as Utils from "../../../utils/utils"
    import {loopTaskIds} from "../../../utils/flowUtils"
    import {useVariableValueRenderer} from "override/components/executions/outputs/variableValueExtension"
    import FilePreview from "../FilePreview.vue"
    import LoopIterationsNotice from "../LoopIterationsNotice.vue"

    const props = withDefaults(defineProps<{
        scope?: {
            execution: Execution;
            taskId: string;
            outputs: Record<string, unknown>;
        };
        /** The variables the backend rendered for the execution: one section per root, in place of the outputs endpoints. */
        context?: Record<string, unknown>;
        hideDebugger?: boolean;
        sidebarWidth?: string;
        debugWidth?: string;
    }>(), {
        scope: undefined,
        context: undefined,
        sidebarWidth: "25%",
        debugWidth: "30%",
    })

    const {t} = useI18n({useScope: "global"})
    const toast = useToast()
    const route = useRoute()
    const editorBindings = useEditorBindings()

    const executionsStore = useExecutionsStore()
    const execution = computed(() => props.scope?.execution ?? executionsStore.execution)

    /* ----------------------------- Pebble paths ----------------------------- */

    function isValidVariable(key: string): boolean {
        return /^[a-zA-Z_][a-zA-Z0-9_]*$/.test(key)
    }

    function formatStep(key: string): string {
        return isValidVariable(key) ? `.${key}` : `["${key}"]`
    }

    function valueType(value: unknown): string {
        if (value === null) return "null"
        if (Array.isArray(value)) return "array"
        return typeof value
    }

    // The preview is a single clipped line, so only its head ever reaches the screen.
    const PREVIEW_MAX_CHARS = 200

    function preview(value: unknown): string {
        return previewText(value).slice(0, PREVIEW_MAX_CHARS)
    }

    function previewText(value: unknown): string {
        if (value === null) return "null"
        if (typeof value === "string") {
            return value === "" ? Utils.EMPTY_STRING_DISPLAY : value
        }
        if (Array.isArray(value)) {
            return value.length === 1
                ? t("variable_explorer.one_item")
                : t("variable_explorer.n_items", {count: value.length})
        }
        if (typeof value === "object") {
            // Each key costs a character at least, so more than this can only build text nobody sees.
            const keys = Object.keys(value as object).slice(0, PREVIEW_MAX_CHARS)
            // Unguarded, an empty object previews as `{  }`.
            return keys.length ? `{ ${keys.join(", ")} }` : "{}"
        }
        return String(value)
    }

    const searchableOutputIds = computed(() => new Set(
        (executionsStore.flow?.outputs ?? [])
            .filter((output) => output.searchable === true)
            .map((output) => output.id),
    ))

    const searchableInputIds = computed(() => new Set(
        (executionsStore.flow?.inputs ?? [])
            .filter((input) => input.searchable === true)
            .map((input) => input.id),
    ))

    function itemsFromRecord(record: Record<string, unknown> | undefined, prefix: string): ExplorerItem[] {
        if (!record) return []
        return Object.entries(record).map(([label, value]) => ({
            label,
            value,
            type: valueType(value),
            preview: preview(value),
            expression: `${prefix}${formatStep(label)}`,
            isExpression: typeof value === "string" && (value.includes("{{") || value.includes("{%")),
        }))
    }

    /** Mirrors RunVariables: trigger variables sit at the top level, id and type under `_context`. */
    function triggerRecord(trigger: Execution["trigger"]): Record<string, unknown> | undefined {
        if (!trigger) return undefined
        return {...(trigger.variables ?? {}), _context: {id: trigger.id, type: trigger.type}}
    }

    /* ------------------------- Task outputs sourcing ------------------------- */
    // Sourced exactly like Wrapper.vue: the list of task runs that have outputs
    // is fetched from the /outputs/tasks/{executionId} endpoint, then each task's
    // values are lazily loaded from /outputs/tasks/{executionId}/{taskRunId}.

    interface TaskOutputMeta {
        taskId: string;
        value?: string | null;
        iteration?: number | null;
    }

    const tasksWithOutputs = ref<string[] | undefined>(undefined)
    const taskOutputMetaByRunId = ref<Record<string, TaskOutputMeta>>({})
    const taskOutputs = ref<Record<string, Record<string, unknown>>>({})
    const flowOutputs = ref<Record<string, unknown>>({})

    // Re-fetch on state changes too: outputs are written as the execution progresses.
    watch(
        () => [execution.value?.id, execution.value?.state?.current] as const,
        async ([id], previous) => {
            if (props.scope || props.context) return
            if (id !== previous?.[0]) {
                tasksWithOutputs.value = undefined
                taskOutputMetaByRunId.value = {}
                taskOutputs.value = {}
                flowOutputs.value = {}
            }
            if (!id) return

            flowOutputs.value = await loadExecutionOutputs(id)

            const data = await OutputsAPI.taskOutputsInformation({executionId: id}).catch((e: unknown) => {
                if (handledIf(e, [404])) return []
                throw e
            })

            const metaByRunId: Record<string, TaskOutputMeta> = {}
            const taskRunIds = data
                .map((task) => {
                    if (task.taskRunId !== undefined) {
                        metaByRunId[task.taskRunId] = {
                            taskId: task.taskId ?? "",
                            value: task.value,
                            iteration: task.iteration,
                        }
                    }

                    return task.taskRunId
                })
                .filter((taskRunId): taskRunId is string => taskRunId !== undefined)

            taskOutputMetaByRunId.value = metaByRunId
            tasksWithOutputs.value = taskRunIds
        },
        {immediate: true},
    )

    async function fetchTaskRunOutputs(taskRunId: string) {
        const id = execution.value?.id
        if (!id) return {}

        const cached = taskOutputs.value[taskRunId]
        if (cached) {
            return cached
        }

        const outputs = await loadTaskRunOutputs(id, taskRunId)
        taskOutputs.value = {...taskOutputs.value, [taskRunId]: outputs}
        return outputs
    }

    async function loadTaskOutputs(item: ExplorerItem) {
        if (!item.taskRunId) return

        await fetchTaskRunOutputs(item.taskRunId)
    }

    async function prefetchTaskOutputsForSearch() {
        const taskRunIds = tasksWithOutputs.value ?? []
        const missingTaskRunIds = taskRunIds.filter((taskRunId) => !taskOutputs.value[taskRunId])

        if (missingTaskRunIds.length === 0) {
            return
        }

        await Promise.all(missingTaskRunIds.map((taskRunId) => fetchTaskRunOutputs(taskRunId)))
    }

    const debouncedPrefetchTaskOutputsForSearch = useDebounceFn(async (query: string) => {
        if (!query.trim()) {
            return
        }

        await prefetchTaskOutputsForSearch()
    }, 300)

    function onSearchChange(query: string) {
        void debouncedPrefetchTaskOutputsForSearch(query)
    }

    function isOutputTaskAFile(item: unknown): item is { uri: string } {
        if(!item || typeof item !== "object") {
            return false
        }

        const uri = (item as { uri?: unknown }).uri

        return typeof uri === "string" && Utils.isFile(uri)
    }

    const taskItems = computed<ExplorerItem[]>(() => {
        const taskRunList = execution.value?.taskRunList ?? []
        return taskRunList
            .filter((task) => tasksWithOutputs.value?.includes(task.id))
            .map((task) => {
                const outputs = taskOutputs.value[task.id]
                const meta = taskOutputMetaByRunId.value[task.id]
                const iterationValue = meta?.value ?? meta?.iteration

                return {
                    label: taskOutputLabel(task.taskId, iterationValue),
                    value: outputs,
                    type: isOutputTaskAFile(outputs) ? "file" : "object",
                    preview: outputs ? preview(outputs) : "",
                    expression: `outputs${formatStep(task.taskId)}`,
                    taskRunId: task.id,
                    searchText: [task.taskId, meta?.value, meta?.iteration]
                        .filter((value) => value !== undefined && value !== null && value !== "")
                        .join(" "),
                }
            })
    })

    /* ------------------------------- Sections -------------------------------- */

    // The roots an expression reaches for first; the context's other roots follow alphabetically.
    const CONTEXT_ROOTS = ["inputs", "vars", "labels", "trigger", "outputs", "execution", "flow"]

    function contextSections(context: Record<string, unknown>): ExplorerSection[] {
        const others = Object.keys(context).filter((root) => !CONTEXT_ROOTS.includes(root)).sort()
        return [...CONTEXT_ROOTS, ...others].flatMap((root) => {
            const value = context[root]
            return isPlainObject(value) ? [{key: root, label: root, items: itemsFromRecord(value, root)}] : []
        })
    }

    const sections = computed<ExplorerSection[]>(() => {
        const exec = execution.value
        if (props.context) {
            return contextSections(props.context)
        }
        if (props.scope) {
            return [{
                key: "taskOutputs",
                label: t("variable_explorer.task_outputs"),
                items: itemsFromRecord(props.scope.outputs, `outputs${formatStep(props.scope.taskId)}`),
            }]
        }
        return [
            {key: "variables", label: t("variables"), items: itemsFromRecord(exec?.variables, "vars")},
            {key: "triggers", label: t("triggers"), items: itemsFromRecord(triggerRecord(exec?.trigger), "trigger")},
            {key: "inputs", label: t("flow_inputs"), items: itemsFromRecord(exec?.inputs, "inputs").map((item) => ({...item, searchable: searchableInputIds.value.has(item.label)}))},
            {key: "tasksOutputs", label: t("variable_explorer.tasks_outputs"), items: taskItems.value},
            {key: "flowOutputs", label: t("flow_outputs"), items: itemsFromRecord(flowOutputs.value, "outputs").map((item) => ({...item, searchable: searchableOutputIds.value.has(item.label)}))},
        ]
    })

    /* ------------------------------- Selection ------------------------------- */

    /** `?expression=trigger.body` seeds the debugger with that expression. */
    function seededExpression() {
        if (props.scope) return ""
        const seed = route.query.expression?.toString()
        return seed ? `{{ ${seed} }}` : ""
    }

    /** `?select=trigger.variables` opens that item in the viewer, once, as soon as it exists. */
    let selectionApplied = false

    function applySeededSelection(available: ExplorerSection[]) {
        const target = route.query.select?.toString()
        if (props.scope || selectionApplied || !target) {
            return
        }
        const item = available.flatMap((section) => section.items)
            .find((candidate) => candidate.expression === target)
        if (!item) {
            return
        }
        selectionApplied = true
        void selectItem(item).then(() => {
            // selectItem rewrites the expression, so re-apply the link's own.
            const seed = seededExpression()
            if (seed) {
                expression.value = seed
            }
        })
    }

    const selectedValue = ref<unknown>(undefined)
    const selectedBase = ref<string>("")
    const selectedFlowOutputId = ref<string>()
    const selectedFlowInputId = ref<string>()
    const selectedSearchable = computed(() =>
        (selectedFlowOutputId.value !== undefined && searchableOutputIds.value.has(selectedFlowOutputId.value))
        || (selectedFlowInputId.value !== undefined && searchableInputIds.value.has(selectedFlowInputId.value)))
    const variableValueRenderer = useVariableValueRenderer()
    const customViewer = computed(() => selectedBase.value && selectedValue.value !== null ? variableValueRenderer(selectedBase.value, executionsStore.flow) : undefined)
    const selectedTaskId = ref<string | undefined>(undefined)
    const expressionPath = ref<string>("")
    const previewedValue = ref<unknown>(undefined)
    const expression = ref<string>(seededExpression())

    const isExpandableValue = computed(
        () => selectedValue.value !== null && typeof selectedValue.value === "object",
    )

    const fileSelectedOutput = computed(() => {
        const value = previewedValue.value
        if (typeof value === "string") {
            return Utils.isFile(value) ? value : undefined
        }
        if (value === null || typeof value !== "object" || Array.isArray(value)) {
            return undefined
        }

        const entries = Object.entries(value)
        // #19194: task outputs can include metadata beside `uri`; only a lone URI wrapper should open automatically.
        if (entries.length !== 1 || entries[0][0] !== "uri") {
            return undefined
        }

        const uri = entries[0][1]
        return typeof uri === "string" && Utils.isFile(uri) ? uri : undefined
    })

    const rawValue = computed(() =>
        typeof selectedValue.value === "string"
            ? selectedValue.value
            : JSON.stringify(selectedValue.value, null, 2),
    )

    // Only what is rendered is clipped: copyValue still hands over the whole value.
    const cappedRawValue = computed(() => Utils.capForDisplay(rawValue.value))

    const scalarDisplay = computed(() =>
        selectedValue.value === "" ? Utils.EMPTY_STRING_DISPLAY : cappedRawValue.value,
    )

    // The raw view only ever holds an object, so it previews as valid JSON rather than clipped text.
    const rawPreview = computed(() => Utils.boundForDisplay(selectedValue.value))

    const rawPreviewText = computed(() => JSON.stringify(rawPreview.value.value, null, 2) ?? "")

    const isRawTruncated = computed(() => cappedRawValue.value.length < rawValue.value.length)

    const rawValueSize = computed(() => Utils.humanTextSize(rawValue.value))

    async function selectItem(item: ExplorerItem) {
        if (item.taskRunId) {
            await loadTaskOutputs(item)
            selectedValue.value = taskOutputs.value[item.taskRunId]
        } else {
            selectedValue.value = item.value
        }
        selectedBase.value = item.expression
        detailOpen.value = true
        selectedTaskId.value = (execution.value?.taskRunList ?? [])
            .find((taskRun) => taskRun.id === item.taskRunId)?.taskId
        expressionPath.value = item.expression
        previewedValue.value = selectedValue.value
        // if the selectedValue is in the flow Outputs section,
        // it needs the `execution.` prefix to be debuggable.
        const sectionKey = sections.value.find((section) =>
            section.items.some(i => i.expression === item.expression))?.key
        const isFlowOutput = sectionKey === "flowOutputs"
        selectedFlowOutputId.value = isFlowOutput ? item.label : undefined
        selectedFlowInputId.value = sectionKey === "inputs" ? item.label : undefined
        const baseExpressionPath = isFlowOutput
            ? `execution.${item.expression}`
            : item.expression

        // if there is only one item in the tree, select it by default to save users one click
        // specially useful for files
        if(selectedValue.value && typeof selectedValue.value === "object" && Object.keys(selectedValue.value).length === 1) {
            const onlyKey = Object.keys(selectedValue.value)[0]
            const treePath = `${item.expression}${formatStep(onlyKey)}`
            const debugPath = `${baseExpressionPath}${formatStep(onlyKey)}`
            expressionPath.value = treePath
            previewedValue.value = (selectedValue.value as Record<string, unknown>)[onlyKey]
            expression.value = `{{ ${debugPath} }}`
        }else {
            expression.value = item.isExpression
                ? `{{ render(${baseExpressionPath}) }}`
                : `{{ ${baseExpressionPath} }}`
        }
    }

    const selectedLoopTaskId = computed(() => {
        const taskId = selectedTaskId.value
        if (!taskId || !loopTaskIds(executionsStore.flow).has(taskId)) {
            return undefined
        }
        const iterationCount = (selectedValue.value as {iterationCount?: unknown} | undefined)?.iterationCount
        return Number(iterationCount) > 0 ? taskId : undefined
    })

    /** The lone file of the previewed value, offered to the debugger without requiring an evaluation. */
    const debuggedFileUri = computed(() => {
        if (fileSelectedOutput.value) return fileSelectedOutput.value
        const files = collectFileUris(previewedValue.value)
        return files.length === 1 ? files[0] : undefined
    })

    function collectFileUris(value: unknown, found: string[] = []) {
        if (typeof value === "string") {
            if (Utils.isFile(value)) found.push(value)
        } else if (value !== null && typeof value === "object") {
            for (const child of Object.values(value)) {
                collectFileUris(child, found)
                if (found.length > 1) break
            }
        }
        return found
    }

    function onSelectPath(path: string, value: unknown) {
        expressionPath.value = path
        expression.value = `{{ ${path} }}`
        previewedValue.value = value
    }

    watch(sections, applySeededSelection, {immediate: true})

    /* --------------------------------- Viewer -------------------------------- */

    const viewMode = ref<"tree" | "raw">("tree")
    const viewModes = computed(() => [
        {label: t("variable_explorer.tree"), value: "tree"},
        {label: t("variable_explorer.raw_json"), value: "raw"},
    ])

    const isRawEditor = computed(() => viewMode.value === "raw" && isExpandableValue.value)

    async function copyValue() {
        await copyToClipboard(rawValue.value)
        toast.success(t("copied"))
    }

    function downloadValue() {
        // formatStep writes a non-identifier key as ["a.b"], so the last segment is not just a split.
        const path = expressionPath.value
        const last = path.match(/\["(.*)"\]$/)?.[1] ?? path.split(".").pop() ?? ""
        const name = last.replace(/[^\w.-]+/g, "_") || "output"
        Utils.downloadText(rawValue.value, `${name}.${isExpandableValue.value ? "json" : "txt"}`)
    }

    /* --------------------------------- Layout -------------------------------- */

    const leftWidth = ref(props.sidebarWidth)
    const rightWidth = ref(props.debugWidth)
    const isMobile = useIsMobile()

    const [DefineViewer, ReuseViewer] = createReusableTemplate()
    const detailOpen = ref(false)
    const debugOpen = ref<string[]>([])

    function closeDetail() {
        detailOpen.value = false
    }

    watch(
        () => props.scope?.outputs,
        () => {
            if (!props.scope || isMobile.value) return
            const items = sections.value.flatMap((section) => section.items)
            const target = items.find((item) => item.expression === selectedBase.value) ?? items[0]
            if (target) void selectItem(target)
        },
        {immediate: true},
    )

    watch(
        () => props.context,
        async () => {
            if (!selectedBase.value) return
            const item = sections.value.flatMap((section) => section.items)
                .find((candidate) => candidate.expression === selectedBase.value)
            if (!item) {
                selectedValue.value = undefined
                selectedBase.value = ""
                return
            }
            const wasOpen = detailOpen.value
            await selectItem(item)
            detailOpen.value = wasOpen
        },
    )
</script>

<style scoped>
.variable-explorer {
    /* Reset what an enclosing editor splitter (MultiPanelTabs) sets, since custom properties inherit. */
    --ks-splitter-panel-display: flex;
    --ks-splitter-panel-rows: none;
    --ks-splitter-panel-bg: transparent;
    --ks-splitter-bar-size: 0;

    display: flex;
    width: 100%;
    height: 100%;
    min-height: 0;
    overflow: hidden;
}

.variable-explorer__panel {
    display: flex;
    min-height: 0;
    overflow: hidden;
}

.variable-explorer__panel--main {
    border: 1px solid var(--ks-border-default);
    border-radius: var(--ks-spacing-2);
    overflow: hidden;
}

.variable-explorer__panel--sidebar {
    background-color: var(--ks-bg-base);
}

.variable-explorer__panel--debug {
    border-left: 1px solid var(--ks-border-default);
}

.viewer-notice {
    padding: var(--ks-spacing-4) var(--ks-spacing-4) 0;
}

.variable-explorer__splitter,
.variable-explorer__inner-splitter {
    height: 100%;
    min-height: 0;
}

.variable-explorer__inner-splitter {
    width: 100%;
}

.viewer {
    display: flex;
    flex-direction: column;
    width: calc(100% - var(--ks-spacing-2));
    height: 100%;
    min-height: 0;
    overflow: auto;
    background-color: var(--ks-bg-surface);
}

.viewer__header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--ks-spacing-2);
    padding: var(--ks-spacing-3) var(--ks-spacing-4);
    border-bottom: 1px solid var(--ks-border-default);
}

.viewer__title {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
}

.viewer__scalar {
    font-family: var(--ks-font-family-mono);
    font-size: var(--ks-font-size-sm);
    word-break: break-word;
    padding: var(--ks-spacing-2) var(--ks-spacing-4);
}

.viewer {
    .file-preview {
        padding: var(--ks-spacing-4);
    }
}

.truncated-banner {
    /* Padding on a wrapper, not a margin on the alert: the alert is width:100%, so a margin
       pushes it 32px past the panel and the whole panel scrolls sideways. */
    padding: 0 var(--ks-spacing-4);
}

.truncated-row {
    /* The alert's title is an inline span, so the row needs a width of its own to reach the edge. */
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--ks-spacing-3);
    width: 100%;
}

.viewer--fill {
    height: 100%;
    min-height: 0;
}

.debug {
    width: 100%;
    height: 100%;
    min-height: 0;
    padding: var(--ks-spacing-4);
    overflow-y: auto;
}

.variable-explorer__mobile {
    display: flex;
    flex-direction: column;
    width: 100%;
    height: 100%;
    min-height: 0;
}

.variable-explorer__mobile-main {
    display: flex;
    flex: 1 1 0;
    flex-direction: column;
    min-height: 0;
    border: 1px solid var(--ks-border-default);
    border-radius: var(--ks-spacing-2);
    overflow: hidden;
}

.variable-explorer__mobile-debug {
    flex: none;
    max-height: 60%;
    margin-top: var(--ks-spacing-2);
    overflow-y: auto;
}

.viewer__header--mobile {
    flex-wrap: wrap;
    justify-content: flex-start;
}

.viewer__breadcrumb {
    flex: 1 1 0;
    min-width: 0;
}

.viewer__modes {
    flex-basis: 100%;
}

@media (max-width: 767px) {
    .viewer {
        width: 100%;
    }

    .viewer__scalar code {
        white-space: pre-wrap;
        overflow-wrap: anywhere;
    }
}
</style>

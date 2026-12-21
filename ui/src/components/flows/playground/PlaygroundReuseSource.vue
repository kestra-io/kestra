<template>
    <KsForm labelPosition="top" class="reuse-source" @submit.prevent>
        <KsFormItem>
            <template #label>
                <span class="reuse-label-row">{{ $t("playground.reuse.label") }}</span>
            </template>
            <KsSelect
                :aria-label="$t('playground.reuse.label')"
                :modelValue="selected"
                :placeholder="$t('playground.reuse.choose_execution')"
                data-test="playground-reuse-mode"
                @update:model-value="onSelect"
                @visible-change="onVisibleChange"
            >
                <KsOptionGroup :label="$t('playground.reuse.group_playground')">
                    <KsOption :value="ReuseMode.LAST_RUN" :label="$t('playground.reuse.last_run')" />
                </KsOptionGroup>
                <KsOptionGroup :label="$t('playground.reuse.group_executions')">
                    <KsOption
                        v-for="execution in listed"
                        :key="execution.id"
                        :value="executionValue(execution.id)"
                        :label="executionLabel(execution)"
                        data-test="playground-reuse-recent"
                    />
                    <KsOption :value="BROWSE" :label="$t('playground.reuse.browse_all')" data-test="playground-reuse-browse" />
                </KsOptionGroup>
                <KsOptionGroup :label="$t('playground.reuse.group_none')">
                    <KsOption :value="ReuseMode.NONE" :label="$t('playground.reuse.none')" />
                </KsOptionGroup>
            </KsSelect>
            <KsText
                v-if="playgroundStore.reuseMode === ReuseMode.LAST_RUN && !playgroundStore.latestExecution"
                size="small"
                type="secondary"
                data-test="playground-reuse-no-last-run"
            >
                {{ $t("playground.reuse.no_last_run") }}
            </KsText>
        </KsFormItem>

        <KsDialog
            v-if="pickerOpen"
            v-model="pickerOpen"
            :title="$t('playground.reuse.picker_title')"
            appendToBody
            destroyOnClose
            large
        >
            <KsText type="secondary" tag="p" class="picker-hint">
                {{ playgroundStore.lastTaskId
                    ? $t("playground.reuse.picker_hint", {task: playgroundStore.lastTaskId})
                    : $t("playground.reuse.picker_hint_no_task") }}
            </KsText>
            <KsAlert
                v-if="noneReusable"
                type="info"
                showIcon
                class="picker-none-reusable"
                :title="$t('playground.reuse.none_reusable')"
                data-test="playground-reuse-none-reusable"
            >
                <template #action>
                    <KsButton size="small" data-test="playground-reuse-run-every-task" @click="runEveryTask">
                        {{ $t("playground.reuse.run_every_task") }}
                    </KsButton>
                </template>
            </KsAlert>
            <KsDataTable
                v-model:currentPage="currentPage"
                v-model:pageSize="pageSize"
                :loadData="loadData"
                :data="rows"
                :total="total"
                :pageSizeOptions="[10, 25]"
                :rowClassName="({row}: {row: Row}) => row.blocker ? 'disabled' : ''"
                data-test="playground-reuse-picker"
            >
                <KsTableColumn prop="id" :label="$t('id')">
                    <template #default="{row}">
                        <KsId :value="row.execution.id" />
                    </template>
                </KsTableColumn>
                <KsTableColumn prop="state" :label="$t('state')">
                    <template #default="{row}">
                        <KsExecutionStatus size="small" :status="row.execution.state.current" />
                    </template>
                </KsTableColumn>
                <KsTableColumn prop="startDate" :label="$t('start date')">
                    <template #default="{row}">
                        {{ row.execution.state.startDate ? dateUtils.dateFilter(row.execution.state.startDate) : "" }}
                    </template>
                </KsTableColumn>
                <KsTableColumn prop="revision" :label="$t('revision')">
                    <template #default="{row}">
                        {{ row.execution.flowRevision }}
                    </template>
                </KsTableColumn>
                <KsTableColumn prop="reuse" :label="$t('playground.reuse.label')">
                    <template #default="{row}">
                        <KsText v-if="row.blocker" size="small" type="secondary" data-test="playground-reuse-blocker">
                            {{ blockerMessage(row.blocker, row.execution.id, playgroundStore.lastTaskId) }}
                        </KsText>
                        <KsText v-else size="small">
                            {{ $t("playground.reuse.reusable") }}
                        </KsText>
                    </template>
                </KsTableColumn>
                <KsTableColumn columnKey="actions" align="right">
                    <template #default="{row}">
                        <KsButton
                            size="small"
                            :disabled="Boolean(row.blocker)"
                            :tooltip="row.blocker ? blockerMessage(row.blocker, row.execution.id, playgroundStore.lastTaskId) : undefined"
                            data-test="playground-reuse-use"
                            @click="use(row.execution.id)"
                        >
                            {{ $t("playground.reuse.use") }}
                        </KsButton>
                    </template>
                </KsTableColumn>
            </KsDataTable>
        </KsDialog>
    </KsForm>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {dateUtils} from "@kestra-io/design-system"
    import {usePlaygroundStore} from "../../../stores/playground"
    import {useExecutionsStore, type Execution} from "../../../stores/executions"
    import {useFlowStore} from "../../../stores/flow"
    import {failedLeaves, ReuseBlocker, ReuseMode} from "../../../stores/playgroundReuse"

    interface Row {
        id: string
        execution: Execution
        blocker?: ReuseBlocker
    }

    const {t} = useI18n()
    const playgroundStore = usePlaygroundStore()
    const executionsStore = useExecutionsStore()
    const flowStore = useFlowStore()

    const BROWSE = "browse"
    // More than three pushes "Browse all" below the visible part of the dropdown.
    const RECENT_COUNT = 3
    const executionValue = (id: string) => `execution:${id}`

    const pickerOpen = ref(false)
    const recent = ref<Execution[]>([])

    const selected = computed(() => {
        if (playgroundStore.reuseMode !== ReuseMode.EXECUTION) return playgroundStore.reuseMode
        return playgroundStore.reuseExecution ? executionValue(playgroundStore.reuseExecution.id) : undefined
    })

    /** The recent reusable executions, plus the chosen one when it is older than those. */
    const listed = computed(() => {
        const chosen = playgroundStore.reuseExecution
        return !chosen || recent.value.some(execution => execution.id === chosen.id) ? recent.value : [chosen, ...recent.value]
    })
    const currentPage = ref(1)
    const pageSize = ref(10)
    const rows = ref<Row[]>([])
    const total = ref(0)
    const noneReusable = computed(() => rows.value.length > 0 && rows.value.every(row => row.blocker))

    async function onSelect(value: string) {
        if (value === BROWSE) {
            pickerOpen.value = true
        } else if (value === ReuseMode.NONE || value === ReuseMode.LAST_RUN) {
            playgroundStore.reuseMode = value
            playgroundStore.reuseBlocked = undefined
        } else {
            await playgroundStore.chooseReuseExecution(value.slice(executionValue("").length))
        }
    }

    let recentLoad = 0
    async function onVisibleChange(visible: boolean) {
        if (!visible) return
        const load = ++recentLoad
        try {
            const {rows: candidates} = await loadRows(1, 10)
            if (load !== recentLoad) return
            recent.value = candidates.filter(row => !row.blocker).slice(0, RECENT_COUNT).map(row => row.execution)
        } catch (error) {
            console.error(error)
        }
    }

    watch(pickerOpen, (open) => {
        if (open) currentPage.value = 1
    })

    async function loadRows(page: number, size: number): Promise<{rows: Row[]; total: number}> {
        const flow = flowStore.flow
        if (!flow) return {rows: [], total: 0}
        const results = await executionsStore.findExecutions({
            "filters[namespace][EQUALS]": flow.namespace,
            "filters[flowId][EQUALS]": flow.id,
            page,
            size,
            sort: "state.startDate:desc",
            commit: false,
        })
        // The list holds no task runs, which the checks need to find where each replay would start.
        const [executions, graph] = await Promise.all([
            Promise.all(results.results.map(light => executionsStore.loadExecution({id: light.id, store: false}))),
            playgroundStore.lastTaskId ? flowStore.loadGraph({flow}) : Promise.resolve(undefined),
        ])
        return {
            rows: await Promise.all(executions.map(async execution => ({
                id: execution.id,
                execution,
                blocker: await playgroundStore.checkExecution(execution, playgroundStore.lastTaskId, graph),
            }))),
            total: results.total ?? 0,
        }
    }

    let pageLoad = 0
    async function loadData({page, size}: {page: number; size: number}) {
        const load = ++pageLoad
        const loaded = await loadRows(page, size)
        if (load !== pageLoad) return
        ({rows: rows.value, total: total.value} = loaded)
    }

    async function use(executionId: string) {
        if (await playgroundStore.chooseReuseExecution(executionId)) pickerOpen.value = false
    }

    function runEveryTask() {
        playgroundStore.reuseMode = ReuseMode.NONE
        playgroundStore.reuseBlocked = undefined
        pickerOpen.value = false
    }

    function executionLabel(execution: Execution): string {
        const params = {
            id: execution.id.slice(0, 8),
            state: execution.state.current,
            date: execution.state.startDate ? dateUtils.dateFilter(execution.state.startDate, "LT") : "",
        }
        const failedTask = failedLeaves(execution)[0]?.taskId
        return failedTask
            ? t("playground.reuse.execution_summary_failed", {...params, task: failedTask})
            : t("playground.reuse.execution_summary", params)
    }

    function blockerMessage(blocker: ReuseBlocker, id: string, task?: string): string {
        return t(`playground.reuse.blocker.${blocker}`, {id, task})
    }

</script>

<style scoped>
    .reuse-source {
        min-width: 0;
        --ks-select-height: 2rem;
    }

    /* An input's label is taller than a plain one (required mark, copy button): this keeps the two controls on one line. */
    .reuse-label-row {
        display: inline-flex;
        padding-bottom: var(--ks-spacing-1);
    }

    .picker-hint {
        margin: 0 0 var(--ks-spacing-3);
    }

    .picker-none-reusable {
        margin-bottom: var(--ks-spacing-3);
    }
</style>

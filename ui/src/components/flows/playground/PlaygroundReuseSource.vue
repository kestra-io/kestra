<template>
    <div class="reuse-source">
        <KsText size="small" type="secondary">
            {{ $t("playground.reuse.label") }}
        </KsText>
        <KsSelect
            :modelValue="playgroundStore.reuseMode"
            :aria-label="$t('playground.reuse.label')"
            size="small"
            class="reuse-mode"
            data-test="playground-reuse-mode"
            @update:model-value="onModeChange"
        >
            <KsOption :value="ReuseMode.NONE" :label="$t('playground.reuse.none')" />
            <KsOption :value="ReuseMode.LAST_RUN" :label="$t('playground.reuse.last_run')" />
            <KsOption :value="ReuseMode.EXECUTION" :label="$t('playground.reuse.execution')" />
        </KsSelect>
        <KsButton
            v-if="playgroundStore.reuseMode === ReuseMode.EXECUTION"
            link
            size="small"
            data-test="playground-reuse-execution"
            :title="playgroundStore.reuseExecution?.id"
            @click="pickerOpen = true"
        >
            {{ playgroundStore.reuseExecution ? executionLabel(playgroundStore.reuseExecution) : $t("playground.reuse.choose_execution") }}
        </KsButton>
        <KsText
            v-else-if="playgroundStore.reuseMode === ReuseMode.LAST_RUN && !playgroundStore.latestExecution"
            size="small"
            type="secondary"
            data-test="playground-reuse-no-last-run"
        >
            {{ $t("playground.reuse.no_last_run") }}
        </KsText>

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
            <KsDataTable
                v-model:currentPage="currentPage"
                v-model:pageSize="pageSize"
                :loadData="loadData"
                :data="rows"
                :total="total"
                :pageSizeOptions="[10, 25]"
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
                <KsTableColumn columnKey="actions" className="row-action">
                    <template #default="{row}">
                        <KsButton
                            size="small"
                            :disabled="Boolean(row.blocker)"
                            data-test="playground-reuse-use"
                            @click="use(row.execution.id)"
                        >
                            {{ $t("playground.reuse.use") }}
                        </KsButton>
                    </template>
                </KsTableColumn>
            </KsDataTable>
        </KsDialog>
    </div>
</template>

<script setup lang="ts">
    import {ref, watch} from "vue"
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

    const pickerOpen = ref(false)
    const currentPage = ref(1)
    const pageSize = ref(10)
    const rows = ref<Row[]>([])
    const total = ref(0)

    function onModeChange(mode: ReuseMode) {
        if (mode === ReuseMode.EXECUTION && !playgroundStore.reuseExecution) {
            pickerOpen.value = true
            return
        }
        playgroundStore.reuseMode = mode
        playgroundStore.reuseBlocked = undefined
    }

    watch(pickerOpen, (open) => {
        if (open) currentPage.value = 1
    })

    async function loadData({page, size}: {page: number; size: number}) {
        const flow = flowStore.flow
        if (!flow) return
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
        rows.value = await Promise.all(executions.map(async execution => ({
            id: execution.id,
            execution,
            blocker: await playgroundStore.checkExecution(execution, playgroundStore.lastTaskId, graph),
        })))
        total.value = results.total ?? 0
    }

    async function use(executionId: string) {
        await playgroundStore.chooseReuseExecution(executionId)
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
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        min-width: 0;
    }

    .reuse-mode {
        width: 15rem;
    }

    .picker-hint {
        margin: 0 0 var(--ks-spacing-3);
    }
</style>

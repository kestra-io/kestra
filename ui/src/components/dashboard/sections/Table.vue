<template>
    <div class="table-root">
        <TableQuickFilter :chart="props.chart" @change="onQuickFilterChange" />

        <Motion
            as="div"
            class="table-motion"
            :key="activeTab"
            :initial="{opacity: 0, y: 4}"
            :animate="{opacity: 1, y: 0}"
            :transition="{duration: 0.15, ease: 'easeOut'}"
        >
            <section id="table">
                <KsDataTable
                    ref="dataTable"
                    v-model:currentPage="currentPage"
                    v-model:pageSize="pageSize"
                    :id="containerID"
                    :data="data?.results ?? []"
                    :total="isPaginationEnabled(props.chart) ? data?.total ?? 0 : 0"
                    :loadData
                    :height="240"
                    tableLayout="fixed"
                    noPaginationGutter
                    noFirstColumnGutter
                >
                    <KsTableColumn
                        v-for="[key, value] in Object.entries(props.chart.data?.columns ?? {})"
                        :key
                        :label="value.displayName || key"
                        :align="value.columnAlignment?.toLowerCase()"
                        :width="value.field === 'STATE' ? 140 : undefined"
                        :minWidth="ENTITY_LINK_FIELDS.includes(value.field) ? 140 : undefined"
                    >
                        <template #default="scope">
                            <template v-if="resolvedComponent(value.field) === undefined">
                                {{ scope.row[key] }}
                            </template>
                            <component
                                v-else
                                :is="resolvedComponent(value.field)"
                                v-bind="resolvedProps(value.field, key, scope.row)"
                            />
                        </template>
                    </KsTableColumn>
                    <template #empty>
                        <KsNoData :title="EMPTY_TEXT" class="empty" />
                    </template>
                </KsDataTable>
            </section>
        </Motion>
    </div>
</template>

<script setup lang="ts">
    import {computed, ref, useTemplateRef, watch} from "vue"

    import {useStorage} from "@vueuse/core"
    import {Motion} from "motion-v"
    import {KsExecutionStatus} from "@kestra-io/design-system"

    import type {Chart} from "../types.ts"
    import {isPaginationEnabled, useChartGenerator} from "../composables/useDashboards"
    import TableQuickFilter from "./TableQuickFilter.vue"
    import {stateFilterForTab} from "./quickFilters"
    import Date from "./table/columns/Date.vue"
    import Duration from "./table/columns/Duration.vue"
    import Link from "./table/columns/Link.vue"
    import Namespace from "./table/columns/Namespace.vue"
    import {useStateFilter} from "../../filter/composables/useStateFilter"
    import {QueryFilter} from "@kestra-io/kestra-sdk"

    const {navigateToStateFilter} = useStateFilter()

    const props = withDefaults(defineProps<{
        dashboardId?: string;
        chart: Chart;
        filters?: QueryFilter[];
        showDefault?: boolean;
    }>(), {
        dashboardId: undefined,
        filters: () => [],
        showDefault: false,
    })

    const containerID = `${props.chart.id}__${Math.random()}`

    // Identifier columns get a larger share of the flexible width so namespace and flow ids stay readable; dates truncate recoverably behind their tooltip.
    const ENTITY_LINK_FIELDS = ["NAMESPACE", "FLOW_ID"]

    const hasIdColumn = computed(() =>
        Object.values(props.chart.data?.columns ?? {}).some((c: any) => c?.field === "ID"),
    )

    const resolvedComponent = (field: string) => {
        switch (field) {
        case "ID":
        case "FLOW_ID":
            return Link
        case "NAMESPACE":
            return Namespace
        case "STATE":
            return KsExecutionStatus
        case "DURATION":
            return Duration
        default:
            if (field?.toLowerCase().includes("date")) return Date
            return undefined
        }
    }

    const resolvedProps = (field: string, key: string, row: Record<string, any>) => {
        const baseProps = {field: key, row, columns: props.chart.data?.columns ?? {}}

        switch (field) {
        case "ID":
            return {...baseProps, execution: true}
        case "FLOW_ID":
            return {...baseProps, flow: true, colored: !hasIdColumn.value}
        case "NAMESPACE":
            return {field: row[key]}
        case "STATE":
            return {
                size: "small",
                status: row[key].toString(),
                clickable: true,
                onClick: () => navigateToStateFilter(row[key].toString()),
            }
        case "DURATION":
            return {field: row[key], startDate: row["start_date"]}
        default:
            if (field.toLowerCase().includes("date")) {
                return {field: row[key], relative: field === "NEXT_EXECUTION_DATE"}
            }
            return {}
        }
    }

    const data = ref()
    const activeTab = ref("all")
    const stateFilter = ref<QueryFilter | null>(stateFilterForTab(props.chart, "all"))
    const currentPage = ref(1)
    const pageSize = useStorage(
        `dashboard-page-size:${props.dashboardId ?? "default"}:${props.chart.id}`,
        25,
        sessionStorage,
        {writeDefaults: false},
    )

    const dataTable = useTemplateRef("dataTable")

    const {EMPTY_TEXT, generate, requestFilters} = useChartGenerator(props.dashboardId, props, false)

    let pendingRequest = 0
    const loadData = async ({page, size}: {page: number; size: number}) => {
        const requestId = ++pendingRequest
        const pagination = isPaginationEnabled(props.chart) ? {pageNumber: page, pageSize: size} : undefined
        const append = stateFilter.value ? [stateFilter.value] : undefined
        const results = await generate(pagination, undefined, append)
        if (requestId !== pendingRequest) return
        data.value = results
    }

    // The table remounts under the Motion key, and loads the new tab's first page on mount.
    const onQuickFilterChange = (filter: QueryFilter | null, tab: string) => {
        stateFilter.value = filter
        activeTab.value = tab
        currentPage.value = 1
    }

    function refresh() {
        return dataTable.value?.reload()
    }

    function exportParameters() {
        return {
            ...(isPaginationEnabled(props.chart) ? {pageNumber: currentPage.value, pageSize: pageSize.value} : {}),
            filters: stateFilter.value ? [stateFilter.value] : [],
        }
    }

    defineExpose({refresh, exportParameters})

    const requestFiltersKey = computed(() => JSON.stringify(requestFilters.value))
    watch(requestFiltersKey, () => dataTable.value?.resetAndReload())
</script>

<style scoped lang="scss">
    .table-root {
        display: flex;
        flex-direction: column;
        height: 100%;
    }

    .table-motion {
        flex: 1;
        min-height: 0;
    }

    .empty {
        min-height: 200px;
    }

    :deep(.ks-data-table-content) {
        border-top: 1px solid var(--ks-border-default);
        border-bottom: 1px solid var(--ks-border-default);
        padding: var(--ks-spacing-2) 0;
    }

    :deep(.kel-pagination) {
        margin-bottom: 0 !important;
        flex-wrap: wrap;
        row-gap: var(--ks-spacing-2);
    }
</style>

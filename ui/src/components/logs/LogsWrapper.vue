<template>
    <TopNavBar v-if="!embed" :title="routeInfo.title" />
    <section v-bind="$attrs" :class="{'container': !embed}" class="log-panel">
        <div class="log-content">
            <KsDataTable
                data-test="logs-wrapper-previous-table"
                ref="dataTable"
                :loadData="loadData"
                :currentPage="urlPage"
                :pageSize="urlSize"
                @ready="ready = true"
                @loaded="onLoaded"
                @page-changed="onPageChanged"
                :total="logsStore.total"
            >
                <template #navbar v-if="!embed || showFilters">
                    <KSFilter
                        :configuration="logFilter"
                        :tableOptions="logTableOptions"
                        :defaultScope="false"
                        @filter="onFilterRouteSync"
                    />
                </template>

                <template v-if="showStatChart() && logsStore.logs && logsStore.logs.length > 0" #top>
                    <Sections
                        ref="dashboard"
                        :charts
                        :dashboard="DEFAULT_DASHBOARD"
                        showDefault
                        class="logs-chart"
                        selectableChartId="logs_timeseries"
                        :brushStart="brushRange?.startDate"
                        :brushEnd="brushRange?.endDate"
                        @chart-select="onChartSelect"
                    />
                </template>

                <template #table>
                    <div v-ks-loading="isLoading">
                        <div
                            v-if="canDelete && (selection.length > 0 || queryBulkAction) && logsStore.logs && logsStore.logs.length > 0"
                            class="logs-bulk-actions"
                            data-test="logs-bulk-actions"
                        >
                            <KsBulkSelect
                                :selectAll="queryBulkAction"
                                :selectionCount="selection.length"
                                :total="logsStore.total"
                                @toggle-all="toggleAllSelection"
                                @unselect="toggleAllUnselected"
                            >
                                <KsButton :icon="Delete" data-test="logs-bulk-delete" @click="confirmDeleteLogs">
                                    {{ $t("delete") }}
                                </KsButton>
                            </KsBulkSelect>
                        </div>

                        <div class="logs-toolbar">
                            <div class="logs-toolbar__left">
                                <LogLevelNavigator
                                    v-for="level in presentLevels"
                                    :key="level"
                                    filterMode
                                    :level="level"
                                    :totalCount="serverLevelCounts[level]"
                                    @select="selectLevel(level)"
                                />
                            </div>
                            <div class="logs-toolbar__actions">
                                <LogDisplaySettings />
                                <KsButton data-test="logs-wrapper-open-download" square type="default" size="default" :icon="Download" :aria-label="$t('download logs')" :tooltip="$t('download logs')" @click="openDownload" />
                                <KsButton data-test="logs-wrapper-copy-all-logs" square type="default" size="default" :icon="ContentCopy" :aria-label="$t('copy logs')" :tooltip="$t('copy logs')" @click="copyAllLogs" />
                            </div>
                        </div>
                        <div v-if="logsStore.logs !== undefined && logsStore.logs?.length > 0" class="logs-wrapper">
                            <div
                                v-for="(log, i) in logsStore.logs"
                                :key="log.key ?? `${log.taskRunId}-${i}`"
                                class="log-row"
                                data-test="log-row"
                                :class="{'log-0': i === 0, 'log-row--selected': log.key && selection.includes(log.key)}"
                            >
                                <KsCheckbox
                                    v-if="canDelete && log.key"
                                    class="log-row__checkbox"
                                    data-test="log-row-checkbox"
                                    :aria-label="$t('select')"
                                    :modelValue="selection.includes(log.key)"
                                    @change="(value: string | number | boolean) => toggleRow(log.key!, Boolean(value))"
                                />
                                <LogLine
                                    class="log-row__content"
                                    level="TRACE"
                                    filter=""
                                    :highlight="searchTerm"
                                    :excludeMetas="isFlowEdit ? ['namespace', 'flowId'] : []"
                                    :log="log"
                                    clickableLevel
                                    @filter="onValueFilter"
                                    @filter-level="selectLevel"
                                />
                            </div>
                        </div>

                        <div v-else-if="!isLoading">
                            <KsNoData
                                v-if="hasUserFilters"
                                :title="$t('no_logs_data_title')"
                                :description="$t('no_logs_data_description')"
                            />
                            <KsNoData
                                v-else-if="hiddenBelowLevel"
                                :title="$t('no_logs_in_range_at_level_title', {level: hiddenBelowLevel})"
                                :description="$t('no_logs_in_range_description')"
                            />
                            <KsNoData
                                v-else
                                :title="$t('no_logs_in_range_title')"
                                :description="$t('no_logs_in_range_description')"
                            />
                        </div>

                        <div
                            v-if="logsStore.isCursorMode && (logsStore.hasPreviousPage || logsStore.hasNextCursor)"
                            class="logs-cursor-nav"
                        >
                            <KsButton
                                data-test="logs-wrapper-load-previous"
                                v-if="logsStore.hasPreviousPage"
                                type="default"
                                :loading="isLoading"
                                :aria-label="$t('previous')"
                                @click="loadPrevious"
                            >
                                {{ $t("previous") }}
                            </KsButton>
                            <KsButton
                                data-test="logs-wrapper-load-next"
                                v-if="logsStore.hasNextCursor"
                                type="default"
                                :loading="isLoading"
                                :aria-label="$t('next')"
                                @click="loadNext"
                            >
                                {{ $t("next") }}
                            </KsButton>
                        </div>
                    </div>
                </template>
            </KsDataTable>
        </div>

        <KsDialog data-test="logs-wrapper-download-open-dialog" v-model="downloadOpen" :title="$t('download logs')" destroyOnClose>
            <p class="download-hint">{{ $t('download_logs_description') }}</p>
            <QuickFilters
                :levels="VALUES.LEVELS"
                :intervals="quickIntervals"
                :level="downloadLevel?.value"
                :timeRange="downloadTimeRange"
                :levelLabel="$t('filter.level_log_executions.label')"
                :intervalLabel="$t('filter.timeRange_log.label')"
                @update:level="(value: string) => (downloadLevel = {value, direction: downloadLevel?.direction ?? 'min'})"
                @update:time-range="(value: string) => (downloadTimeRange = value)"
            />
            <template #footer>
                <KsButton data-test="logs-wrapper-download-open" @click="downloadOpen = false">{{ $t('cancel') }}</KsButton>
                <KsButton data-test="logs-wrapper-download-logs" type="primary" :loading="downloading" @click="downloadLogs">
                    {{ $t('download') }}
                </KsButton>
            </template>
        </KsDialog>
    </section>
</template>

<script setup lang="ts">
    import {ref, computed, h, nextTick, watch, useTemplateRef, onBeforeUnmount} from "vue"
    import {getActivePinia} from "pinia"
    import {useRoute, useRouter, type LocationQueryRaw} from "vue-router"
    import {routeFamily} from "../../utils/routeFamily"
    import {I18nT, useI18n} from "vue-i18n"
    import Delete from "vue-material-design-icons/Delete.vue"
    import {useLogFilter} from "../filter/configurations/logFilter"
    import {useValues} from "../filter/composables/useValues"
    import QuickFilters from "../filter/QuickFilters.vue"
    import useRestoreUrl from "../../composables/useRestoreUrl"
    import {KsFilter as KSFilter, KsMessageBox, applyDefaultFilters, deepMerge} from "@kestra-io/design-system"

    const {loadInit} = useRestoreUrl()
    import Sections from "../dashboard/sections/Sections.vue"
    import type {Chart} from "../dashboard/types"
    import TopNavBar from "../../components/layout/TopNavBar.vue"
    import LogLine from "../logs/LogLine.vue"
    import {storageKeys} from "../../utils/constants"
    import {usePageSize} from "../../composables/usePageSize"
    import {
        decodeSearchParams,
        encodeFiltersToQuery,
        getUniqueFilters,
        isValidFilter,
        keyOfComparator,
    } from "@kestra-io/design-system"
    import type {AppliedFilter} from "@kestra-io/design-system"
    import {
        hasUnsupportedRouteLevelComparator,
        levelToRequestParams,
        normalizeRouteLevelFilter,
        readAppliedLevelFilter,
        readRouteLevelFilter,
    } from "@kestra-io/design-system"
    import {useRouteFilterPolicy} from "@kestra-io/design-system"
    import type {LevelFilterValue} from "@kestra-io/design-system"
    import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
    import YAML_CHART from "../dashboard/assets/logs_timeseries_chart.yaml?raw"
    import {useLogsStore, useScopedLogsStore} from "../../stores/logs"
    import useRouteContext from "../../composables/useRouteContext"
    import {useCanViewDashboardCharts} from "../../composables/useCanViewDashboardCharts"
    import * as Utils from "../../utils/utils"
    import {useToast} from "../../utils/toast"
    import {useAuthStore} from "override/stores/auth"
    import action from "../../models/action"
    import resource from "../../models/resource"
    import Download from "vue-material-design-icons/Download.vue"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"
    import LogDisplaySettings from "./LogDisplaySettings.vue"
    import LogLevelNavigator from "./LogLevelNavigator.vue"
    import {buildValueFilterQuery} from "./logValueFilter"
    import {hasUserLogFilters} from "./logsEmptyState"
    import {DEFAULT_DASHBOARD} from "../../stores/dashboard"
    import {buildBrushClearQuery, buildBrushTimeRangeQuery, readBrushRange, withoutTimeFilters, type BrushRange} from "../../utils/logsBrushMappers"

    const props = withDefaults(defineProps<{
        logLevel?: string;
        embed?: boolean;
        showFilters?: boolean;
        filters?: LocationQueryRaw;
        reloadLogs?: number;
        namespace?: string | null;
        restoreurl?: boolean;
        withCharts?: boolean;
        logsStoreScope?: string;
    }>(), {
        embed: false,
        showFilters: false,
        filters: undefined,
        logLevel: undefined,
        reloadLogs: undefined,
        namespace: undefined,
        restoreurl: undefined,
        withCharts: true,
        logsStoreScope: undefined,
    })
    defineEmits(["expand-subflow", "go-to-detail", "goToDetail"])

    const route = useRoute()
    const router = useRouter()
    const {t} = useI18n()
    const toast = useToast()
    const logsStore = props.logsStoreScope ? useScopedLogsStore(props.logsStoreScope) : useLogsStore()
    if (props.logsStoreScope) {
        const pinia = getActivePinia()
        onBeforeUnmount(() => {
            logsStore.$dispose()
            if (pinia) delete pinia.state.value[logsStore.$id]
        })
    }
    const logFilter = useLogFilter()
    const {VALUES} = useValues("logs")
    const quickIntervals = computed(() => [
        {label: t("datepicker.short.15m"), value: "PT15M"},
        {label: t("datepicker.short.1h"), value: "PT1H"},
        {label: t("datepicker.short.12h"), value: "PT12H"},
        {label: t("datepicker.short.1d"), value: "PT24H"},
        {label: t("datepicker.short.7d"), value: "PT168H"},
    ])
    const dataTable = useTemplateRef("dataTable")
    const ready = ref(false)

    const selection = ref<string[]>([])
    const queryBulkAction = ref(false)

    const toggleRow = (id: string, checked: boolean) => {
        if (checked) {
            if (!selection.value.includes(id)) {
                selection.value.push(id)
            }
        } else {
            selection.value = selection.value.filter(s => s !== id)
            queryBulkAction.value = false
        }
    }

    const toggleAllSelection = () => {
        queryBulkAction.value = true
        const visibleIds = (logsStore.logs ?? [])
            .map(l => l.key)
            .filter((id): id is string => Boolean(id))
        selection.value = Array.from(new Set([...selection.value, ...visibleIds]))
    }

    const toggleAllUnselected = () => {
        selection.value = []
        queryBulkAction.value = false
    }

    const confirmDeleteLogs = () => {
        const count = queryBulkAction.value ? logsStore.total : selection.value.length
        if (count === 0) {
            return
        }

        KsMessageBox.confirm(
            h(I18nT, {keypath: "bulk delete logs", tag: "span", scope: "global"}, {
                count: () => h("code", String(count)),
            }),
            t("confirmation"),
            {
                confirmButtonText: t("delete"),
                cancelButtonText: t("cancel"),
                type: "warning",
            },
        ).then(() => {
            const promise = queryBulkAction.value
                ? logsStore.queryDeleteLogs(loadQuery({minLevel: props.filters ? null : effectiveLogLevel.value}))
                : logsStore.bulkDeleteLogs(selection.value)

            return promise.then(() => {
                toast.deleted(t("logs"))
                toggleAllUnselected()
                lastCountedKey = ""
                refresh()
            })
        }).catch(() => {})
    }

    const routeInfo = computed(() => ({
        title: t("logs"),
    }))
    useRouteContext(routeInfo, props.embed)

    const isLoading = ref(false)
    const lastRefreshDate = ref(new Date())
    const showChart = ref(localStorage.getItem(storageKeys.SHOW_LOGS_CHART) !== "false")
    const dashboardRef = useTemplateRef("dashboard")

    const isFlowEdit = computed(() => routeFamily(route.name) === "flows/update")
    const isNamespaceEdit = computed(() => routeFamily(route.name) === "namespaces/update")
    const authStore = useAuthStore()
    const deleteScopeNamespace = computed(() => {
        if (props.namespace) return props.namespace
        if (isFlowEdit.value) return String(route.params.namespace)
        if (isNamespaceEdit.value) return String(route.params.id)
        return undefined
    })
    const canDelete = computed(() => deleteScopeNamespace.value
        ? authStore.user?.isAllowed(resource.EXECUTION, action.DELETE, deleteScopeNamespace.value)
        : authStore.user?.hasAnyActionOnAnyNamespace(resource.EXECUTION, action.DELETE))
    const hasLevelFilterUI = computed(() => !props.embed || props.showFilters)
    const defaultLogLevel = computed(() =>
        typeof window !== "undefined"
            ? localStorage.getItem(storageKeys.DEFAULT_LOG_LEVEL) || "INFO"
            : "INFO",
    )
    const {
        effectiveValue: effectiveLogLevel,
        isRouteSettled: isLevelRouteSettled,
        syncFromAppliedFilters: syncLevelFromAppliedFilters,
    } = useRouteFilterPolicy<LevelFilterValue>({
        enabled: () => !props.filters && hasLevelFilterUI.value,
        explicitValue: () => props.logLevel ? {value: props.logLevel, direction: "min"} : undefined,
        defaultValue: () => ({value: defaultLogLevel.value, direction: "min"}),
        applyDefaultIfMissing: () => true,
        fallbackValue: () => undefined,
        readFromRoute: readRouteLevelFilter,
        writeToRoute: normalizeRouteLevelFilter,
        hasUnsupportedRouteValue: hasUnsupportedRouteLevelComparator,
        readFromAppliedFilters: readAppliedLevelFilter,
        shouldSyncFromAppliedFilters: (filters, routeQuery) => {
            const encodedFilters = encodeFiltersToQuery(
                getUniqueFilters(filters.filter(isValidFilter)),
                keyOfComparator,
            )

            return !Object.entries(encodedFilters).some(
                ([key, value]) =>
                    !key.startsWith("filters[level][") &&
                    routeQuery[key] !== value,
            )
        },
    })
    const filterDefaultQuery = computed(() => applyDefaultFilters({}, {
        namespace: logFilter.value.keys?.some((key) => key.key === "namespace") ? undefined : null,
        includeTimeRange: true,
        includeScope: false,
    }).query)
    const hasUserFilters = computed(() => hasUserLogFilters(props.filters ?? route.query, {
        defaultLevel: defaultLogLevel.value,
        defaultQuery: props.filters ? undefined : filterDefaultQuery.value,
        scopeFields: props.filters ? ["namespace", "flowId", "triggerId"] : [],
    }))
    const hiddenBelowLevel = computed(() => {
        const level = effectiveLogLevel.value
        return level?.direction === "min" && level.value !== "TRACE" ? level.value : undefined
    })
    const searchTerm = computed(() => {
        const key = Object.keys(route.query).find((k) => k.startsWith("filters[q]"))
        return key ? String(route.query[key] ?? "") : ""
    })

    // Kind has no bespoke handling here: when no kind filter is in the URL the backend defaults to
    // NORMAL only, and an explicit kind chip flows through `...routeFilters` like any other filter.
    const selectedTimeRange = computed(() => {
        if (route.query.timeRange) {
            return route.query.timeRange as string
        }

        const decodedParams = decodeSearchParams(route.query)
        const timeRangeFilter = decodedParams.find(item => item?.field === "timeRange")
        const rawValue = timeRangeFilter?.value

        if (Array.isArray(rawValue)) {
            return rawValue[0]
        }

        return rawValue as string | undefined
    })
    const brushRange = computed(() => readBrushRange(route.query))

    function onChartSelect(range: BrushRange | null) {
        router.push({
            query: range
                ? buildBrushTimeRangeQuery(route.query, range, pageKey)
                : buildBrushClearQuery(route.query, pageKey),
        })
    }

    const flowId = computed(() => route.params.id)
    const routeNamespace = computed(() => route.params.namespace ?? route.params.id)
    const charts = computed(() => {
        const chart = YAML_UTILS.parse<Chart>(YAML_CHART)
        return chart ? [{...chart, content: YAML_CHART}] : []
    })

    const loadQuery = (base: Record<string, unknown>) => {
        const {page: _p, size: _s, sort: _so, logsPage: _lp, logsSize: _ls, ...routeFilters} = route.query
        let queryFilter = props.filters ?? {...routeFilters}

        if (isFlowEdit.value) {
            queryFilter["filters[namespace][EQUALS]"] = routeNamespace.value
            queryFilter["filters[flowId][EQUALS]"] = flowId.value
        } else if (isNamespaceEdit.value) {
            queryFilter["filters[namespace][EQUALS]"] = routeNamespace.value
        }

        if (!props.filters) {
            queryFilter = normalizeRouteLevelFilter(queryFilter, effectiveLogLevel.value)
        }

        return deepMerge(base, queryFilter)
    }

    let hasLoadedOnce = false
    const loadData = async ({page, size}: {page: number; size: number; sort?: string}) => {
        if (!loadInit.value || !isLevelRouteSettled.value) return
        hasLoadedOnce = true
        isLoading.value = true

        await logsStore.findLogs(loadQuery({
            page,
            size,
            sort: "timestamp:desc",
        }))
            .finally(() => {
                isLoading.value = false
            })
    }

    const loadNext = async () => {
        isLoading.value = true
        await logsStore.loadNextPage(loadQuery({
            size: urlSize.value,
            sort: "timestamp:desc",
        }))
            .finally(() => {
                isLoading.value = false
            })
    }

    const loadPrevious = async () => {
        isLoading.value = true
        await logsStore.loadPreviousPage(loadQuery({
            size: urlSize.value,
            sort: "timestamp:desc",
        }))
            .finally(() => {
                isLoading.value = false
            })
    }

    const downloadOpen = ref(false)
    const downloadLevel = ref<LevelFilterValue | undefined>(undefined)
    const downloadTimeRange = ref<string | undefined>(undefined)
    const downloading = ref(false)

    const openDownload = () => {
        const level = effectiveLogLevel.value
        downloadLevel.value = level?.direction === "min" || level?.direction === "max"
            ? level
            : undefined
        // An embedded wrapper (e.g. the dashboard drill-down) gets its own filters, so the dialog has to
        // start from their range and not from the host page's URL, or an untouched dialog would swap it.
        const embeddedRange = props.filters?.["filters[timeRange][EQUALS]"]
        downloadTimeRange.value = props.filters
            ? (typeof embeddedRange === "string" ? embeddedRange : undefined)
            : selectedTimeRange.value ?? undefined
        downloadOpen.value = true
    }

    const downloadLogs = () => {
        const {
            page: _p, size: _s, sort: _so, logsPage: _lp, logsSize: _ls,
            level: _l, startDate: _sd, endDate: _ed, ...routeFilters
        } = route.query
        const params: LocationQueryRaw = props.filters ? {...props.filters} : {...routeFilters}

        if (isFlowEdit.value) {
            params["filters[namespace][EQUALS]"] = routeNamespace.value
            params["filters[flowId][EQUALS]"] = flowId.value
        } else if (isNamespaceEdit.value) {
            params["filters[namespace][EQUALS]"] = routeNamespace.value
        }

        Object.keys(params)
            .filter((k) => k.startsWith("filters[level]"))
            .forEach((k) => delete params[k])
        Object.assign(params, levelToRequestParams(downloadLevel.value))

        // Only `filters[...]` keys reach the backend, so the dialog's range has to replace the
        // page's time filters there, the same way the level is swapped above.
        const query = downloadTimeRange.value ? withoutTimeFilters(params, downloadTimeRange.value) : params
        query.sort = "timestamp:desc"

        downloading.value = true
        logsStore.downloadLogs(query)
            .then((result) => {
                downloadOpen.value = false

                // No lines means no file either way, so staying silent would read as a broken
                // button — which is the silence this whole change exists to remove.
                if (result.downloaded === 0) {
                    if (result.outcome === "complete") toast.warning(t("logs_download_empty"))
                    else toast.error(t("logs_download_failed"))
                    return
                }

                // A known total is the useful number, whether the export was capped or cut short.
                const skipped = result.total === undefined ? undefined : result.total - result.downloaded
                if (skipped !== undefined && skipped > 0) {
                    toast.warning(t("logs_download_truncated", {downloaded: result.downloaded, skipped}))
                } else if (result.outcome === "failed") {
                    toast.warning(t("logs_download_partial", {downloaded: result.downloaded}))
                } else if (result.outcome === "capped") {
                    toast.warning(t("logs_download_capped", {downloaded: result.downloaded}))
                }
            })
            .finally(() => (downloading.value = false))
    }

    const LEVEL_ORDER = ["TRACE", "DEBUG", "INFO", "WARN", "ERROR"]
    const serverLevelCounts = ref<Record<string, number>>({})
    const presentLevels = computed(() => LEVEL_ORDER.filter((level) => (serverLevelCounts.value[level] ?? 0) > 0))

    let lastCountedKey = ""
    const refreshLevelCounts = () => {
        // Cursor stores can't produce per-level counts, so the quick-filter chips (which key off a
        // non-zero count) are hidden in cursor mode; level filtering stays available from the filter bar.
        if (!loadInit.value || !isLevelRouteSettled.value || logsStore.isCursorMode || lastCountedKey === filterQueryKey.value) return
        const key = filterQueryKey.value
        lastCountedKey = key
        logsStore.levelCounts(loadQuery({})).then((counts) => {
            if (key === filterQueryKey.value) serverLevelCounts.value = counts
        })
    }

    const selectLevel = (level: string) => {
        const query: LocationQueryRaw = {...route.query}
        Object.keys(query)
            .filter((key) => key.startsWith("filters[level]"))
            .forEach((key) => delete query[key])
        query["filters[level][GREATER_THAN_OR_EQUAL_TO]"] = level
        query[pageKey] = "1"
        router.push({query})
    }

    const onValueFilter = ({field, value, negate}: {field: string; value: string; negate: boolean}) => {
        const query = buildValueFilterQuery(route.query, field, value, negate, pageKey)
        if (query) router.push({query})
    }

    const copyAllLogs = () => {
        const text = (logsStore.logs ?? [])
            .map((l) => `${(l.level ?? "").padEnd(5)} ${l.timestamp} ${(l.message ?? "").replace(/\s+$/, "")}`)
            .join("\n")
        Utils.copy(text)
        toast.success(t("logs_copied"))
    }

    const onFilterRouteSync = (filters: AppliedFilter[]) => {
        if (props.filters || !hasLevelFilterUI.value) {
            return
        }

        syncLevelFromAppliedFilters(filters)
    }

    const pageKey = props.embed ? "logsPage" : "page"
    const sizeKey = props.embed ? "logsSize" : "size"
    const urlPage = computed(() => Number(route.query[pageKey]) || 1)
    const {pageSize: urlSize, rememberPageSize} = usePageSize(computed(() => route.query[sizeKey]))

    const pinToBottom = ref(false)

    const onPageChanged = ({page, size, replace}: {page: number; size: number; replace?: boolean}) => {
        pinToBottom.value = !props.embed
        rememberPageSize(size)
        router[replace ? "replace" : "push"]({query: {...route.query, [pageKey]: String(page), [sizeKey]: String(size)}})
    }

    const onLoaded = () => {
        refreshLevelCounts()
        if (!pinToBottom.value) return
        pinToBottom.value = false
        const main = document.querySelector("main")
        if (!main) return
        requestAnimationFrame(() => {
            main.scrollTop = main.scrollHeight
        })
    }

    const filterQueryKey = computed(() => {
        const {page: _p, size: _s, sort: _so, logsPage: _lp, logsSize: _ls, ...filters} = route.query
        return JSON.stringify(filters)
    })
    watch(filterQueryKey, () => {
        toggleAllUnselected()
        dataTable.value?.resetAndReload()
    })

    // The first load is gated on the level default having landed in the URL, and the query change
    // that lands it is what reloads the table. When the gate opens without one — `isRouteSettled`
    // giving up on a navigation that never lands — nothing else would trigger that first load.
    watch(isLevelRouteSettled, (settled) => {
        if (!settled) return
        nextTick(() => {
            if (hasLoadedOnce || isLoading.value) return
            dataTable.value?.reload()
        })
    })

    const canViewCharts = useCanViewDashboardCharts(() => props.namespace)

    const showStatChart = () => props.withCharts && canViewCharts.value && showChart.value && !logsStore.isCursorMode

    const onShowChartChange = (value: boolean) => {
        showChart.value = value
        localStorage.setItem(storageKeys.SHOW_LOGS_CHART, value.toString())
        if (showStatChart()) {
            dataTable.value?.reload()
        }
    }

    const refresh = () => {
        lastRefreshDate.value = new Date()
        if (dashboardRef.value) {
            dashboardRef.value.refreshCharts()
        }
        dataTable.value?.reload()
    }

    // The chart toggle is hidden (not just inert) in cursor mode: cursor stores don't aggregate, so
    // the timeseries chart it controls can't be built — see `showStatChart` above.
    const logTableOptions = computed(() => ({
        chart: {shown: !logsStore.isCursorMode && canViewCharts.value, value: showChart.value, callback: onShowChartChange},
        refresh: {shown: true, callback: refresh},
        columns: {shown: false},
    }))

    watch(() => props.reloadLogs, (newValue) => {
        if (newValue) refresh()
    })

    watch(() => logsStore.logs, (logs) => {
        const listedIds = new Set((logs ?? []).map(log => log.key))
        selection.value = selection.value.filter(id => listedIds.has(id))
        if (selection.value.length === 0) {
            queryBulkAction.value = false
        }
    })
</script>
<style scoped>

    .logs-chart {
        margin-bottom: var(--ks-spacing-5);
    }

    .download-hint {
        margin: 0 0 var(--ks-spacing-3);
        color: var(--ks-text-secondary);
        font-size: var(--ks-font-size-sm);
    }

    .shadow {
        box-shadow: 0px 2px 4px 0px var(--ks-shadow-element) !important;
    }

    .logs-cursor-nav {
        display: flex;
        justify-content: center;
        gap: var(--ks-spacing-2);
        margin: 0 var(--ks-spacing-6) var(--ks-spacing-4);
    }

    .logs-toolbar {
        display: flex;
        flex-wrap: wrap;
        align-items: center;
        gap: var(--ks-spacing-2);
        position: sticky;
        top: 0;
        z-index: 10;
        margin: 0 var(--ks-spacing-6) var(--ks-spacing-3);
        padding: var(--ks-spacing-2) 0;
        background: var(--ks-bg-base);
    }

    .logs-toolbar__left {
        display: flex;
        flex-wrap: wrap;
        align-items: center;
        gap: var(--ks-spacing-2);
    }

    .logs-toolbar__actions {
        display: flex;
        align-items: center;
        margin-left: auto;
        gap: var(--ks-spacing-2);
    }

    .logs-toolbar {
        --ks-button-adjacent-margin: 0;
    }

    .log-panel {
        & > div.log-content {
            margin-bottom: 1rem;
            .navbar {
                border: 1px solid var(--ks-border-default);
            }

            .kel-empty {
                background-color: transparent;
            }
        }

        .logs-wrapper {
            margin-bottom: 1rem;
            border-radius: var(--kel-border-radius-round);
            overflow: hidden;
            padding: 1rem;
            margin: 0 var(--ks-spacing-6);
            padding-top: .5rem;
            background-color: var(--ks-bg-surface);
            border: 1px solid var(--ks-border-default);

            html.dark & {
                background-color: var(--ks-bg-sidebar);
            }

            & > * + * {
                border-top: 1px solid var(--ks-border-default);
            }

            .log-row {
                display: flex;
                align-items: flex-start;
                gap: var(--ks-spacing-2);

                &.log-row--selected {
                    background-color: var(--ks-bg-active);
                }

                & .log-row__checkbox {
                    flex: 0 0 auto;
                    padding-top: var(--ks-spacing-2);
                }

                & .log-row__content {
                    flex: 1 1 auto;
                    min-width: 0;
                }
            }
        }

        .logs-bulk-actions {
            margin-bottom: var(--ks-spacing-3);
        }
    }
</style>

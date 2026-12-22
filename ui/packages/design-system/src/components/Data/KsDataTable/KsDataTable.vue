<template>
    <template v-if="$slots.empty && hasEmpty && showEmpty">
        <slot name="empty" />
    </template>

    <div ref="wrapper" class="ks-data-table-wrapper" :class="{'no-pagination-gutter': noPaginationGutter, 'no-gutter': noGutter, 'ks-data-table-wrapper--cards': mobileColumns}" v-else>
        <nav v-if="hasNavBar" class="ks-data-table-navbar">
            <slot name="navbar" />
        </nav>

        <div class="ks-data-table-body" :class="{'ks-data-table-body--fit': fitHeight}" :aria-busy="isLoading" v-ks-loading="showMask">
            <div v-if="$slots.top" class="ks-data-table-top">
                <slot name="top" />
            </div>

            <div v-if="hasTableSlot" :inert="isLoading || undefined" class="ks-data-table-content ks-data-table-content--slot" :class="{'no-selection-gutter': !hasSelectionColumn && !noFirstColumnGutter}">
                <slot name="table" />
            </div>

            <div data-test="ks-data-table-is-shift-pressed" v-else ref="container" :inert="isLoading || undefined" class="ks-data-table-content" :class="{'no-selection-gutter': !hasSelectionColumn && !noFirstColumnGutter, 'ks-data-table-content--cards': mobileColumns, 'ks-data-table-content--leading': mobileColumns?.leading}" @click.capture="(e: MouseEvent) => isShiftPressed = e.shiftKey">
                <div v-if="hasSelection && data && data.length && hasBulkActions" class="bulk-select-header">
                    <KsBulkSelect
                        :selectAll="queryBulkAction"
                        :selectionCount="mappedSelection.length"
                        :total="selectableTotal"
                        @toggle-all="toggleAllSelection"
                        @unselect="toggleAllUnselected"
                    >
                        <slot name="bulk-actions" />
                    </KsBulkSelect>
                </div>
                <div v-else-if="hasSelection && data && data.length" class="bulk-select-header">
                    <slot name="select-actions" />
                </div>

                <KsSkeleton v-if="isLoading && !data.length" class="table-skeleton" :rows="3" />
                <KsTable
                    ref="tableRef"
                    :class="{'pending-table': isLoading && !data.length}"
                    v-bind="$attrs"
                    :tableLayout="tableLayout"
                    :data
                    :rowKey
                    :expandRowKeys="composedExpandRowKeys"
                    :rowClassName="composedRowClassName"
                    :cellStyle="composedCellStyle"
                    :emptyText="noDataText"
                    @selection-change="selectionChanged"
                    @select="onSelect"
                    @sort-change="onSortChange"
                    @row-click="(row, column, event) => emit('row-click', row, column, event)"
                    @row-dblclick="(row, column, event) => emit('row-dblclick', row, column, event)"
                >
                    <KsTableColumn v-if="selectable && showSelection" type="selection" reserveSelection :selectable="rowSelectable" />
                    <slot />
                    <template #empty>
                        <slot v-if="loadError" name="error" :error="loadError" :retry="reload">
                            <div class="load-error">
                                <AlertCircleOutlineIcon class="load-error-icon" />
                                <strong>{{ $t("ks_data_table.load_failed") }}</strong>
                                <KsButton data-test="ks-data-table-reload" size="small" @click="reload">{{ $t("ks_data_table.retry") }}</KsButton>
                            </div>
                        </slot>
                        <KsNoData v-else-if="showEmpty" :title="noDataText" :description="noDataDescription" />
                        <span v-else aria-hidden="true" />
                    </template>
                </KsTable>
            </div>

            <KsPagination
                data-test="ks-data-table-pagination"
                v-if="showPagination"
                :inert="isLoading || undefined"
                :currentPage="currentPageValue"
                :pageSize="currentSizeValue"
                :total
                layout="sizes, prev, pager, next, total"
                size="small"
                :pageSizes="pageSizeOptions"
                @current-change="onPageChange"
                @size-change="onSizeChange"
                class="pagination"
            />
        </div>
    </div>
</template>

<script lang="ts">
    import type {TableColumnCtx} from "element-plus"

    export interface SortItem {
        column: TableColumnCtx
        prop: string | null
        order: string | null
    }

    /** `T` is the row type and `M` the mapped selection type, matching the component's own generics. */
    export type KsDataTableInstance<T = unknown, M = T> = {
        isLoading: boolean
        isReady: boolean
        reload: () => Promise<void>
        resetAndReload: () => void
        setSelection: (selection: T[]) => void
        clearSelection: () => void
        toggleAllUnselected: () => void
        toggleRowExpansion: (row: T, expand?: boolean) => void
        waitTableRender: () => Promise<void>
        getSelectionRows: () => T[]
        toggleAllSelection: () => void
        queryBulkAction: boolean
        selection: M[]
    }
</script>

<script setup lang="ts" generic="T extends object, M = T">
    import type {TableProps} from "element-plus"
    import type {NativeAttributes} from "../../../utils/nativeAttributes"
    import {ref, computed, provide, useAttrs, useSlots, onMounted, onUnmounted, onUpdated, nextTick, watch, type HTMLAttributes, type Ref} from "vue"

    import {vKsLoading} from "../../Feedback/KsLoading"
    import KsTable from "../KsTable/KsTable.vue"
    import KsTableColumn from "../KsTable/KsTableColumn.vue"
    import KsPagination from "../KsPagination.vue"
    import KsBulkSelect from "./KsBulkSelect.vue"
    import {MOBILE_COLUMNS_KEY, mobileColumnOrder, type KsDataTableMobileColumns} from "./mobileColumns"
    import KsSkeleton from "../KsSkeleton.vue"
    import KsNoData from "../KsNoData.vue"
    import KsButton from "../../Basic/KsButton/KsButton.vue"
    import AlertCircleOutlineIcon from "vue-material-design-icons/AlertCircleOutline.vue"

    defineOptions({name: "KsDataTable", inheritAttrs: false})

    const DEFAULT_PAGE_SIZE = 25
    const MAX_PAGE_SIZE = 1000
    const MAX_PAGE = 1_000_000

    type KsDataTableProps = {
        data?: T[]
        total?: number
        currentPage?: number
        pageSize?: number
        loading?: boolean
        selectable?: boolean
        rowSelectable?: (row: T, index: number) => boolean
        showSelection?: boolean
        rowKey?: string | ((row: T) => string)
        noDataText?: string
        noDataDescription?: string
        pageSizeOptions?: number[]
        loadData?: (params: {page: number; size: number; sort?: string}) => void | Promise<void>
        sortKeyMapper?: (key: string) => string
        selectionMapper?: (element: T) => M
        forceExpandedRowKeys?: string[]
        /** Rows for which this returns false keep no expand arrow. */
        expandableRow?: (row: T) => boolean
        noPaginationGutter?: boolean
        noGutter?: boolean
        noFirstColumnGutter?: boolean
        tableLayout?: "fixed" | "auto"
        fitHeight?: boolean
        mobileColumns?: KsDataTableMobileColumns
    }

    const props = withDefaults(defineProps<KsDataTableProps & /* @vue-ignore */ Omit<NativeAttributes<TableProps<T> & {flushExpand?: boolean} & HTMLAttributes>, keyof KsDataTableProps | "emptyText">>(), {
        data: () => [],
        total: 0,
        currentPage: 1,
        pageSize: 25,
        loading: false,
        selectable: false,
        rowSelectable: undefined,
        showSelection: true,
        rowKey: "id",
        noDataText: undefined,
        noDataDescription: undefined,
        pageSizeOptions: () => [10, 25, 50, 100],
        loadData: undefined,
        sortKeyMapper: undefined,
        selectionMapper: undefined,
        forceExpandedRowKeys: () => [],
        expandableRow: undefined,
        noPaginationGutter: false,
        noGutter: false,
        noFirstColumnGutter: false,
        tableLayout: "auto",
        fitHeight: false,
        mobileColumns: undefined,
    })


    const emit = defineEmits<{
        "page-changed": [payload: {page: number; size: number; replace?: boolean}]
        "update:currentPage": [page: number]
        "update:pageSize": [size: number]
        "sort-change": [sort: SortItem]
        "selection-change": [selection: T[]]
        "row-click": [row: T, column: TableColumnCtx | null, event: Event]
        "row-dblclick": [row: T, column: TableColumnCtx | null, event: Event]
        "ready": []
        "loaded": []
        "load-error": [error: unknown]
    }>()

    defineSlots<{
        default?(): unknown
        navbar?(): unknown
        top?(): unknown
        table?(): unknown
        empty?(): unknown
        error?(props: {error: unknown; retry: () => void}): unknown
        "bulk-actions"?(): unknown
        "select-actions"?(): unknown
    }>()

    provide(MOBILE_COLUMNS_KEY, computed(() => props.mobileColumns))

    const slots = useSlots()
    const attrs = useAttrs()
    const hasNavBar = computed(() => !!slots["navbar"])
    const hasSelectionColumn = computed(() => props.selectable && props.showSelection)
    const hasTableSlot = computed(() => !!slots["table"])
    const hasBulkActions = computed(() => !!slots["bulk-actions"])
    const hasEmpty = computed(() => !!slots["empty"])

    const composedExpandRowKeys = computed<string[] | undefined>(() => {
        const forced = props.forceExpandedRowKeys ?? []
        const userKeys = (attrs.expandRowKeys ?? attrs["expand-row-keys"]) as string[] | undefined ?? []
        if (!forced.length && !userKeys.length) return undefined
        return Array.from(new Set([...userKeys, ...forced]))
    })

    type CellStyle = TableProps["cellStyle"]
    type CellStyleArg = Parameters<Extract<NonNullable<CellStyle>, (...args: never[]) => unknown>>[0]

    const composedCellStyle = computed((): CellStyle => {
        const userStyle = (attrs.cellStyle ?? attrs["cell-style"]) as CellStyle
        const columns = props.mobileColumns
        if (!columns) return userStyle
        return (arg: CellStyleArg) => {
            const order = mobileColumnOrder(columns, arg.column.property ?? arg.column.columnKey)
            const own = typeof userStyle === "function" ? userStyle(arg) : userStyle
            return order === undefined ? (own ?? {}) : {...own, "--ks-mobile-order": order}
        }
    })

    const getRowKey = (row: T): unknown => {
        if (typeof props.rowKey === "function") {
            return props.rowKey(row)
        }
        if (typeof props.rowKey === "string" && typeof row === "object" && row !== null && props.rowKey in row) {
            return (row as Record<string, unknown>)[props.rowKey]
        }
        return undefined
    }

    const composedRowClassName = computed(() => {
        const forced = new Set(props.forceExpandedRowKeys ?? [])
        const userClass = (attrs.rowClassName ?? attrs["row-class-name"]) as string | ((data: {row: T; rowIndex: number}) => string) | undefined

        if (!forced.size && !userClass && !props.expandableRow) return undefined

        return (arg: {row: T; rowIndex: number}) => {
            const base = typeof userClass === "function" ? userClass(arg) : (userClass ?? "")
            const isForced = forced.size > 0 && forced.has(String(getRowKey(arg.row)))
            const isLocked = props.expandableRow !== undefined && !props.expandableRow(arg.row)
            return [base, isForced ? "ks-row-force-expanded" : "", isLocked ? "ks-row-not-expandable" : ""].filter(Boolean).join(" ")
        }
    })

    const isLoading = ref(props.loading || Boolean(props.loadData))
    const showMask = ref(false)
    const maskDelayMs = 300
    watch(isLoading, (loading, _, onCleanup) => {
        if (!loading) {
            showMask.value = false
            return
        }
        const timer = setTimeout(() => { showMask.value = true }, maskDelayMs)
        onCleanup(() => clearTimeout(timer))
    }, {immediate: true})
    const loadError = ref<unknown>()
    const isReady = ref(false)

    const normalizePage = (value: number | undefined): number => {
        const page = Math.floor(Number(value))
        if (!Number.isFinite(page) || page < 1) return 1
        return Math.min(page, MAX_PAGE)
    }
    const normalizeSize = (value: number | undefined): number => {
        const size = Math.floor(Number(value))
        if (!Number.isFinite(size) || size < 1) return DEFAULT_PAGE_SIZE
        return Math.min(size, MAX_PAGE_SIZE)
    }
    const currentPageValue = computed(() => normalizePage(props.currentPage))
    const currentSizeValue = computed(() => normalizeSize(props.pageSize))
    const internalSort = ref<string>()

    interface KsTableHandle {
        toggleRowSelection: (row: T, selected?: boolean) => void
        clearSelection: () => void
        toggleAllSelection: () => void
        getSelectionRows: () => T[]
        toggleRowExpansion: (row: T, expanded?: boolean) => void
        setScrollTop: (top: number) => void
        sort: (prop: string, order: string) => void
        $el?: HTMLElement
    }
    const tableRef = ref<KsTableHandle>()
    const container = ref<HTMLElement | null>(null)
    const wrapper = ref<HTMLElement | null>(null)
    const hasSelection = ref(false)
    const lastCheckedIndex = ref<number | null>(null)
    const isShiftPressed = ref(false)
    const queryBulkAction = ref(false)
    const mappedSelection = ref([]) as Ref<M[]>

    const pageSelectableCount = computed(() => {
        if (!props.rowSelectable) {
            return props.data?.length ?? 0
        }
        return (props.data ?? []).filter((row, index) => props.rowSelectable!(row, index)).length
    })

    /** With a rowSelectable filter, "select all" only reaches the selectable rows of the current page. */
    const selectableTotal = computed(
        () => props.rowSelectable
            ? pageSelectableCount.value
            : props.total,
    )

    const selectionChanged = (rawSelection: T[]) => {
        hasSelection.value = rawSelection.length > 0

        const mapper = props.selectionMapper ?? ((e: T) => e as never)
        mappedSelection.value = rawSelection.map(mapper)

        if (queryBulkAction.value && props.data && rawSelection.length < pageSelectableCount.value) {
            queryBulkAction.value = false
        }

        emit("selection-change", rawSelection)
    }

    const onSelect = async (selection: T[], row: T) => {
        const data = props.data ?? []
        const currentIndex = data.indexOf(row)
        const targetKey = getRowKey(row)

        const isChecked = selection.some(s => getRowKey(s) === targetKey)

        if (currentIndex >= 0 && isShiftPressed.value && lastCheckedIndex.value !== null) {
            const start = Math.min(lastCheckedIndex.value, currentIndex)
            const end = Math.max(lastCheckedIndex.value, currentIndex)
            for (let i = start; i <= end; i++) {
                const pageRow = data[i]
                if (pageRow !== undefined) tableRef.value?.toggleRowSelection(pageRow, isChecked)
            }
            await nextTick()
            const finalSelection = tableRef.value?.getSelectionRows() ?? []
            selectionChanged(finalSelection)
            window.getSelection()?.removeAllRanges()
        }

        lastCheckedIndex.value = currentIndex
    }

    const clearSelection = () => {
        tableRef.value?.clearSelection()
        hasSelection.value = false
        lastCheckedIndex.value = null
        mappedSelection.value = []
    }

    const toggleAllUnselected = () => {
        clearSelection()
        queryBulkAction.value = false
    }

    const setSelection = (selection: T[]) => {
        tableRef.value?.clearSelection()
        if (Array.isArray(selection)) {
            selection.forEach(sel => {
                const targetKey = getRowKey(sel)
                const row = props.data?.find(r => getRowKey(r) === targetKey)
                if (row) tableRef.value?.toggleRowSelection(row, true)
            })
        }
        selectionChanged(selection)
    }

    const toggleRowExpansion = (row: T, expand?: boolean) => {
        tableRef.value?.toggleRowExpansion(row, expand)
    }

    const getSelectionRows = () => tableRef.value?.getSelectionRows() ?? []

    const toggleAllSelection = () => {
        const current = getSelectionRows()
        if (current.length < pageSelectableCount.value) {
            tableRef.value?.toggleAllSelection()
        }
        queryBulkAction.value = true
    }

    const waitTableRender = () => nextTick()

    const computeHeaderSize = () => {
        if (!tableRef.value?.$el || !container.value) return
        const tableElement = tableRef.value.$el as HTMLElement
        container.value.style.setProperty("--table-header-width", `${tableElement.clientWidth}px`)
        const thead = tableElement.querySelector("thead")
        if (thead) {
            container.value.style.setProperty("--table-header-height", `${thead.clientHeight}px`)
        }
    }

    let latestLoad = 0
    const callLoad = async () => {
        if (!props.loadData) return
        const load = ++latestLoad
        isLoading.value = true
        loadError.value = undefined
        try {
            await props.loadData({
                page: currentPageValue.value,
                size: currentSizeValue.value,
                sort: internalSort.value,
            })
        } catch (error) {
            if (load !== latestLoad) return
            loadError.value = error ?? new Error("loadData failed")
            emit("load-error", error)
        }
        if (load !== latestLoad) return
        isLoading.value = false
        if (!isReady.value) {
            isReady.value = true
            emit("ready")
        }
        await nextTick()
        if (load !== latestLoad) return
        if (!loadError.value) recoverPage()
        emit("loaded")
    }

    /** H2 and Postgres answer a page past the end with no total, so an empty page steps back once, then reads the total from page 1. */
    let pageRecovery: "stepped" | "seeking" | undefined

    const recoverPage = () => {
        const page = currentPageValue.value
        const lastPage = Math.ceil(props.total / currentSizeValue.value)
        const recovery = pageRecovery
        pageRecovery = undefined
        let target: number | undefined
        if (props.data.length > 0 || page === 1) {
            if (recovery === "seeking" && lastPage > page) target = lastPage
        } else if (lastPage > 0) {
            if (lastPage < page) target = lastPage
        } else {
            target = recovery === "stepped" ? 1 : page - 1
            pageRecovery = recovery === "stepped" ? "seeking" : "stepped"
        }
        if (target === undefined) return
        emit("update:currentPage", target)
        emit("page-changed", {page: target, size: currentSizeValue.value, replace: true})
    }

    /** Coalesces same-tick load triggers into one post-flush load, never with a stale page size. */
    const loadRequest = ref(0)
    const requestLoad = () => { loadRequest.value++ }

    const showEmpty = computed(() => props.data.length === 0 && !isLoading.value && !loadError.value)

    const showPagination = computed(() => {
        if (!props.total || props.total <= 0) return false
        const minSize = props.pageSizeOptions.length ? Math.min(...props.pageSizeOptions) : DEFAULT_PAGE_SIZE
        return props.total > minSize
    })

    const reload = () => callLoad()

    const resetAndReload = () => {
        if (currentPageValue.value !== 1) {
            emit("update:currentPage", 1)
            emit("page-changed", {page: 1, size: currentSizeValue.value})
        } else {
            requestLoad()
        }
    }

    onMounted(() => {
        window.addEventListener("resize", computeHeaderSize)
        callLoad()
    })
    onUnmounted(() => window.removeEventListener("resize", computeHeaderSize))
    onUpdated(() => computeHeaderSize())

    watch(() => props.data, () => {
        if (!props.data || props.data.length === 0) {
            hasSelection.value = false
            tableRef.value?.clearSelection()
            lastCheckedIndex.value = null
        } else {
            const currentSelection = tableRef.value?.getSelectionRows() ?? []
            const validSelection = currentSelection.filter((sel) => {
                const targetKey = getRowKey(sel)
                return (props.data ?? []).some(r => getRowKey(r) === targetKey)
            })
            if (validSelection.length !== currentSelection.length) {
                tableRef.value?.clearSelection()
                for (const row of validSelection) {
                    tableRef.value?.toggleRowSelection(row, true)
                }
                hasSelection.value = validSelection.length > 0
                lastCheckedIndex.value = null
                selectionChanged(validSelection)
            } else if (tableRef.value) {
                selectionChanged(currentSelection)
            }
        }
    }, {immediate: true})

    watch(() => props.loading, (val) => { isLoading.value = val })

    watch([currentPageValue, currentSizeValue, loadRequest], () => callLoad(), {flush: "post"})

    const scrollingAncestor = computed(() => {
        for (let ancestor = wrapper.value?.parentElement; ancestor; ancestor = ancestor.parentElement) {
            if (/auto|scroll/.test(getComputedStyle(ancestor).overflowY)) return ancestor
        }
        return undefined
    })

    const scrollBackToTop = () => {
        tableRef.value?.setScrollTop(0)

        if (!wrapper.value) return
        const visibleTop = scrollingAncestor.value?.getBoundingClientRect().top ?? 0
        if (wrapper.value.getBoundingClientRect().top < visibleTop) wrapper.value.scrollIntoView({block: "start"})
    }

    const onPageChange = (page: number) => {
        scrollBackToTop()
        emit("update:currentPage", page)
        emit("page-changed", {page, size: currentSizeValue.value})
    }

    const onSizeChange = (size: number) => {
        scrollBackToTop()
        emit("update:currentPage", 1)
        emit("update:pageSize", size)
        emit("page-changed", {page: 1, size})
    }

    let lastSort: {prop?: string; order?: string} | undefined
    let restoringSort = false

    /** Element Plus clears the sort when the active caret is clicked again, even on a column whose sortOrders leave out null, so that sort is put back. */
    const onSortChange = (sort: SortItem) => {
        if (restoringSort) {
            restoringSort = false
            return
        }
        const previous = lastSort ?? (attrs.defaultSort as {prop?: string; order?: string} | undefined)
        if (!sort.order && sort.prop && previous && previous.prop === sort.prop && previous.order && !sort.column?.sortOrders?.includes(null)) {
            restoringSort = true
            tableRef.value?.sort(sort.prop, previous.order)
            return
        }
        if (sort.prop && sort.order) {
            lastSort = {prop: sort.prop, order: sort.order}
            const key = props.sortKeyMapper?.(sort.prop) ?? sort.prop
            internalSort.value = `${key}:${sort.order === "descending" ? "desc" : "asc"}`
        } else {
            internalSort.value = undefined
        }
        emit("sort-change", sort)
        requestLoad()
    }

    defineExpose({
        isLoading,
        isReady,
        reload,
        resetAndReload,
        setSelection,
        clearSelection,
        toggleAllUnselected,
        toggleRowExpansion,
        waitTableRender,
        getSelectionRows,
        toggleAllSelection,
        queryBulkAction,
        selection: mappedSelection,
    })
</script>

<style>
    /* Registered rather than declared on the wrapper: a plain declaration there would shadow a value */
    /* an ancestor sets, which is the opposite of the override hook this is meant to be. */

    @property --ks-data-table-navbar-padding-block-start {
        syntax: "<length>";
        inherits: true;
        initial-value: 0;
    }

    .load-error {
        display: flex;
        flex-direction: column;
        align-items: center;
        line-height: 1.4;
        gap: var(--ks-spacing-2);
        text-align: center;

        & strong {
            color: var(--ks-text-primary);
            font-size: var(--ks-font-size-md);
            font-weight: var(--ks-font-weight-bold);
        }
    }

    .load-error-icon {
        height: 24px;
        width: 24px;
        color: var(--ks-icon-error);
    }

    .ks-data-table-wrapper {
        --ks-data-table-gutter: 2rem;
        height: 100%;
        display: flex;
        flex-direction: column;

        & > .ks-data-table-navbar,
        & .ks-data-table-top {
            padding-inline: var(--ks-data-table-gutter);
        }

        & > .ks-data-table-navbar {
            padding-block-start: var(--ks-data-table-navbar-padding-block-start);
        }

        & .kel-pagination {
            display: flex;
            flex-wrap: var(--ks-data-table-pagination-wrap, nowrap);
            row-gap: var(--ks-spacing-2);
            padding-inline: var(--ks-data-table-gutter);

            & .kel-pagination__sizes {
                display: flex;
                flex: 1;
            }
        }

        &.no-pagination-gutter .kel-pagination {
            padding-inline: 0;
        }

        &.no-gutter {
            & > .ks-data-table-navbar,
            & .ks-data-table-top,
            & .kel-pagination {
                padding-inline: 0;
            }
        }

        & .kel-checkbox__inner {
            width: 16px;
            height: 16px;
            border-radius: 4.8px;
            background: transparent;
            border: 0.8px solid var(--ks-border-strong);
        }

        & .kel-scrollbar__view {
            height: 100%;
        }
    }

    .ks-data-table-body {
        flex: 1;
        display: flex;
        flex-direction: column;
    }

    .ks-data-table-body--fit {
        min-height: 0;

        & .ks-data-table-content {
            flex: 1 1 0;
            min-height: 0;
            overflow: hidden;
        }

        & .ks-data-table-content--slot {
            overflow: auto;
        }

        & .kel-pagination {
            margin-top: auto;
        }
    }

    .table-skeleton {
        position: absolute;
        inset: 0;
        padding: var(--ks-spacing-4);
        overflow: hidden;
    }

    .pending-table {
        visibility: hidden;
    }

    .ks-data-table-content {
        position: relative;
        height: 100%;
        border-block: var(--ks-data-table-content-border, none);
        padding-block: var(--ks-data-table-content-padding-block, 0);

        &.no-selection-gutter:not(.ks-data-table-content--cards) {
            & .kel-table th.kel-table__cell:first-child > .cell,
            & .kel-table td.kel-table__cell:first-child > .cell {
                padding-left: var(--ks-spacing-5);
            }
        }

        @media (min-width: 768px) {
            &.no-selection-gutter.ks-data-table-content--cards {
                & .kel-table th.kel-table__cell:first-child > .cell,
                & .kel-table td.kel-table__cell:first-child > .cell {
                    padding-left: var(--ks-spacing-5);
                }
            }
        }

        & .bulk-select-header {
            z-index: 1;
            position: absolute;
            height: calc(var(--table-header-height) - 1px);
            width: calc(var(--table-header-width) - 1px);
            background-color: var(--ks-bg-overlay);
            border-radius: 0;
            overflow-x: auto;

            & ~ .kel-table {
                z-index: 0;
            }
        }

        & .kel-table__empty-text {
            @media (max-width: 500px) {
                overflow: hidden;
                text-overflow: ellipsis;
                white-space: nowrap;
            }
        }

        /* element-plus sizes the empty-block to 100% of its scroll view, on top of the header row's own */
        /* height, overflowing the view by the header's height whenever an ancestor constrains it (e.g. any */
        /* empty-state layout). Subtract the header height we already track for the bulk-select overlay above. */

        & .kel-table__empty-block {
            height: calc(100% - var(--table-header-height, 0px)) !important;
        }

        & .kel-table tr.ks-row-force-expanded .kel-table__expand-icon {
            visibility: hidden;
            pointer-events: none;
        }

        & .kel-table tr.ks-row-not-expandable .kel-table__expand-icon {
            pointer-events: none;

            & .kel-icon {
                display: none;
            }
        }
    }

    @media (max-width: 767px) {
        .ks-data-table-wrapper--cards {
            --ks-data-table-gutter: var(--ks-spacing-4);
        }

        .ks-data-table-content--leading {
            --ks-data-table-leading-offset: calc(var(--ks-data-table-leading-width) + var(--ks-spacing-2));
        }

        .ks-data-table-content--cards {
            --ks-data-table-leading-width: 0.625rem;

            & .kel-table {
                --kel-table-bg-color: transparent;
                --kel-table-tr-bg-color: transparent;
            }

            & .kel-table__header-wrapper,
            & .kel-table__body colgroup,
            & .kel-table__body thead {
                display: none;
            }

            & .kel-scrollbar__view {
                max-width: 100%;
            }

            & .kel-table__body,
            & .kel-table__body tbody {
                display: block;
                max-width: 100%;
            }

            & .kel-table__row {
                display: flex;
                flex-wrap: wrap;
                align-items: center;
                column-gap: var(--ks-spacing-2);
                margin: 0 var(--ks-data-table-gutter) var(--ks-spacing-2);
                padding: var(--ks-spacing-3);
                background: var(--ks-bg-surface);
                border: 1px solid var(--ks-border-default);
                border-radius: var(--ks-radius-base);
                /* A hovered row tints each of its cells, which on a card draws separate blocks inside it. */
                --ks-table-row-hover-bg: transparent;

                &::after {
                    content: "";
                    order: 4;
                    flex-basis: 100%;
                    height: 0;
                }
            }

            & .kel-table__cell {
                min-width: 0;
                padding: 0;
                border: 0;
                background: transparent;

                & > .cell {
                    padding: 0;
                    line-height: var(--ks-line-height-base);
                    word-break: normal;
                    overflow-wrap: anywhere;
                }
            }

            & .ks-mobile-hidden {
                display: none;
            }

            & .ks-mobile-leading {
                order: 1;
                flex: none;
                width: var(--ks-data-table-leading-width);
            }

            & .ks-mobile-title {
                order: 2;
                flex: 1 1 0;
                color: var(--ks-text-primary);

                & > .cell,
                & .ks-entity-link {
                    font-weight: var(--ks-font-weight-bold);
                }
            }

            & .ks-mobile-actions {
                order: 3;
            }

            & .ks-mobile-title-aside {
                order: 3;
                color: var(--ks-text-secondary);
                font-size: var(--ks-font-size-sm);
            }

            & .ks-mobile-meta,
            & .ks-mobile-meta-aside {
                margin-top: var(--ks-spacing-1);
                color: var(--ks-text-secondary);
                font-size: var(--ks-font-size-sm);
            }

            & .ks-mobile-meta {
                order: calc(10 + var(--ks-mobile-order, 0));
            }

            & .ks-mobile-meta-first {
                margin-inline-start: var(--ks-data-table-leading-offset, 0);
            }

            & .ks-mobile-meta:not(.ks-mobile-meta-first) > .cell::before {
                content: "·";
                margin-inline-end: var(--ks-spacing-2);
            }

            & .ks-mobile-meta-aside {
                order: 20;
                margin-left: auto;
            }

            & .kel-table__cell .ks-entity-link {
                padding: 0;
                background: transparent;
                color: inherit;
                font-weight: inherit;

                & .ks-entity-link__icon {
                    display: none;
                }
            }
        }
    }
</style>

<style scoped>
    .ks-data-table-wrapper :deep(.pagination) {
        margin-block: var(--ks-spacing-4) var(--ks-data-table-pagination-margin-bottom, var(--ks-spacing-4));
    }
</style>


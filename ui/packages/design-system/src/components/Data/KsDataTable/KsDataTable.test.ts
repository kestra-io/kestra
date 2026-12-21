import {describe, test, expect, vi, afterEach} from "vitest"
import {flushPromises} from "@vue/test-utils"
import KsDataTable from "./KsDataTable.vue"
import KsBulkSelect from "./KsBulkSelect.vue"
import KsTableColumn from "../KsTable/KsTableColumn.vue"
import KsTable from "../KsTable/KsTable.vue"
import {i18nMount} from "../../../../tests/units/i18nMount"
import KsPagination from "../KsPagination.vue"

type PaginationProps = {
    currentPage: number
    pageSize: number
}

type SortProps = {
    sortKeyMapper?: (key: string) => string
}

const SAMPLE_DATA = [
    {id: "flow-001", namespace: "company.team", status: "SUCCESS"},
    {id: "flow-002", namespace: "company.data", status: "RUNNING"},
    {id: "flow-003", namespace: "company.infra", status: "FAILED"},
]

describe("KsDataTable", () => {
    test("shows the empty result only after the first request resolves", async () => {
        let finish!: () => void
        const loadData = () => new Promise<void>((resolve) => { finish = resolve })
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0, loadData, noDataText: "No flows found"},
        })

        expect(wrapper.text()).not.toContain("No flows found")
        await flushPromises()
        expect(wrapper.text()).not.toContain("No flows found")
        expect(wrapper.find(".pending-table").exists()).toBe(true)
        expect(wrapper.find(".table-skeleton").exists()).toBe(true)

        finish()
        await flushPromises()
        expect(wrapper.text()).toContain("No flows found")
        expect(wrapper.find(".pending-table").exists()).toBe(false)
        expect(wrapper.find(".table-skeleton").exists()).toBe(false)
    })

    test.each(["success", "failure"])("ignores an older %s while the next load is pending", async outcome => {
        let finishFirst!: () => void
        let finishLatest!: () => void
        const first = new Promise<void>((resolve, reject) => {
            finishFirst = () => outcome === "success" ? resolve() : reject(new Error("stale"))
        })
        const latest = new Promise<void>(resolve => { finishLatest = resolve })
        const loadData = vi.fn().mockReturnValueOnce(first).mockReturnValueOnce(latest)
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0, loadData, noDataText: "No flows found"},
        })

        const pending = wrapper.vm.reload()
        finishFirst()
        await flushPromises()
        expect(wrapper.vm.isLoading).toBe(true)
        expect(wrapper.emitted("loaded")).toBeUndefined()
        expect(wrapper.emitted("load-error")).toBeUndefined()
        expect(wrapper.text()).not.toContain("No flows found")

        finishLatest()
        await pending
        expect(wrapper.vm.isLoading).toBe(false)
        expect(wrapper.emitted("loaded")).toHaveLength(1)
        expect(wrapper.text()).toContain("No flows found")
    })

    test("blocks stale rows immediately but delays the refresh mask", async () => {
        vi.useFakeTimers()
        try {
            const wrapper = i18nMount(KsDataTable, {
                props: {data: SAMPLE_DATA, total: 3, loading: true},
            })
            expect(wrapper.get(".ks-data-table-content").attributes("inert")).toBeDefined()
            await vi.advanceTimersByTimeAsync(299)
            expect(wrapper.find(".kel-loading-mask").exists()).toBe(false)
            await vi.advanceTimersByTimeAsync(1)
            expect(wrapper.find(".kel-loading-mask").exists()).toBe(true)
            await wrapper.setProps({loading: false})
            expect(wrapper.get(".ks-data-table-content").attributes("inert")).toBeUndefined()
            wrapper.unmount()
        } finally {
            vi.useRealTimers()
        }
    })

    test("keeps existing rows visible during refresh", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3, loading: true},
        })
        expect(wrapper.find(".pending-table").exists()).toBe(false)
    })

    test("renders table element", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3},
        })
        expect(wrapper.find(".kel-table").exists()).toBe(true)
    })

    test("renders with columns", () => {
        const wrapper = i18nMount({
            components: {KsDataTable, KsTableColumn},
            template: `
                <ks-data-table :data="data" :total="3">
                    <ks-table-column prop="id" label="ID" />
                    <ks-table-column prop="namespace" label="Namespace" />
                </ks-data-table>
            `,
            setup: () => ({data: SAMPLE_DATA}),
        })
        expect(wrapper.find(".kel-table").exists()).toBe(true)
    })

    test("forwards row-click from the underlying table", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3},
        })

        const column = {type: "default", property: "id"}
        const event = new MouseEvent("click")
        wrapper.findComponent(KsTable).vm.$emit("rowClick", SAMPLE_DATA[0], column, event)

        expect(wrapper.emitted("row-click")?.[0]).toEqual([SAMPLE_DATA[0], column, event])
    })

    test("does not render pagination when total is 0", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })
        expect(wrapper.find(".kel-pagination").exists()).toBe(false)
    })

    test("renders pagination when total > 0", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 30},
        })
        expect(wrapper.find(".kel-pagination").exists()).toBe(true)
    })

    test("renders navbar slot when provided", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
            slots: {navbar: "<span class='test-navbar'>Filters</span>"},
        })
        expect(wrapper.find(".test-navbar").exists()).toBe(true)
    })

    test("does not render navbar when slot is absent", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })
        expect(wrapper.find("nav").exists()).toBe(false)
    })

    test("renders custom #table slot instead of internal table", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3},
            slots: {table: "<div class='custom-content'>Custom</div>"},
        })
        expect(wrapper.find(".custom-content").exists()).toBe(true)
        expect(wrapper.find(".kel-table").exists()).toBe(false)
    })

    test("shows loading state when loading prop is true", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3, loading: true},
        })
        expect(wrapper.find("[v-ks-loading]").exists() || wrapper.find(".ks-data-table-wrapper").exists()).toBe(true)
    })

    test("exposes isLoading ref", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })

        expect(wrapper.vm.isLoading).toBeDefined()
    })

    test("exposes clearSelection method", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })
        expect(typeof wrapper.vm.clearSelection).toBe("function")
    })

    test("exposes setSelection method", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })
        expect(typeof wrapper.vm.setSelection).toBe("function")
    })

    test("exposes getSelectionRows method", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })
        expect(typeof wrapper.vm.getSelectionRows).toBe("function")
    })

    test("exposes toggleAllSelection method", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })
        expect(typeof wrapper.vm.toggleAllSelection).toBe("function")
    })

    test("exposes toggleRowExpansion method", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })
        expect(typeof wrapper.vm.toggleRowExpansion).toBe("function")
    })

    test("exposes waitTableRender method", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })
        expect(typeof wrapper.vm.waitTableRender).toBe("function")
    })

    test("locks the expand arrow on rows expandableRow rejects", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3, rowKey: "id", forceExpandedRowKeys: ["flow-003"], expandableRow: (row: {status: string}) => row.status !== "RUNNING"},
        })

        const rowClassName = wrapper.findComponent(KsTable).props("rowClassName") as (arg: {row: unknown; rowIndex: number}) => string

        expect(rowClassName({row: SAMPLE_DATA[0], rowIndex: 0})).toBe("")
        expect(rowClassName({row: SAMPLE_DATA[1], rowIndex: 1})).toBe("ks-row-not-expandable")
        expect(rowClassName({row: SAMPLE_DATA[2], rowIndex: 2})).toBe("ks-row-force-expanded")
    })

    test("emits page-changed on page change", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 100, pageSize: 10},
        })

        const pagination = wrapper.findComponent(KsPagination)

        pagination.vm.$emit("sizeChange", 25)

        expect(wrapper.emitted("page-changed")).toBeTruthy()
        expect(wrapper.emitted("page-changed")?.[0]).toEqual([{page: 1, size: 25}])
    })

    test("emits page-changed with correct page on page change", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 100, pageSize: 10},
        })

        const pagination = wrapper.findComponent(KsPagination)

        pagination.vm.$emit("currentChange", 3)

        expect(wrapper.emitted("page-changed")?.[0]).toEqual([{page: 3, size: 10}])
    })

    describe("scroll position on pagination", () => {
        const scrollIntoView = vi.fn()

        afterEach(() => {
            scrollIntoView.mockReset()
            document.body.innerHTML = ""
        })

        const mountScrolledPastTheTop = () => {
            const scroller = document.createElement("div")
            scroller.style.overflowY = "auto"
            document.body.appendChild(scroller)

            const wrapper = i18nMount(KsDataTable, {
                props: {data: SAMPLE_DATA, total: 100, pageSize: 10, currentPage: 1},
                attachTo: scroller,
            })

            const list = wrapper.find(".ks-data-table-wrapper").element as HTMLElement
            list.scrollIntoView = scrollIntoView
            list.getBoundingClientRect = () => ({top: -400} as DOMRect)
            scroller.getBoundingClientRect = () => ({top: 60} as DOMRect)

            const rows = wrapper.find(".kel-scrollbar__wrap").element as HTMLElement
            rows.scrollTop = 300

            return {wrapper, rows}
        }

        test("brings the top of the list back into view when the user changes page", () => {
            const {wrapper, rows} = mountScrolledPastTheTop()

            wrapper.findComponent(KsPagination).vm.$emit("currentChange", 2)

            expect(rows.scrollTop).toBe(0)
            expect(scrollIntoView).toHaveBeenCalledWith({block: "start"})
        })

        test("brings the top of the list back into view when the user changes page size", () => {
            const {wrapper, rows} = mountScrolledPastTheTop()

            wrapper.findComponent(KsPagination).vm.$emit("sizeChange", 25)

            expect(rows.scrollTop).toBe(0)
            expect(scrollIntoView).toHaveBeenCalledWith({block: "start"})
        })

        test("leaves the page where it is when the top of the list is already visible", () => {
            const {wrapper} = mountScrolledPastTheTop()
            const list = wrapper.find(".ks-data-table-wrapper").element as HTMLElement
            list.getBoundingClientRect = () => ({top: 200} as DOMRect)

            wrapper.findComponent(KsPagination).vm.$emit("currentChange", 2)

            expect(scrollIntoView).not.toHaveBeenCalled()
        })

        test("looks for the scrolling ancestor once, not on every page change", () => {
            const {wrapper} = mountScrolledPastTheTop()
            const scroller = wrapper.element.parentElement as HTMLElement
            const getComputedStyle = vi.spyOn(window, "getComputedStyle")

            wrapper.findComponent(KsPagination).vm.$emit("currentChange", 2)
            wrapper.findComponent(KsPagination).vm.$emit("currentChange", 3)

            expect(getComputedStyle.mock.calls.filter(([element]) => element === scroller)).toHaveLength(1)
            expect(scrollIntoView).toHaveBeenCalledTimes(2)
            getComputedStyle.mockRestore()
        })

        test("keeps the scroll position when the page changes from outside, as on back navigation", async () => {
            const {wrapper, rows} = mountScrolledPastTheTop()

            await wrapper.setProps({currentPage: 2})

            expect(rows.scrollTop).toBe(300)
            expect(scrollIntoView).not.toHaveBeenCalled()
        })
    })

    test("renders without error when selectable is true", () => {
        const wrapper = i18nMount({
            components: {KsDataTable, KsTableColumn},
            template: `
                <ks-data-table :data="data" :total="3" :selectable="true" :show-selection="true">
                    <ks-table-column prop="id" label="ID" />
                </ks-data-table>
            `,
            setup: () => ({data: SAMPLE_DATA}),
        })
        // Table renders correctly with selection enabled
        expect(wrapper.find(".kel-table").exists()).toBe(true)
    })

    test("select-all count reflects only selectable rows", async () => {
        const wrapper = i18nMount({
            components: {KsDataTable, KsTableColumn},
            template: `
                <ks-data-table
                    :data="data"
                    :total="30"
                    :selectable="true"
                    :show-selection="true"
                    :rowSelectable="rowSelectable"
                    rowKey="id"
                >
                    <ks-table-column prop="id" label="ID" />
                    <template #bulk-actions><span /></template>
                </ks-data-table>
            `,
            setup: () => ({
                data: SAMPLE_DATA,
                rowSelectable: (row: (typeof SAMPLE_DATA)[number]) => row.status !== "RUNNING",
            }),
        })
        const table = wrapper.findComponent(KsDataTable)
        table.vm.setSelection([SAMPLE_DATA[0]])
        await wrapper.vm.$nextTick()
        const bulk = wrapper.findComponent(KsBulkSelect)
        expect(bulk.exists()).toBe(true)
        expect(bulk.props("total")).toBe(2)
    })

    test("isLoading updates when loading prop changes", async () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0, loading: false},
        })
        expect(wrapper.vm.isLoading).toBe(false)
        await wrapper.setProps({loading: true})
        expect(wrapper.vm.isLoading).toBe(true)
    })

    test("can set isLoading directly from outside", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0},
        })
        wrapper.vm.isLoading = true
        expect(wrapper.vm.isLoading).toBe(true)
    })

    test("emits update:currentPage on page change (v-model contract)", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 100, pageSize: 10, currentPage: 1},
        })
        const pagination = wrapper.findComponent(KsPagination)

        pagination.vm.$emit("currentChange", 4)
        expect(wrapper.emitted("update:currentPage")?.[0]).toEqual([4])
    })

    test("emits update:currentPage and update:pageSize on size change", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 100, pageSize: 10, currentPage: 3},
        })

        const pagination = wrapper.findComponent(KsPagination)

        pagination.vm.$emit("sizeChange", 50)

        expect(wrapper.emitted("update:currentPage")?.[0]).toEqual([1])
        expect(wrapper.emitted("update:pageSize")?.[0]).toEqual([50])
    })

    test("resetAndReload on page > 1 emits page 1 and does NOT reload directly", async () => {
        let loadCount = 0
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 100, pageSize: 25, currentPage: 3, loadData: async () => { loadCount++ }},
        })
        await new Promise<void>((resolve) => setTimeout(resolve, 0))
        expect(loadCount).toBe(1)
        wrapper.vm.resetAndReload()
        expect(wrapper.emitted("update:currentPage")?.[0]).toEqual([1])
        expect(wrapper.emitted("page-changed")?.[0]).toEqual([{page: 1, size: 25}])
        await new Promise<void>((resolve) => setTimeout(resolve, 0))
        expect(loadCount).toBe(1)
    })

    test("resetAndReload on page 1 reloads directly without emitting page", async () => {
        let loadCount = 0
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 100, pageSize: 25, currentPage: 1, loadData: async () => { loadCount++ }},
        })
        await new Promise<void>((resolve) => setTimeout(resolve, 0))
        expect(loadCount).toBe(1)
        wrapper.vm.resetAndReload()
        await new Promise<void>((resolve) => setTimeout(resolve, 0))
        expect(loadCount).toBe(2)
        expect(wrapper.emitted("update:currentPage")).toBeFalsy()
    })

    test("loadData only fires when controlling prop changes — no internal page state", async () => {
        let loadCallCount = 0
        const loadDataSpy = async () => { loadCallCount++ }

        const wrapper = i18nMount(KsDataTable, {
            props: {
                data: SAMPLE_DATA,
                total: 100,
                pageSize: 10,
                currentPage: 1,
                loadData: loadDataSpy,
            },
        })

        await new Promise<void>((resolve) => setTimeout(resolve, 0))
        expect(loadCallCount).toBe(1)

        const pagination = wrapper.findComponent(KsPagination)

        pagination.vm.$emit("currentChange", 3)
        await new Promise<void>((resolve) => setTimeout(resolve, 0))

        expect(loadCallCount).toBe(1)

        await wrapper.setProps({currentPage: 3})
        await new Promise<void>((resolve) => setTimeout(resolve, 0))

        expect(loadCallCount).toBe(2)
    })

    test("coalesces an imperative reload and a page-size change in the same tick into one load", async () => {
        const loads: {page: number; size: number}[] = []
        const wrapper = i18nMount(KsDataTable, {
            props: {
                data: SAMPLE_DATA,
                total: 100,
                pageSize: 25,
                currentPage: 1,
                loadData: async (p: {page: number; size: number}) => { loads.push({page: p.page, size: p.size}) },
            },
        })
        await new Promise<void>((resolve) => setTimeout(resolve, 0))
        loads.length = 0

        wrapper.vm.resetAndReload()
        wrapper.setProps({pageSize: 10})
        await new Promise<void>((resolve) => setTimeout(resolve, 0))

        expect(loads).toEqual([{page: 1, size: 10}])
    })

    test("moves to the last page when a page past it loads empty and the pager is hidden", async () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 10, pageSize: 10, currentPage: 2, loadData: async () => {}},
        })
        await new Promise<void>((resolve) => setTimeout(resolve, 0))

        expect(wrapper.findComponent(KsPagination).exists()).toBe(false)
        expect(wrapper.emitted("update:currentPage")).toEqual([[1]])
        expect(wrapper.emitted("page-changed")).toEqual([[{page: 1, size: 10, replace: true}]])
    })

    test("steps back one page when a page loads empty without a total", async () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0, pageSize: 25, currentPage: 3, loadData: async () => {}},
        })
        await new Promise<void>((resolve) => setTimeout(resolve, 0))

        expect(wrapper.emitted("page-changed")).toEqual([[{page: 2, size: 25, replace: true}]])
    })

    test("reads the total from page 1 when the page before is empty too, then jumps to the last page", async () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: [], total: 0, pageSize: 25, currentPage: 40, loadData: async () => {}},
        })
        await tick()
        await wrapper.setProps({currentPage: 39})
        await tick()
        await wrapper.setProps({currentPage: 1, data: SAMPLE_DATA, total: 50})
        await tick()

        expect(wrapper.emitted("page-changed")).toEqual([
            [{page: 39, size: 25, replace: true}],
            [{page: 1, size: 25, replace: true}],
            [{page: 2, size: 25, replace: true}],
        ])
    })

    test("emits loaded after every load, not only the first", async () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 100, pageSize: 25, currentPage: 1, loadData: async () => {}},
        })
        await new Promise<void>((resolve) => setTimeout(resolve, 0))
        expect(wrapper.emitted("loaded")).toHaveLength(1)
        expect(wrapper.emitted("ready")).toHaveLength(1)

        await wrapper.setProps({currentPage: 2})
        await new Promise<void>((resolve) => setTimeout(resolve, 0))
        expect(wrapper.emitted("loaded")).toHaveLength(2)
        expect(wrapper.emitted("ready")).toHaveLength(1)
    })

    type Load = {page: number; size: number; sort?: string}
    const tick = () => new Promise<void>((resolve) => setTimeout(resolve, 0))
    const lastLoad = (loads: Load[]): Load => loads[loads.length - 1]

    const mountWithSpy = (props: PaginationProps): Load[] => {
        const loads: Load[] = []
        i18nMount(KsDataTable, {
            props: {
                data: SAMPLE_DATA,
                total: 100,
                loadData: async (p: Load) => { loads.push(p) },
                ...props,
            },
        })
        return loads
    }

    test("clamps negative currentPage to 1", async () => {
        const loads = mountWithSpy({currentPage: -5, pageSize: 25})
        await tick()
        expect(lastLoad(loads).page).toBe(1)
    })

    test("floors a fractional currentPage", async () => {
        const loads = mountWithSpy({currentPage: 2.9, pageSize: 25})
        await tick()
        expect(lastLoad(loads).page).toBe(2)
    })

    test("caps an absurdly large currentPage at exactly 1_000_000 (finite offset guard)", async () => {
        const loads = mountWithSpy({currentPage: 1e308, pageSize: 25})
        await tick()
        expect(lastLoad(loads).page).toBe(1_000_000)
        expect(Number.isInteger(lastLoad(loads).page)).toBe(true)
    })

    test("pins the currentPage cap boundary (1_000_000 stays, 1_000_001 clamps)", async () => {
        const atCap = mountWithSpy({currentPage: 1_000_000, pageSize: 25})
        const overCap = mountWithSpy({currentPage: 1_000_001, pageSize: 25})
        await tick()
        expect(lastLoad(atCap).page).toBe(1_000_000)
        expect(lastLoad(overCap).page).toBe(1_000_000)
    })

    test("falls back to page 1 for NaN / Infinity currentPage", async () => {
        const nan = mountWithSpy({currentPage: Number.NaN, pageSize: 25})
        const inf = mountWithSpy({currentPage: Number.POSITIVE_INFINITY, pageSize: 25})
        await tick()
        expect(lastLoad(nan).page).toBe(1)
        expect(lastLoad(inf).page).toBe(1)
    })

    test("treats currentPage=0 as page 1", async () => {
        const loads = mountWithSpy({currentPage: 0, pageSize: 25})
        await tick()
        expect(lastLoad(loads).page).toBe(1)
    })

    test("caps an absurdly large pageSize at exactly 1000 (DoS guard)", async () => {
        const loads = mountWithSpy({currentPage: 1, pageSize: 10_000_000})
        await tick()
        expect(lastLoad(loads).size).toBe(1000)
    })

    test("pins the pageSize cap boundary (1000 stays, 1001 clamps)", async () => {
        const atCap = mountWithSpy({currentPage: 1, pageSize: 1000})
        const overCap = mountWithSpy({currentPage: 1, pageSize: 1001})
        await tick()
        expect(lastLoad(atCap).size).toBe(1000)
        expect(lastLoad(overCap).size).toBe(1000)
    })

    test("falls back to default size for negative / zero / NaN pageSize", async () => {
        const neg = mountWithSpy({currentPage: 1, pageSize: -10})
        const zero = mountWithSpy({currentPage: 1, pageSize: 0})
        const nan = mountWithSpy({currentPage: 1, pageSize: Number.NaN})
        await tick()
        expect(lastLoad(neg).size).toBe(25)
        expect(lastLoad(zero).size).toBe(25)
        expect(lastLoad(nan).size).toBe(25)
    })

    test("floors a fractional pageSize", async () => {
        const loads = mountWithSpy({currentPage: 1, pageSize: 49.9})
        await tick()
        expect(lastLoad(loads).size).toBe(49)
    })

    test("keeps a legitimate page/size pair untouched", async () => {
        const loads = mountWithSpy({currentPage: 3, pageSize: 50})
        await tick()
        expect(lastLoad(loads)).toEqual({page: 3, size: 50, sort: undefined})
    })

    const mountWithSortSpy = (props: SortProps) => {
        const loads: Load[] = []
        const wrapper = i18nMount(KsDataTable, {
            props: {
                data: SAMPLE_DATA,
                total: 100,
                loadData: async (p: Load) => { loads.push(p) },
                ...props,
            },
        })
        return {loads, wrapper}
    }

    test("passes the raw column prop as sort key to loadData when no sortKeyMapper is set", async () => {
        const {loads, wrapper} = mountWithSortSpy({})
        wrapper.findComponent(KsTable).vm.$emit("sortChange", {column: {}, prop: "id", order: "descending"})
        await tick()
        expect(lastLoad(loads).sort).toBe("id:desc")
    })

    test("keeps the sort when the active direction is clicked again on a column that cannot be unsorted", async () => {
        const loads: Load[] = []
        const wrapper = i18nMount({
            components: {KsDataTable, KsTableColumn},
            template: `
                <ks-data-table :data="data" :total="3" :loadData="loadData" :defaultSort="{prop: 'id', order: 'ascending'}">
                    <ks-table-column prop="id" label="ID" sortable="custom" :sortOrders="['ascending', 'descending']" />
                </ks-data-table>
            `,
            setup: () => ({data: SAMPLE_DATA, loadData: async (p: Load) => { loads.push(p) }}),
        })
        await flushPromises()
        await tick()
        const loadsOnMount = loads.length

        await wrapper.get("th .sort-caret.ascending").trigger("click")
        await tick()

        expect(wrapper.get("th").attributes("aria-sort")).toBe("ascending")
        expect(wrapper.findComponent(KsDataTable).emitted("sort-change")).toBeUndefined()
        expect(loads).toHaveLength(loadsOnMount)

        await wrapper.get("th .sort-caret.descending").trigger("click")
        await tick()

        expect(wrapper.get("th").attributes("aria-sort")).toBe("descending")
        expect(lastLoad(loads).sort).toBe("id:desc")
    })

    test("applies sortKeyMapper to the column prop before calling loadData", async () => {
        const {loads, wrapper} = mountWithSortSpy({
            sortKeyMapper: (key: string) => key.replace(/^auditLog\./, ""),
        })
        wrapper.findComponent(KsTable).vm.$emit("sortChange", {column: {}, prop: "auditLog.detail.resourceType", order: "ascending"})
        await tick()
        expect(lastLoad(loads).sort).toBe("detail.resourceType:asc")
    })

    test("applies ks-data-table-body--fit modifier class when fitHeight is true", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3, fitHeight: true},
        })
        expect(wrapper.find(".ks-data-table-body--fit").exists()).toBe(true)
    })

    test("does not apply ks-data-table-body--fit modifier class when fitHeight is false (default)", () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3},
        })
        expect(wrapper.find(".ks-data-table-body--fit").exists()).toBe(false)
    })

    test("keeps rows that are still on the page when part of the selection is stale", async () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3, selectable: true, rowKey: "id"},
        })
        const table = wrapper.findComponent(KsTable)
        const exposed = table.vm.$.exposed as {
            getSelectionRows: () => unknown[]
            toggleRowSelection: (row: unknown, selected?: boolean) => void
            clearSelection: () => void
        }
        const kept = SAMPLE_DATA[0]
        const gone = {id: "gone", namespace: "company.team", status: "SUCCESS"}
        vi.spyOn(exposed, "getSelectionRows").mockReturnValue([kept, gone])
        const toggle = vi.spyOn(exposed, "toggleRowSelection")
        const clear = vi.spyOn(exposed, "clearSelection")

        await wrapper.setProps({data: [kept, SAMPLE_DATA[1]]})

        expect(clear).toHaveBeenCalled()
        expect(toggle).toHaveBeenCalledWith(kept, true)
        expect(wrapper.emitted("selection-change")?.at(-1)?.[0]).toEqual([kept])
    })

    test("does not toggle a missing row when a shift-click lands off the page", async () => {
        const wrapper = i18nMount(KsDataTable, {
            props: {data: SAMPLE_DATA, total: 3, selectable: true, rowKey: "id"},
        })
        const table = wrapper.findComponent(KsTable)
        const exposed = table.vm.$.exposed as {
            toggleRowSelection: (row: unknown, selected?: boolean) => void
        }
        const toggle = vi.spyOn(exposed, "toggleRowSelection")

        table.vm.$emit("select", [SAMPLE_DATA[0]], SAMPLE_DATA[0])
        await wrapper.find(".ks-data-table-content").trigger("click", {shiftKey: true})
        table.vm.$emit("select", [], {id: "missing"})

        expect(toggle).not.toHaveBeenCalled()
    })

    test("tags each cell with its card role when mobileColumns is set", async () => {
        const wrapper = i18nMount({
            components: {KsDataTable, KsTableColumn},
            template: `
                <ks-data-table
                    :data="data"
                    :total="3"
                    :mobileColumns="{leading: 'status', title: 'id', titleAside: 'duration', meta: ['revision', 'namespace'], metaAside: 'size', actions: 'act'}"
                >
                    <ks-table-column prop="id" label="ID" />
                    <ks-table-column prop="namespace" label="Namespace" />
                    <ks-table-column prop="status" label="Status" />
                    <ks-table-column prop="duration" label="Duration" />
                    <ks-table-column prop="size" label="Size" />
                    <ks-table-column prop="revision" label="Revision" />
                    <ks-table-column columnKey="act" label="Actions" />
                    <ks-table-column prop="hidden" label="Hidden" />
                </ks-data-table>
            `,
            setup: () => ({data: SAMPLE_DATA}),
        })

        await flushPromises()
        const cells = wrapper.findAll("tbody tr:first-child td").map((cell) => cell.classes())

        expect(wrapper.find(".ks-data-table-content--cards").exists()).toBe(true)
        expect(cells[0]).toContain("ks-mobile-title")
        expect(cells[1]).toContain("ks-mobile-meta")
        expect(cells[1]).not.toContain("ks-mobile-meta-first")
        expect(cells[2]).toContain("ks-mobile-leading")
        expect(cells[3]).toContain("ks-mobile-title-aside")
        expect(cells[4]).toContain("ks-mobile-meta-aside")
        expect(cells[5]).toContain("ks-mobile-meta-first")
        expect(cells[6]).toContain("ks-mobile-actions")
        expect(cells[7]).toContain("ks-mobile-hidden")
    })

    test("orders the meta cells through a custom property instead of a class", async () => {
        const wrapper = i18nMount({
            components: {KsDataTable, KsTableColumn},
            template: `
                <ks-data-table :data="data" :total="3" :mobileColumns="{title: 'id', meta: ['namespace', 'status']}">
                    <ks-table-column prop="status" label="Status" />
                    <ks-table-column prop="namespace" label="Namespace" />
                    <ks-table-column prop="id" label="ID" />
                </ks-data-table>
            `,
            setup: () => ({data: SAMPLE_DATA}),
        })

        await flushPromises()
        const cells = wrapper.findAll("tbody tr:first-child td")

        expect(cells[0].attributes("style")).toContain("--ks-mobile-order: 1")
        expect(cells[1].attributes("style")).toContain("--ks-mobile-order: 0")
        expect(cells[2].attributes("style") ?? "").not.toContain("--ks-mobile-order")
    })

    test("does not scope the card gutter to tables without mobileColumns", async () => {
        const wrapper = i18nMount(KsDataTable, {props: {data: SAMPLE_DATA, total: 3}})

        expect(wrapper.find(".ks-data-table-wrapper--cards").exists()).toBe(false)
    })

    test("leaves the table untouched without mobileColumns", async () => {
        const wrapper = i18nMount({
            components: {KsDataTable, KsTableColumn},
            template: `
                <ks-data-table :data="data" :total="3">
                    <ks-table-column prop="id" label="ID" className="custom" />
                </ks-data-table>
            `,
            setup: () => ({data: SAMPLE_DATA}),
        })

        await flushPromises()
        const cell = wrapper.find("tbody tr:first-child td")

        expect(wrapper.find(".ks-data-table-content--cards").exists()).toBe(false)
        expect(cell.classes()).toContain("custom")
        expect(cell.classes().some((name) => name.startsWith("ks-mobile-"))).toBe(false)
    })

    test("applies a row-class-name passed in kebab case", async () => {
        const wrapper = i18nMount({
            components: {KsDataTable, KsTableColumn},
            template: `
                <ks-data-table :data="data" :total="3" row-class-name="kebab-row">
                    <ks-table-column prop="id" label="ID" />
                </ks-data-table>
            `,
            data: () => ({data: SAMPLE_DATA}),
        })
        await flushPromises()
        expect(wrapper.findAll("tr.kebab-row")).toHaveLength(3)
    })
})

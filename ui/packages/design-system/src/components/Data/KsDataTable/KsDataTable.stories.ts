import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {ref, type ConcreteComponent} from "vue"
import {within, userEvent, expect, waitFor} from "storybook/test"
import KsDataTable from "./KsDataTable.vue"
import KsTableColumn from "../KsTable/KsTableColumn.vue"
import KsTag from "../KsTag/KsTag.vue"
import KsButton from "../../Basic/KsButton/KsButton.vue"
import KsInput from "../../Form/KsInput.vue"
import KsExecutionStatus from "../KsExecutionStatus/KsExecutionStatus.vue"

const SAMPLE_DATA = Array.from({length: 30}, (_, i) => ({
    id: `flow-${String(i + 1).padStart(3, "0")}`,
    namespace: ["company.team", "company.data", "company.infra"][i % 3],
    status: ["SUCCESS", "RUNNING", "FAILED"][i % 3],
    duration: `${(Math.random() * 5 + 0.5).toFixed(1)}s`,
}))

const meta: Meta<typeof KsDataTable> = {
    title: "Components/Data/KsDataTable",
    // A generic <script setup> component types as a bare function, which Storybook's component field does not accept.
    component: KsDataTable as ConcreteComponent,
    tags: ["autodocs"],
    parameters: {
        controls: {disable: true},
        docs: {
            description: {
                component: "KsDataTable is an all-in-one data table with built-in pagination, row selection (with shift-click range), loading state, and optional filter navbar.",
            },
        },
    },
}
export default meta
type Story = StoryObj<typeof KsDataTable>

export const Default: Story = {
    render: () => ({
        components: {KsDataTable, KsTableColumn, KsTag},
        setup() {
            const page = ref(1)
            const size = ref(10)
            const pagedData = ref(SAMPLE_DATA.slice(0, 10))
            const onPageChanged = ({page: p, size: s}: {page: number; size: number}) => {
                page.value = p
                size.value = s
                pagedData.value = SAMPLE_DATA.slice((p - 1) * s, p * s)
            }
            return {pagedData, page, size, total: SAMPLE_DATA.length, onPageChanged}
        },
        template: `
            <div style="padding: 24px">
                <ks-data-table
                    :data="pagedData"
                    :total="total"
                    :current-page="page"
                    :page-size="size"
                    @page-changed="onPageChanged"
                >
                    <ks-table-column prop="id" label="Flow ID" />
                    <ks-table-column prop="namespace" label="Namespace" />
                    <ks-table-column prop="status" label="Status">
                        <template #default="{row}">
                            <ks-tag :type="row.status === 'SUCCESS' ? 'success' : row.status === 'RUNNING' ? 'primary' : 'danger'" size="small">
                                {{ row.status }}
                            </ks-tag>
                        </template>
                    </ks-table-column>
                    <ks-table-column prop="duration" label="Duration" />
                </ks-data-table>
            </div>
        `,
    }),
}

export const WithNavbar: Story = {
    render: () => ({
        components: {KsDataTable, KsTableColumn, KsTag, KsInput},
        setup() {
            const search = ref("")
            const page = ref(1)
            const size = ref(10)
            const filteredData = ref(SAMPLE_DATA.slice(0, 10))
            const total = ref(SAMPLE_DATA.length)

            const onFilter = () => {
                const filtered = SAMPLE_DATA.filter(r =>
                    r.id.includes(search.value) || r.namespace.includes(search.value),
                )
                total.value = filtered.length
                filteredData.value = filtered.slice(0, size.value)
                page.value = 1
            }

            const onPageChanged = ({page: p, size: s}: {page: number; size: number}) => {
                page.value = p
                size.value = s
                const filtered = SAMPLE_DATA.filter(r =>
                    r.id.includes(search.value) || r.namespace.includes(search.value),
                )
                filteredData.value = filtered.slice((p - 1) * s, p * s)
            }

            return {search, filteredData, total, page, size, onFilter, onPageChanged}
        },
        template: `
            <div style="padding: 24px">
                <ks-data-table
                    :data="filteredData"
                    :total="total"
                    :current-page="page"
                    :page-size="size"
                    @page-changed="onPageChanged"
                >
                    <template #navbar>
                        <ks-input v-model="search" placeholder="Search flows..." @input="onFilter" style="width: 250px" />
                    </template>

                    <ks-table-column prop="id" label="Flow ID" sortable />
                    <ks-table-column prop="namespace" label="Namespace" sortable />
                    <ks-table-column prop="status" label="Status">
                        <template #default="{row}">
                            <ks-tag :type="row.status === 'SUCCESS' ? 'success' : row.status === 'RUNNING' ? 'primary' : 'danger'" size="small">
                                {{ row.status }}
                            </ks-tag>
                        </template>
                    </ks-table-column>
                    <ks-table-column prop="duration" label="Duration" />
                </ks-data-table>
            </div>
        `,
    }),
}

export const WithSelection: Story = {
    render: () => ({
        components: {KsDataTable, KsTableColumn, KsTag, KsButton},
        setup() {
            const page = ref(1)
            const size = ref(10)
            const pagedData = ref(SAMPLE_DATA.slice(0, 10))
            const selection = ref<typeof SAMPLE_DATA>([])

            const onPageChanged = ({page: p, size: s}: {page: number; size: number}) => {
                page.value = p
                size.value = s
                pagedData.value = SAMPLE_DATA.slice((p - 1) * s, p * s)
            }

            const onSelectionChange = (rows: typeof SAMPLE_DATA) => {
                selection.value = rows
            }

            return {pagedData, page, size, total: SAMPLE_DATA.length, selection, onPageChanged, onSelectionChange}
        },
        template: `
            <div style="padding: 24px">
                <ks-data-table
                    :data="pagedData"
                    :total="total"
                    :current-page="page"
                    :page-size="size"
                    :selectable="true"
                    row-key="id"
                    @page-changed="onPageChanged"
                    @selection-change="onSelectionChange"
                >
                    <template #bulk-actions>
                        <ks-button @click="() => {}">Delete selected</ks-button>
                    </template>

                    <ks-table-column prop="id" label="Flow ID" />
                    <ks-table-column prop="namespace" label="Namespace" />
                    <ks-table-column prop="status" label="Status">
                        <template #default="{row}">
                            <ks-tag :type="row.status === 'SUCCESS' ? 'success' : row.status === 'RUNNING' ? 'primary' : 'danger'" size="small">
                                {{ row.status }}
                            </ks-tag>
                        </template>
                    </ks-table-column>
                </ks-data-table>
                <p style="margin-top: 8px; font-size: 13px; opacity: 0.6">
                    Selected: {{ selection.map(r => r.id).join(', ') || 'none' }}
                    <br /><small>Shift+click to range-select rows</small>
                </p>
            </div>
        `,
    }),
}

export const Loading: Story = {
    render: () => ({
        components: {KsDataTable, KsTableColumn},
        setup() {
            const isLoading = ref(true)
            setTimeout(() => { isLoading.value = false }, 2000)
            return {isLoading, SAMPLE_DATA: SAMPLE_DATA.slice(0, 5), total: SAMPLE_DATA.length}
        },
        template: `
            <div style="padding: 24px">
                <ks-data-table
                    :data="SAMPLE_DATA"
                    :total="total"
                    :loading="isLoading"
                >
                    <ks-table-column prop="id" label="Flow ID" />
                    <ks-table-column prop="namespace" label="Namespace" />
                    <ks-table-column prop="status" label="Status" />
                </ks-data-table>
            </div>
        `,
    }),
}

export const Empty: Story = {
    render: () => ({
        components: {KsDataTable, KsTableColumn},
        template: `
            <div style="padding: 24px">
                <ks-data-table :data="[]" :total="0" no-data-text="No flows found">
                    <ks-table-column prop="id" label="Flow ID" />
                    <ks-table-column prop="namespace" label="Namespace" />
                    <ks-table-column prop="status" label="Status" />
                </ks-data-table>
            </div>
        `,
    }),
}

export const LoadFailure: Story = {
    name: "Load failure",
    render: () => ({
        components: {KsDataTable, KsTableColumn, KsButton},
        setup() {
            const attempts = ref(0)
            const loadData = () => {
                attempts.value += 1
                return Promise.reject(new Error("boom"))
            }
            return {loadData, attempts}
        },
        template: `
            <div style="padding: 24px">
                <ks-data-table :data="[]" :total="0" :load-data="loadData" :current-page="1" :page-size="25" no-data-text="No flows found">
                    <ks-table-column prop="id" label="Flow ID" />
                    <template #error="{retry}">
                        <p data-testid="load-error">Could not load the flows.</p>
                        <ks-button size="small" @click="retry">Reload</ks-button>
                    </template>
                </ks-data-table>
                <span data-testid="attempts">{{ attempts }}</span>
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const canvas = within(canvasElement)

        // A rejected load must not be presented as an empty list.
        await waitFor(() => expect(canvas.getByTestId("load-error")).toBeVisible())
        expect(canvas.queryByText("No flows found")).toBeNull()

        await waitFor(() => expect(canvas.getByTestId("attempts")).toHaveTextContent("1"))
        await userEvent.click(canvas.getByRole("button", {name: "Reload"}))
        await waitFor(() => expect(canvas.getByTestId("attempts")).toHaveTextContent("2"))
    },
}

export const ForceExpandedRows: Story = {
    name: "Force-expanded rows",
    parameters: {
        docs: {
            description: {
                story: "Rows whose key is listed in `forceExpandedRowKeys` are pre-expanded and have their chevron hidden so users cannot collapse them.",
            },
        },
    },
    render: () => ({
        components: {KsDataTable, KsTableColumn},
        setup() {
            return {data: SAMPLE_DATA.slice(0, 5), forced: ["flow-002", "flow-004"]}
        },
        template: `
            <div style="padding: 24px">
                <ks-data-table :data="data" :total="data.length" :force-expanded-row-keys="forced" row-key="id">
                    <ks-table-column type="expand">
                        <template #default="{row}">
                            <div style="padding: 12px">Expanded content for {{ row.id }}</div>
                        </template>
                    </ks-table-column>
                    <ks-table-column prop="id" label="ID" />
                    <ks-table-column prop="namespace" label="Namespace" />
                </ks-data-table>
            </div>
        `,
    }),
}

export const CustomContent: Story = {
    name: "Custom #table Slot",
    render: () => ({
        components: {KsDataTable, KsTag},
        setup() {
            const page = ref(1)
            const size = ref(9)
            const pagedData = ref(SAMPLE_DATA.slice(0, 9))
            const onPageChanged = ({page: p, size: s}: {page: number; size: number}) => {
                page.value = p
                size.value = s
                pagedData.value = SAMPLE_DATA.slice((p - 1) * s, p * s)
            }
            return {pagedData, total: SAMPLE_DATA.length, page, size, onPageChanged}
        },
        template: `
            <div style="padding: 24px">
                <ks-data-table :total="total" :current-page="page" :page-size="size" @page-changed="onPageChanged">
                    <template #table>
                        <div style="display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; padding: 8px 0">
                            <div
                                v-for="row in pagedData"
                                :key="row.id"
                                style="border: 1px solid var(--ks-border-default); border-radius: 8px; padding: 12px"
                            >
                                <strong style="font-size: 13px">{{ row.id }}</strong>
                                <p style="margin: 4px 0; font-size: 12px; color: var(--ks-text-secondary)">{{ row.namespace }}</p>
                                <ks-tag :type="row.status === 'SUCCESS' ? 'success' : row.status === 'RUNNING' ? 'primary' : 'danger'" size="small">
                                    {{ row.status }}
                                </ks-tag>
                            </div>
                        </div>
                    </template>
                </ks-data-table>
            </div>
        `,
    }),
}

export const PaginationRoundtrip: Story = {
    name: "Pagination — page-changed roundtrip",
    render: () => ({
        components: {KsDataTable, KsTableColumn},
        setup() {
            const page = ref(1)
            const size = ref(10)
            const pagedData = ref(SAMPLE_DATA.slice(0, 10))
            const onPageChanged = ({page: p, size: s}: {page: number; size: number}) => {
                page.value = p
                size.value = s
                pagedData.value = SAMPLE_DATA.slice((p - 1) * s, p * s)
            }
            return {pagedData, page, size, total: SAMPLE_DATA.length, onPageChanged}
        },
        template: `
            <div style="padding: 24px">
                <ks-data-table
                    :data="pagedData"
                    :total="total"
                    :current-page="page"
                    :page-size="size"
                    @page-changed="onPageChanged"
                >
                    <ks-table-column prop="id" label="Flow ID" />
                    <ks-table-column prop="namespace" label="Namespace" />
                </ks-data-table>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await canvas.findByText("flow-001")

        const pager = canvasElement.querySelector(".kel-pager") as HTMLElement
        await userEvent.click(within(pager).getByText("2"))

        await canvas.findByText("flow-011")
        await waitFor(() => expect(canvas.queryByText("flow-001")).toBeNull())
    },
}

export const DeleteLastRowOfLastPage: Story = {
    name: "Pagination — deleting the only row of the last page",
    render: () => ({
        components: {KsDataTable, KsTableColumn, KsButton},
        setup() {
            const rows = ref(SAMPLE_DATA.slice(0, 21))
            const page = ref(3)
            const size = ref(10)
            const pagedData = ref<typeof SAMPLE_DATA>([])
            const total = ref(0)
            const table = ref<{reload: () => Promise<void>}>()
            const loadData = async ({page: p, size: s}: {page: number; size: number}) => {
                pagedData.value = rows.value.slice((p - 1) * s, p * s)
                total.value = pagedData.value.length ? rows.value.length : 0
            }
            const onPageChanged = ({page: p, size: s}: {page: number; size: number}) => {
                page.value = p
                size.value = s
            }
            const remove = (id: string) => {
                rows.value = rows.value.filter((row) => row.id !== id)
                table.value?.reload()
            }
            return {pagedData, total, page, size, table, loadData, onPageChanged, remove}
        },
        template: `
            <div style="padding: 24px">
                <ks-data-table
                    ref="table"
                    :data="pagedData"
                    :total="total"
                    :load-data="loadData"
                    :current-page="page"
                    :page-size="size"
                    @page-changed="onPageChanged"
                >
                    <ks-table-column prop="id" label="Flow ID" />
                    <ks-table-column label="Actions">
                        <template #default="{row}">
                            <ks-button size="small" @click="remove(row.id)">Delete</ks-button>
                        </template>
                    </ks-table-column>
                </ks-data-table>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await canvas.findByText("flow-021")

        await userEvent.click(canvas.getByRole("button", {name: "Delete"}))

        await canvas.findByText("flow-011")
        expect(canvas.queryByText("flow-001")).toBeNull()
        expect(canvas.getAllByRole("button", {name: "Delete"})).toHaveLength(10)
        expect(canvasElement.querySelector(".kel-pager")).not.toBeNull()
    },
}

export const FitHeight: Story = {
    name: "fitHeight — bounded container with tall slot content",
    parameters: {
        docs: {
            description: {
                story: "When `fitHeight` is true the internal flex body gets `min-height:0; overflow:hidden`, breaking the flexbox min-height:auto trap so tall slot content scrolls within the container instead of expanding it.",
            },
        },
    },
    render: () => ({
        components: {KsDataTable},
        template: `
            <div style="height: 400px; display: flex; flex-direction: column; border: 1px solid var(--ks-border-default); border-radius: 8px; overflow: hidden">
                <ks-data-table :total="0" fit-height>
                    <template #table>
                        <div style="overflow-y: auto; height: 100%; padding: 8px">
                            <div v-for="i in 50" :key="i" style="padding: 8px; border-bottom: 1px solid var(--ks-border-subtle)">
                                Row {{ i }} — scrolls within the bounded container
                            </div>
                        </div>
                    </template>
                </ks-data-table>
            </div>
        `,
    }),
}

export const FitHeightSlotScroll: Story = {
    name: "fitHeight — #table slot scrolls via the wrapper, pagination pinned",
    parameters: {
        docs: {
            description: {
                story: "With `fitHeight`, the `#table` slot is wrapped in `.ks-data-table-content--slot` with `overflow: auto`, so tall slot content scrolls by itself — no scroll wrapper needed in the slot — and the pagination stays pinned at the bottom of the bounded container.",
            },
        },
    },
    render: () => ({
        components: {KsDataTable},
        template: `
            <div data-testid="bounded" style="height: 320px; display: flex; flex-direction: column; overflow: hidden">
                <ks-data-table :total="30" :current-page="1" :page-size="10" fit-height>
                    <template #table>
                        <div>
                            <div v-for="i in 60" :key="i" style="padding: 8px; border-bottom: 1px solid var(--ks-border-subtle)">
                                Row {{ i }}
                            </div>
                        </div>
                    </template>
                </ks-data-table>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const bounded = canvasElement.querySelector("[data-testid=bounded]") as HTMLElement
        const wrapper = canvasElement.querySelector(".ks-data-table-content--slot") as HTMLElement
        await expect(wrapper).toBeTruthy()

        // tall slot content scrolls inside the wrapper instead of expanding the container
        await waitFor(() => expect(wrapper.scrollHeight).toBeGreaterThan(wrapper.clientHeight))
        await expect(bounded.scrollHeight).toBeLessThanOrEqual(bounded.clientHeight + 1)

        // pagination stays pinned within the bounded container
        const pagination = canvasElement.querySelector(".kel-pagination") as HTMLElement
        await expect(pagination).toBeTruthy()
        await expect(pagination.getBoundingClientRect().bottom).toBeLessThanOrEqual(bounded.getBoundingClientRect().bottom + 1)
    },
}

export const FitHeightEmptyBounded: Story = {
    name: "fitHeight — empty state fits the bounded container",
    parameters: {
        docs: {
            description: {
                story: "element-plus sizes the empty-block to 100% of the scroll view on top of the header row, overflowing bounded containers by the header height; the height is corrected via `--table-header-height` so the empty state fits.",
            },
        },
    },
    render: () => ({
        components: {KsDataTable, KsTableColumn},
        template: `
            <div data-testid="bounded" style="height: 300px; display: flex; flex-direction: column; overflow: hidden">
                <ks-data-table :data="[]" :total="0" no-data-text="No flows found" fit-height>
                    <ks-table-column prop="id" label="Flow ID" />
                    <ks-table-column prop="namespace" label="Namespace" />
                </ks-data-table>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await canvas.findByText("No flows found")

        const body = canvasElement.querySelector(".ks-data-table-body--fit") as HTMLElement
        await expect(body).toBeTruthy()
        await waitFor(() => expect(body.scrollHeight).toBeLessThanOrEqual(body.clientHeight + 1))
    },
}

const MOBILE_CARD_DATA = [
    {id: "2qncB78e", flowId: "monthly_close", namespace: "company.finance", status: "FAILED", startDate: "3 days ago", duration: "6.11 s"},
    {id: "6m097hBN", flowId: "bulk_fail", namespace: "company.finance", status: "SUCCESS", startDate: "3 days ago", duration: "1.02 s"},
    {id: "xwUmQvrt", flowId: "regional_sync_with_a_very_long_flow_name_that_must_not_overflow", namespace: "company.finance", status: "RUNNING", startDate: "3 days ago", duration: "2.40 s"},
]

/**
 * Below 768px, `mobileColumns` turns each row into a card: the `leading` column (status dot), the bold `title`,
 * a `titleAside` on the right, then a second line with the `meta` columns joined by a dot and a `metaAside` on the right.
 * Columns that are not listed are hidden; the regular table comes back from 768px.
 */
export const MobileCards: Story = {
    parameters: {
        viewport: {
            options: {
                mobile: {name: "Mobile", styles: {width: "390px", height: "844px"}},
            },
        },
    },
    globals: {
        viewport: {value: "mobile", isRotated: false},
    },
    render: () => ({
        components: {KsDataTable, KsTableColumn, KsExecutionStatus},
        setup: () => ({data: MOBILE_CARD_DATA}),
        template: `
            <div style="padding: 0">
                <ks-data-table
                    :data="data"
                    :total="data.length"
                    :mobile-columns="{leading: 'status', title: 'flowId', titleAside: 'startDate', meta: ['namespace', 'id'], metaAside: 'duration'}"
                >
                    <ks-table-column prop="id" label="Id" />
                    <ks-table-column prop="status" label="State">
                        <template #default="{row}">
                            <ks-execution-status :status="row.status" size="small" dot />
                        </template>
                    </ks-table-column>
                    <ks-table-column prop="flowId" label="Flow" />
                    <ks-table-column prop="namespace" label="Namespace" />
                    <ks-table-column prop="startDate" label="Start date" />
                    <ks-table-column prop="duration" label="Duration" />
                </ks-data-table>
            </div>
        `,
    }),
}

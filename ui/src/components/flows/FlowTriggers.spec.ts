import {describe, it, expect, vi, afterEach, beforeEach} from "vitest"
import {defineComponent, h} from "vue"
import {flushPromises, type VueWrapper} from "@vue/test-utils"
import {createPinia} from "pinia"

const searchLogs = vi.hoisted(() => vi.fn())

vi.mock("@kestra-io/kestra-sdk/logs", () => ({
    searchLogs,
    deleteLogsFromFlow: vi.fn(),
}))

// The component watches the route, so the stub has to be reactive - a plain object
// makes Vue warn about an invalid watch source on every mount.
vi.mock("vue-router", async () => {
    const {reactive} = await import("vue")
    const route = reactive({
        name: "flows/update/triggers",
        params: {namespace: "company.team", id: "my-flow"},
        query: {},
    })
    return {
        useRoute: () => route,
        useRouter: () => ({push: vi.fn()}),
    }
})

const flowStore = vi.hoisted(() => ({
    flow: {
        namespace: "company.team",
        id: "my-flow",
        revision: 1,
        draft: false,
        triggers: [
            {id: "trigger-a", type: "io.kestra.plugin.core.trigger.Schedule"},
            {id: "trigger-b", type: "io.kestra.plugin.core.trigger.Schedule"},
        ],
    },
    loadRevisions: vi.fn(),
}))

vi.mock("../../stores/flow", () => ({
    useFlowStore: () => flowStore,
}))

// Shared so a test can revoke a permission; the executions link is gated on EXECUTION:VIEW,
// which is all this suite grants - the trigger actions stay hidden, as with no user at all.
const permissions = vi.hoisted(() => ({
    isAllowed: (resource: string, action: string) => resource === "EXECUTION" && action === "VIEW",
}))

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({user: {isAllowed: (...args: [string, string]) => permissions.isAllowed(...args), isAllowedGlobal: () => false, getNamespacesForAction: () => []}}),
}))

vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({configs: {edition: "OSS"}}),
}))

vi.mock("../../utils/toast", () => ({
    useToast: () => ({saved: vi.fn(), success: vi.fn(), error: vi.fn(), confirm: vi.fn()}),
}))

// trigger-b already ran once (hence the current execution), trigger-a never did
// (hence no state row and no current execution). A test may add fields to trigger-b's state.
const triggerBState = vi.hoisted(() => ({extra: {} as Record<string, unknown>}))

vi.mock("../../utils/triggers", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../utils/triggers")>(),
    searchTriggersForFlow: vi.fn().mockImplementation(() => Promise.resolve({
        results: [
            {
                triggerId: "trigger-b",
                namespace: "company.team",
                flowId: "my-flow",
                executionId: "execution-for-b",
                ...triggerBState.extra,
            },
        ],
    })),
}))

const createBackfill = vi.hoisted(() => vi.fn())

vi.mock("@kestra-io/kestra-sdk/triggers", async (importOriginal) => ({
    ...await importOriginal<typeof import("@kestra-io/kestra-sdk/triggers")>(),
    createBackfill,
}))

vi.mock("../../stores/productTour", () => ({
    useProductTourStore: () => ({isGuidedActive: false}),
}))

import FlowTriggers from "./FlowTriggers.vue"
import {normalize} from "../../utils/inputs"
import {i18nMount} from "../../../tests/unit/i18nMount"

const RouterLinkStub = defineComponent({
    name: "RouterLink",
    props: {to: {type: Object, default: undefined}},
    setup: (_, {slots}) => () => h("a", {href: "#"}, slots.default?.()),
})

function mountTriggersTab() {
    const wrapper = i18nMount(FlowTriggers, {
        props: {embed: true},
        // TestEventDialog pulls editor bindings (real Pinia stores) even while
        // closed; it is irrelevant to the executions link.
        global: {plugins: [createPinia()], stubs: {RouterLink: RouterLinkStub, TestEventDialog: true}},
    })
    mounted.push(wrapper)
    return wrapper
}

// The real data table schedules DOM reads after render; unmount before teardown
// so they never fire into a detached jsdom document.
const mounted: VueWrapper[] = []
beforeEach(() => {
    vi.useFakeTimers()
    localStorage.clear()
    sessionStorage.clear()
    searchLogs.mockReset().mockResolvedValue({results: [], total: 0})
    permissions.isAllowed = (resource: string, action: string) => resource === "EXECUTION" && action === "VIEW"
    triggerBState.extra = {}
})
afterEach(() => {
    while (mounted.length) mounted.pop()?.unmount()
    localStorage.clear()
    sessionStorage.clear()
    vi.useRealTimers()
})

// kestra-ee#10290: a trigger blocked by governance says so in place of its next evaluation date.
describe("FlowTriggers - governance block", () => {
    const blockedTooltip = (wrapper: VueWrapper, dataTest = "trigger-blocked") =>
        wrapper.findAllComponents({name: "KsTooltip"}).find(tooltip => tooltip.find(`[data-test="${dataTest}"]`).exists())

    it("shows the block with a message on the tag and next to the id", async () => {
        triggerBState.extra = {blockedBy: {reason: "POLICY", ids: ["deny-log"], message: "Log plugin is not allowed by policy"}}

        const wrapper = mountTriggersTab()
        await flushPromises()

        expect(blockedTooltip(wrapper)?.props("content")).toBeTruthy()
        expect(blockedTooltip(wrapper, "trigger-blocked-icon")?.props("content")).toBeTruthy()
    })

    it("shows no block for a trigger governance accepts", async () => {
        const wrapper = mountTriggersTab()
        await flushPromises()

        expect(wrapper.find("[data-test=\"trigger-blocked\"]").exists()).toBe(false)
        expect(wrapper.find("[data-test=\"trigger-blocked-icon\"]").exists()).toBe(false)
    })
})

describe("FlowTriggers - next evaluation date", () => {
    it("warns about a missing next evaluation only for a trigger the scheduler evaluates", async () => {
        triggerBState.extra = {kind: "UNSCHEDULED"}

        const wrapper = mountTriggersTab()
        await flushPromises()

        expect(wrapper.findAll("[data-test=\"trigger-never-evaluated\"]")).toHaveLength(1)
    })
})

// Issue #12784: each trigger row links to the flow executions tab pre-filtered
// on that trigger, so the list shows every execution the trigger created.
describe("FlowTriggers - executions link", () => {
    const executionsLinks = (wrapper: VueWrapper) =>
        wrapper.findAllComponents(RouterLinkStub)
            .filter(link => link.attributes("data-test") === "trigger-executions-link")

    it("links to the flow executions tab filtered on the row's trigger", async () => {
        const wrapper = mountTriggersTab()
        await flushPromises()

        const links = executionsLinks(wrapper)
        expect(links).toHaveLength(2)

        expect(links[1].props("to")).toEqual({
            name: "flows/update/executions",
            params: {tenant: undefined, namespace: "company.team", id: "my-flow"},
            query: {"filters[triggerId][EQUALS]": "trigger-b"},
        })
    })

    it("falls back to the trigger definition id when the trigger has no state row yet", async () => {
        const wrapper = mountTriggersTab()
        await flushPromises()

        expect(executionsLinks(wrapper)[0].props("to")).toEqual({
            name: "flows/update/executions",
            params: {tenant: undefined, namespace: "company.team", id: "my-flow"},
            query: {"filters[triggerId][EQUALS]": "trigger-a"},
        })
    })

    it("keeps linking the current execution to its execution page", async () => {
        const wrapper = mountTriggersTab()
        await flushPromises()

        const currentExecution = wrapper.findAllComponents(RouterLinkStub)
            .find(link => (link.props("to") as {name?: string} | undefined)?.name === "executions/update")

        expect(currentExecution?.props("to")).toMatchObject({
            params: {namespace: "company.team", flowId: "my-flow", id: "execution-for-b"},
        })
    })

    it("renders a labelled anchor, so the executions list opens in a new tab like any link", async () => {
        const wrapper = mountTriggersTab()
        await flushPromises()

        const link = executionsLinks(wrapper)[0]
        expect(link.element.tagName).toBe("A")
        expect(link.attributes("aria-label")).toBe("executions")
    })

    it("hides the link from a user who cannot read the flow's executions", async () => {
        permissions.isAllowed = () => false

        const wrapper = mountTriggersTab()
        await flushPromises()

        expect(executionsLinks(wrapper)).toHaveLength(0)
    })
})

it("filters expanded logs by trigger even before a scheduler state exists", async () => {
    const wrapper = mountTriggersTab()
    await flushPromises()

    const expanders = wrapper.findAll(".kel-table__expand-icon")
    expect(expanders).toHaveLength(2)
    await expanders[0].trigger("click")
    await expanders[1].trigger("click")
    await flushPromises()
    await vi.advanceTimersByTimeAsync(200)
    await flushPromises()

    const requests = searchLogs.mock.calls.map(([params]) => params)
        .filter(params => params.size !== 1)
    expect(requests).toHaveLength(2)
    for (const [index, request] of requests.entries()) {
        expect(request.filters).toEqual(expect.arrayContaining([
            {field: "namespace", operation: "EQUALS", value: "company.team"},
            {field: "flowId", operation: "EQUALS", value: "my-flow"},
            {field: "triggerId", operation: "EQUALS", value: index === 0 ? "trigger-a" : "trigger-b"},
        ]))
    }
})

it("keeps each expanded trigger's logs in its own panel when responses arrive out of order", async () => {
    const releaseFirst: (() => void)[] = []
    searchLogs.mockImplementation((params: {size?: number; filters?: {field: string; value?: unknown}[]}) => {
        if (params.size === 1) return Promise.resolve({results: [], total: 0})
        const triggerId = params.filters?.find(filter => filter.field === "triggerId")?.value as string
        const response = {
            total: 1,
            results: [{
                namespace: "company.team",
                flowId: "my-flow",
                triggerId,
                level: "INFO",
                timestamp: "2026-06-02T08:00:00Z",
                thread: "thread",
                message: `${triggerId} evaluated`,
            }],
        }
        // The first trigger answers last, which used to let it overwrite the other panel's rows.
        return triggerId === "trigger-a"
            ? new Promise(resolve => releaseFirst.push(() => resolve(response)))
            : Promise.resolve(response)
    })
    const wrapper = mountTriggersTab()
    await flushPromises()

    const expanders = wrapper.findAll(".kel-table__expand-icon")
    await expanders[0].trigger("click")
    await expanders[1].trigger("click")
    await flushPromises()
    await vi.advanceTimersByTimeAsync(200)
    releaseFirst.forEach(release => release())
    await flushPromises()

    const panels = wrapper.findAll(".log-panel")
    expect(panels).toHaveLength(2)
    expect(panels[0].text()).toContain("trigger-a evaluated")
    expect(panels[0].text()).not.toContain("trigger-b evaluated")
    expect(panels[1].text()).toContain("trigger-b evaluated")
    expect(panels[1].text()).not.toContain("trigger-a evaluated")
})

// https://github.com/kestra-io/kestra/issues/21483: the backfill button stayed disabled whenever an optional input had a value
describe("FlowTriggers - execute backfill button", () => {
    const flowInputs = [
        {id: "region", type: "STRING"},
        {id: "batchSize", type: "INT", required: false, defaults: 100},
    ]

    const FlowRunStub = defineComponent({
        name: "FlowRun",
        emits: ["update-inputs", "update-inputs-no-default", "update-labels"],
        setup: () => () => h("div"),
    })

    const DatePickerStub = defineComponent({
        name: "KsDatePicker",
        inheritAttrs: false,
        props: {modelValue: {type: Date, default: null}},
        emits: ["update:modelValue"],
        setup: (_, {emit}) => () => h("button", {type: "button", "data-test": "date-picker", onClick: () => emit("update:modelValue", new Date("2026-01-01T00:00:00Z"))}),
    })

    const originalTz = process.env.TZ

    afterEach(() => {
        if (originalTz === undefined) delete process.env.TZ
        else process.env.TZ = originalTz
        localStorage.removeItem("timezone")
        vi.useRealTimers()
        delete (flowStore.flow as {inputs?: unknown}).inputs
        // the open dialog locks the body scroll; unmount first so the lock is released, then drop what is left
        while (mounted.length) mounted.pop()?.unmount()
        document.body.className = ""
        document.body.innerHTML = ""
    })

    async function openBackfill(inputs: Record<string, unknown>[] = flowInputs, {realDatePicker = false} = {}) {
        permissions.isAllowed = (resource: string, action: string) => resource === "TRIGGER" && action === "BACKFILL"
        Object.assign(flowStore.flow, {inputs})

        const wrapper = i18nMount(FlowTriggers, {
            props: {embed: true},
            attachTo: document.body,
            global: {
                plugins: [createPinia()],
                stubs: {RouterLink: RouterLinkStub, TestEventDialog: true, FlowRun: FlowRunStub, ...(realDatePicker ? {} : {KsDatePicker: DatePickerStub})},
            },
        })
        mounted.push(wrapper)
        await flushPromises()

        const open = wrapper.findAll("button").find(button => button.text() === "backfill executions")
        await open?.trigger("click")
        await flushPromises()

        document.querySelector<HTMLButtonElement>("[data-test='date-picker']")?.click()
        await flushPromises()

        return wrapper
    }

    const executeButton = () =>
        [...document.querySelectorAll<HTMLButtonElement>("button")].find(button => button.textContent?.trim() === "execute backfill")

    const fillInputs = async (wrapper: VueWrapper, inputs: Record<string, unknown>) => {
        wrapper.findComponent(FlowRunStub).vm.$emit("update-inputs", inputs)
        await flushPromises()
    }

    it("stays disabled until the required input has a value", async () => {
        const wrapper = await openBackfill()

        expect(executeButton()?.disabled).toBe(true)

        await fillInputs(wrapper, {batchSize: 100})
        expect(executeButton()?.disabled).toBe(true)
    })

    it("is enabled once the required input is set, with the optional default filled in", async () => {
        const wrapper = await openBackfill()

        await fillInputs(wrapper, {region: "EU", batchSize: 100})

        expect(executeButton()?.disabled).toBe(false)
    })

    it("is enabled once the required input is set, with the optional input left out", async () => {
        const wrapper = await openBackfill()

        await fillInputs(wrapper, {region: "EU"})

        expect(executeButton()?.disabled).toBe(false)
    })

    // https://github.com/kestra-io/kestra/issues/22518: clearing a text field sends "", which used to count as filled
    it("goes back to disabled when the required input is cleared to an empty string", async () => {
        const wrapper = await openBackfill()

        await fillInputs(wrapper, {region: "EU", batchSize: 100})
        expect(executeButton()?.disabled).toBe(false)

        await fillInputs(wrapper, {region: "", batchSize: 100})
        expect(executeButton()?.disabled).toBe(true)
    })

    // https://github.com/kestra-io/kestra/issues/22959
    it("sends DATE and TIME defaults in the format Execute sends", async () => {
        createBackfill.mockReset().mockResolvedValue({})
        const wrapper = await openBackfill([
            {id: "day", type: "DATE", required: false, defaults: "2026-01-15"},
            {id: "at", type: "TIME", required: false, defaults: "09:30:00"},
        ])

        await fillInputs(wrapper, {day: normalize("DATE", "2026-01-15"), at: normalize("TIME", "09:30:00")})
        executeButton()?.click()
        await flushPromises()

        expect(createBackfill).toHaveBeenCalledTimes(1)
        expect(createBackfill.mock.calls[0][0].backfill.inputs).toEqual({day: "2026-01-15", at: "09:30:00"})
    })

    // https://github.com/kestra-io/kestra/issues/23085
    it("reads the typed start and end in the Time Zone preference, not the browser zone", async () => {
        process.env.TZ = "Asia/Kolkata"
        localStorage.setItem("timezone", "Europe/Paris")
        vi.useFakeTimers({toFake: ["Date"], now: new Date("2026-11-25T12:00:00Z")})
        createBackfill.mockReset().mockResolvedValue({})
        const wrapper = await openBackfill([], {realDatePicker: true})

        const [start, end] = wrapper.findAllComponents({name: "ElDatePicker"})
        start.vm.$emit("update:modelValue", new Date(2026, 10, 24, 9, 0, 0))
        end.vm.$emit("update:modelValue", new Date(2026, 10, 24, 18, 0, 0))
        await flushPromises()
        executeButton()?.click()
        await flushPromises()

        expect(createBackfill.mock.calls[0][0].backfill).toMatchObject({start: "2026-11-24T08:00:00.000Z", end: "2026-11-24T17:00:00.000Z"})
    })
})

describe("FlowTriggers - many triggers", () => {
    it("lists every trigger on one page, with no pager whose pages would show the same rows", async () => {
        const triggers = flowStore.flow.triggers
        flowStore.flow.triggers = Array.from({length: 11}, (_, i) => ({id: `trigger-${i}`, type: "io.kestra.plugin.core.trigger.Schedule"}))
        try {
            const wrapper = mountTriggersTab()
            await flushPromises()

            expect(wrapper.findComponent({name: "KsDataTable"}).props("data")).toHaveLength(11)
            expect(wrapper.findComponent({name: "KsPagination"}).exists()).toBe(false)
        } finally {
            flowStore.flow.triggers = triggers
        }
    })
})

describe("FlowTriggers - draft over a published revision", () => {
    it("lists the triggers of the published revision, which are the ones running", async () => {
        const published = flowStore.flow
        flowStore.flow = {...published, revision: 2, draft: true, triggers: [{id: "draft-only", type: "io.kestra.plugin.core.trigger.Schedule"}]}
        flowStore.loadRevisions.mockResolvedValue([published, flowStore.flow])
        try {
            const wrapper = mountTriggersTab()
            await flushPromises()

            const rows = wrapper.findComponent({name: "KsDataTable"}).props("data") as {id: string}[]
            expect(rows.map(row => row.id)).toEqual(["trigger-a", "trigger-b"])
        } finally {
            flowStore.flow = published
        }
    })
})

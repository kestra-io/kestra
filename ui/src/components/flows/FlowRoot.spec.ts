import {describe, expect, it, vi} from "vitest"
import {defineComponent, nextTick, reactive} from "vue"
import {flushPromises, mount} from "@vue/test-utils"
import KestraDesignSystem from "@kestra-io/design-system"
import type {Flow} from "../../stores/flow"

const route = reactive({params: {namespace: "company.team", id: "first"}, query: {}, meta: {tab: "triggers"}, name: "flows/update/triggers", redirectedFrom: undefined as {name: string} | undefined})

const replace = vi.hoisted(() => vi.fn())
const permissions = vi.hoisted(() => ({dashboard: true}))

vi.mock("vue-router", () => ({
    useRoute: () => route,
    useRouter: () => ({replace}),
}))

vi.mock("vue-i18n", () => ({
    useI18n: () => ({t: (key: string) => key}),
}))

vi.mock("../../stores/flow", async () => {
    const vue = await import("vue")
    const flowStore = vue.reactive({
        flow: undefined as Flow | undefined,
        dependenciesCount: undefined,
        loadDependencies: vi.fn(),
        loadFlow: vi.fn(() => Promise.resolve()),
        loadGraph: vi.fn(),
        loadHasPublishedRevision: vi.fn(() => Promise.resolve()),
        hasPublishedRevision: false as boolean | undefined,
        isDraftOnly: false,
        publishDraft: vi.fn(),
        isCreating: false,
    })
    return {useFlowStore: () => flowStore}
})

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({user: {hasAny: () => true, isAllowed: (permission: string) => permission !== "DASHBOARD" || permissions.dashboard}}),
}))

vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({configs: {chartDefaultDuration: "P30D"}}),
}))

vi.mock("../../composables/useRouteContext", () => ({default: vi.fn()}))

import {useFlowStore} from "../../stores/flow"
import FlowRoot from "./FlowRoot.vue"

describe("FlowRoot", () => {
    it("remounts the tab content once the route and the loaded flow both point at another flow", async () => {
        const flowStore = useFlowStore()
        flowStore.flow = {id: "first", namespace: "company.team", source: ""}
        let mounts = 0
        mount(FlowRoot, {
            global: {
                plugins: [KestraDesignSystem],
                stubs: {
                    FlowRootTopBar: true,
                    Tabs: defineComponent({setup: () => {
                        mounts++
                        return () => null
                    }}),
                },
            },
        })
        await flushPromises()
        expect(mounts).toBe(1)

        flowStore.flow = {id: "first", namespace: "company.team", source: "", revision: 2}
        await nextTick()
        expect(mounts).toBe(1)

        flowStore.flow = {id: "second", namespace: "company.team", source: ""}
        await nextTick()
        expect(mounts).toBe(1)

        route.params = {namespace: "company.team", id: "second"}
        await flushPromises()
        expect(mounts).toBe(2)
    })

    it("leaves publishing to the top bar instead of rendering a draft banner with its own Publish button", async () => {
        const flowStore = useFlowStore()
        route.params = {namespace: "company.team", id: "draft"}
        flowStore.flow = {id: "draft", namespace: "company.team", source: "", draft: true}
        flowStore.hasPublishedRevision = false
        const wrapper = mount(FlowRoot, {
            global: {
                plugins: [KestraDesignSystem],
                stubs: {FlowRootTopBar: true, Tabs: true},
                mocks: {$t: (key: string) => key},
            },
        })
        await flushPromises()

        expect(wrapper.find("[data-test='flow-draft-banner']").exists()).toBe(false)
        expect(wrapper.findAll("button").filter(button => button.text() === "publish")).toHaveLength(0)
    })

    it("sends a reader who lands on the overview without the dashboard permission on to the editor", async () => {
        const flowStore = useFlowStore()
        permissions.dashboard = false
        route.params = {namespace: "company.team", id: "first"}
        route.meta = {tab: "overview"}
        route.name = "flows/update/overview"
        flowStore.flow = {id: "first", namespace: "company.team", source: ""}
        mount(FlowRoot, {global: {stubs: {FlowRootTopBar: true, Tabs: true}}})
        await flushPromises()

        expect(replace).toHaveBeenCalledWith(expect.objectContaining({name: "flows/update/edit"}))
        permissions.dashboard = true
    })

    it("opens the editor of a never-published flow when the link names no tab, and leaves an explicit overview alone", async () => {
        const flowStore = useFlowStore()
        replace.mockClear()
        route.params = {namespace: "company.team", id: "draft"}
        route.meta = {tab: "overview"}
        route.name = "flows/update/overview"
        flowStore.flow = {id: "draft", namespace: "company.team", source: "", draft: true}
        Object.assign(flowStore, {isDraftOnly: true})

        const explicit = mount(FlowRoot, {global: {stubs: {FlowRootTopBar: true, Tabs: true}}})
        await flushPromises()
        expect(replace).not.toHaveBeenCalledWith(expect.objectContaining({name: "flows/update/edit"}))
        explicit.unmount()

        flowStore.flow = {id: "draft", namespace: "company.team", source: "", draft: true}
        route.redirectedFrom = {name: "flows/update"}
        mount(FlowRoot, {global: {stubs: {FlowRootTopBar: true, Tabs: true}}})
        await flushPromises()
        expect(replace).toHaveBeenCalledWith(expect.objectContaining({name: "flows/update/edit"}))
    })
})

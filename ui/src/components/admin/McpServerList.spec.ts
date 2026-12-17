import {describe, it, expect, vi, beforeEach} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {createPinia} from "pinia"
import {markRaw} from "vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

const {route} = vi.hoisted(() => ({route: {params: {} as Record<string, string>, query: {}}}))
vi.mock("vue-router", async (importOriginal) => ({
    ...await importOriginal<typeof import("vue-router")>(),
    useRoute: () => route,
    useRouter: () => ({replace: vi.fn()}),
}))
vi.mock("../../stores/mcp", () => ({
    useMcpStore: () => ({list: async () => ({results: [{id: "default", serverType: "PRIVATE", authType: "BASIC", disabled: false, isDefault: true}]})}),
}))
vi.mock("override/stores/misc", () => ({useMiscStore: () => ({configs: {edition: "OSS"}})}))
vi.mock("override/stores/auth", () => ({useAuthStore: () => ({user: undefined})}))
vi.mock("../../composables/useRouteContext", () => ({default: () => {}}))

import McpServerList from "./McpServerList.vue"

const LEADING_TAB = {name: "leading", title: "Leading", component: markRaw({template: "<div data-test=\"leading\" />"})}

async function mount(props: Record<string, unknown> = {}) {
    const wrapper = i18nMount(McpServerList, {
        props,
        global: {plugins: [createPinia()], stubs: {TopNavBar: true, RouterLink: {template: "<a><slot /></a>"}, McpServerCard: {props: ["id"], template: "<div data-test=\"card\">{{ id }}</div>"}}},
    })
    await flushPromises()
    return wrapper
}

const cardIds = (wrapper: Awaited<ReturnType<typeof mount>>) => wrapper.findAll("[data-test='card']").map(card => card.text())

describe("McpServerList", () => {
    beforeEach(() => {
        route.params = {}
    })

    it("lists the flow MCP servers without tabs", async () => {
        const wrapper = await mount()

        expect(wrapper.text()).not.toContain("mcp.flow_servers")
        expect(cardIds(wrapper)).toEqual(["default"])
    })

    it("opens on the leading tab a page adds, with the flow MCP servers on their own tab", async () => {
        const wrapper = await mount({leadingTab: LEADING_TAB})

        expect(wrapper.text()).toContain("mcp.flow_servers")
        expect(wrapper.find("[data-test='leading']").exists()).toBe(true)
        expect(cardIds(wrapper)).toEqual([])
    })

    it("lists the flow MCP servers on their tab", async () => {
        route.params = {tab: "flows"}

        const wrapper = await mount({leadingTab: LEADING_TAB})

        expect(wrapper.find("[data-test='leading']").exists()).toBe(false)
        expect(cardIds(wrapper)).toEqual(["default"])
    })

    it("lists the servers it is given, with their tenant, on the instance page", async () => {
        const wrapper = await mount({instanceServers: [{id: "other", serverType: "PRIVATE", authType: "BASIC", disabled: false, tenantId: "acme"}]})

        expect(cardIds(wrapper)).toEqual(["other"])
    })
})

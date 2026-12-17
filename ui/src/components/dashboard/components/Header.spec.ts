import {describe, it, expect, beforeEach, afterEach, vi} from "vitest"
import {flushPromises, mount} from "@vue/test-utils"
import type {KsBreadcrumbLoader} from "@kestra-io/design-system"

let edition = "EE"
let allowed = true
let flowAllowed = true
const findFlows = vi.fn()
const list = vi.fn()
const saveDefaults = vi.fn()
const deleteDashboard = vi.fn()
const load = vi.fn()

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({user: {isAllowed: (resource: string) => resource === "FLOW" ? flowAllowed : allowed}}),
}))

vi.mock("../../../stores/flow", () => ({
    useFlowStore: () => ({findFlows}),
}))

vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({configs: {edition, isCustomDashboardsEnabled: true}}),
}))

vi.mock("vue-router", () => ({
    useRoute: () => ({name: "home", params: {tenant: "main"}}),
}))

vi.mock("vue-i18n", () => ({
    useI18n: () => ({t: (key: string) => key}),
}))

vi.mock("../../../stores/dashboard", () => ({
    useDashboardStore: () => ({list, saveDefaults, delete: deleteDashboard}),
}))

vi.mock("../../../utils/toast", () => ({
    useToast: () => ({confirm: (_message: string, callback: () => Promise<void>) => callback(), deleted: vi.fn()}),
}))

import Header from "./Header.vue"

const TopNavBar = {props: ["title", "titleSiblings", "breadcrumb"], template: "<div><slot name=\"actions\" /></div>"}

const stubs = {
    TopNavBar,
    Dashboards: {template: "<div class=\"selector\" />"},
    NavBarActionsDropdown: {template: "<div class=\"kebab\"><slot /></div>"},
    NavBarAction: {props: ["label", "type", "icon"], template: "<button :data-type=\"type\" :data-icon=\"icon?.name\" @click=\"$emit('click')\">{{ label }}</button>"},
}

const DASHBOARDS = [
    {id: "default", title: "default", isDefault: false},
    {id: "custom", title: "Custom", isDefault: true},
]

function mountHeader(dashboard?: Record<string, unknown>) {
    return mount(Header, {
        props: {dashboard, load},
        global: {stubs, mocks: {$t: (key: string) => key}},
    })
}

const kebabItems = (wrapper: ReturnType<typeof mountHeader>) => wrapper.find(".kebab").findAll("button").map((b) => b.text())

const primaryActions = (wrapper: ReturnType<typeof mountHeader>) => wrapper.findAll("button[data-type=primary]").map((b) => b.text())

const hasAction = (wrapper: ReturnType<typeof mountHeader>, label: string) => wrapper.findAll("button").some((b) => b.text() === label)

const kebabAction = (wrapper: ReturnType<typeof mountHeader>, label: string) => wrapper.find(".kebab").findAll("button").find((b) => b.text() === label)!

const siblingsOf = (wrapper: ReturnType<typeof mountHeader>) => wrapper.findComponent(TopNavBar).props("titleSiblings") as KsBreadcrumbLoader | undefined

describe("dashboard Header actions", () => {
    beforeEach(() => {
        edition = "EE"
        allowed = true
        flowAllowed = true
        vi.clearAllMocks()
        list.mockResolvedValue(DASHBOARDS)
        findFlows.mockResolvedValue(0)
    })

    afterEach(() => {
        document.title = ""
    })

    it("shows only Create Dashboard in the kebab on the default dashboard", () => {
        const wrapper = mountHeader({id: "default"})

        expect(kebabItems(wrapper)).toEqual(["dashboards.creation.label"])
    })

    it("scopes the kebab to the open custom dashboard", () => {
        const wrapper = mountHeader({id: "custom"})

        expect(kebabItems(wrapper)).toEqual(["dashboards.edition.label", "dashboards.set_default", "delete", "dashboards.creation.label"])
    })

    it("titles the untitled default dashboard like its breadcrumb entry", () => {
        const wrapper = mountHeader({id: "default"})

        expect(wrapper.findComponent(TopNavBar).props("title")).toBe("dashboards.default")
    })

    it("sets the open dashboard as the tenant default and fills its bookmark", async () => {
        const wrapper = mountHeader({id: "custom"})
        expect(kebabAction(wrapper, "dashboards.set_default").attributes("data-icon")).toBe("BookmarkOutlineIcon")

        await kebabAction(wrapper, "dashboards.set_default").trigger("click")
        await flushPromises()

        expect(saveDefaults).toHaveBeenCalledWith({defaultHomeDashboard: "custom"})
        expect(kebabAction(wrapper, "dashboards.set_default").attributes("data-icon")).toBe("BookmarkIcon")
    })

    it("keeps the locked selector and offers no kebab or breadcrumb switch in OSS", () => {
        edition = "OSS"

        const wrapper = mountHeader({id: "custom"})

        expect(wrapper.find(".kebab").exists()).toBe(false)
        expect(wrapper.find(".selector").exists()).toBe(true)
        expect(siblingsOf(wrapper)).toBeUndefined()
    })

    it("lists the dashboards in the breadcrumb with the open one current and switches through load", async () => {
        const wrapper = mountHeader({id: "custom"})

        const entries = await siblingsOf(wrapper)!()

        expect(entries.map((e) => [e.label, e.current])).toEqual([["dashboards.default", false], ["Custom", true]])
        entries[0].onClick!()
        expect(load).toHaveBeenCalledWith("default")
    })

    it("offers no breadcrumb switch when only the default dashboard exists", async () => {
        list.mockResolvedValue([DASHBOARDS[0]])

        const wrapper = mountHeader({id: "default"})

        expect(await siblingsOf(wrapper)!()).toEqual([])
    })

    it("deletes the open dashboard after confirmation and goes back to the default one", async () => {
        const wrapper = mountHeader({id: "custom", title: "Custom"})

        await kebabAction(wrapper, "delete").trigger("click")
        await Promise.resolve()

        expect(deleteDashboard).toHaveBeenCalledWith("custom")
        expect(load).toHaveBeenCalledWith("default")
    })

    it("keeps Create Flow primary and Create Dashboard in the kebab when the tenant has no flows", async () => {
        const wrapper = mountHeader({id: "custom"})
        await flushPromises()

        expect(findFlows).toHaveBeenCalledWith(expect.objectContaining({size: 1, onlyTotal: true, commit: false}))
        expect(primaryActions(wrapper)).toEqual(["create_flow"])
        expect(kebabItems(wrapper)).toContain("dashboards.creation.label")
    })

    it("makes Create Dashboard primary and drops Create Flow once the tenant has flows", async () => {
        findFlows.mockResolvedValue(3)

        const wrapper = mountHeader({id: "custom"})
        await flushPromises()

        expect(primaryActions(wrapper)).toEqual(["dashboards.creation.label"])
        expect(hasAction(wrapper, "create_flow")).toBe(false)
        expect(kebabItems(wrapper)).toEqual(["dashboards.edition.label", "dashboards.set_default", "delete"])
    })

    it("drops the empty kebab on the default dashboard once the tenant has flows", async () => {
        findFlows.mockResolvedValue(3)

        const wrapper = mountHeader({id: "default"})
        await flushPromises()

        expect(wrapper.find(".kebab").exists()).toBe(false)
        expect(primaryActions(wrapper)).toEqual(["dashboards.creation.label"])
    })

    it("counts only user flows outside the tutorial namespace", async () => {
        mountHeader({id: "default"})
        await flushPromises()

        expect(findFlows).toHaveBeenCalledWith(expect.objectContaining({
            "filters[scope][EQUALS]": "USER",
            "filters[namespace][NOT_EQUALS]": "tutorial",
        }))
    })

    it("shows no primary action until the flow count answers", async () => {
        findFlows.mockReturnValue(new Promise(() => {}))

        const wrapper = mountHeader({id: "custom"})
        await flushPromises()

        expect(primaryActions(wrapper)).toEqual([])
        expect(kebabItems(wrapper)).toContain("dashboards.creation.label")
    })

    it("falls back to Create Flow when the flow count fails", async () => {
        findFlows.mockRejectedValue(new Error("boom"))

        const wrapper = mountHeader({id: "custom"})
        await flushPromises()

        expect(primaryActions(wrapper)).toEqual(["create_flow"])
        expect(kebabItems(wrapper)).toContain("dashboards.creation.label")
    })

    it("keeps Create Flow for a user who cannot create dashboards, without counting flows", async () => {
        allowed = false
        findFlows.mockResolvedValue(3)

        const wrapper = mountHeader({id: "custom"})
        await flushPromises()

        expect(findFlows).not.toHaveBeenCalled()
        expect(primaryActions(wrapper)).toEqual(["create_flow"])
    })

    it("keeps Create Flow in OSS without counting flows", async () => {
        edition = "OSS"
        findFlows.mockResolvedValue(3)

        const wrapper = mountHeader({id: "custom"})
        await flushPromises()

        expect(findFlows).not.toHaveBeenCalled()
        expect(primaryActions(wrapper)).toEqual(["create_flow"])
    })
})

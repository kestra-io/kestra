import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {flushPromises} from "@vue/test-utils"
import SideBar from "./SideBar.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

const {route} = await vi.hoisted(async () => {
    const {reactive} = await import("vue")
    return {route: reactive({fullPath: "/flows", path: "/flows", name: "flows/list", params: {}})}
})

vi.mock("vue-router", () => ({
    useRoute: () => route,
    useRouter: () => ({push: vi.fn(), resolve: vi.fn()}),
    RouterLink: {props: ["to", "custom"], template: "<slot :href=\"to\" :navigate=\"() => {}\" />"},
}))

vi.mock("override/components/useLeftMenu", () => ({useLeftMenu: () => ({menu: []})}))

const menu = [
    {id: "workspace", title: "Workspace", child: [{id: "flows", title: "Flows", href: "/flows"}]},
    {
        id: "automation",
        title: "Automation",
        child: [
            {id: "logs", title: "Logs", href: "/logs"},
            {id: "mcp-servers", title: "MCP Servers", href: "/admin/mcp-servers"},
        ],
    },
]

describe("SideBar New badge", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        vi.stubGlobal("matchMedia", (query: string) => ({
            matches: false,
            media: query,
            addEventListener: vi.fn(),
            removeEventListener: vi.fn(),
            addListener: vi.fn(),
            removeListener: vi.fn(),
        }))
    })

    afterEach(() => {
        vi.unstubAllGlobals()
        document.body.innerHTML = ""
        localStorage.clear()
    })

    it("marks the new entry itself, never the section around it, even while the section is collapsed", async () => {
        const wrapper = i18nMount(SideBar, {
            attachTo: document.body,
            props: {menu},
            global: {stubs: {SidebarCustomizeModal: true, BookmarkLinkList: true}},
        })
        await flushPromises()

        const automation = wrapper.findAll("button[aria-expanded]").find((title) => title.text().startsWith("Automation"))
        expect(automation?.attributes("aria-expanded")).toBe("false")
        expect(automation?.text()).toBe("Automation")

        const badges = wrapper.findAllComponents({name: "KsNewBadge"})
        expect(badges).toHaveLength(1)
        expect(badges[0].element.parentElement?.textContent).toContain("MCP Servers")

        wrapper.unmount()
    })
})

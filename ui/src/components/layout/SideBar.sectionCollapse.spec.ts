import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {flushPromises, type VueWrapper} from "@vue/test-utils"
import SideBar from "./SideBar.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

const {route} = await vi.hoisted(async () => {
    const {reactive} = await import("vue")
    return {route: reactive({fullPath: "/logs", path: "/logs", name: "logs/list", params: {}})}
})

vi.mock("vue-router", () => ({
    useRoute: () => route,
    useRouter: () => ({push: vi.fn(), resolve: vi.fn()}),
    RouterLink: {props: ["to", "custom"], template: "<slot :href=\"to\" :navigate=\"() => {}\" />"},
}))

vi.mock("override/components/useLeftMenu", () => ({useLeftMenu: () => ({menu: []})}))

const menu = [
    {
        id: "workspace",
        title: "Workspace",
        child: [
            {id: "flows", title: "Flows", href: "/flows"},
            {id: "logs", title: "Logs", href: "/logs"},
        ],
    },
    {
        id: "resources",
        title: "Resources",
        child: [
            {id: "namespaces", title: "Namespaces", href: "/namespaces"},
            {id: "kv", title: "KV Store", href: "/kv"},
        ],
    },
]

const mountSideBar = () => i18nMount(SideBar, {
    props: {menu},
    global: {stubs: {SidebarCustomizeModal: true, BookmarkLinkList: true}},
})

const navigate = async (path: string, name: string) => {
    Object.assign(route, {fullPath: path, path, name})
    await flushPromises()
}

const isExpanded = (wrapper: VueWrapper, title: string) => wrapper
    .findAll("button[aria-expanded]")
    .find((button) => button.text().includes(title))
    ?.attributes("aria-expanded") === "true"

describe("SideBar section collapse", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        Object.assign(route, {fullPath: "/logs", path: "/logs", name: "logs/list"})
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
    })

    it("keeps the section the user navigated away from open and opens the one holding the new page", async () => {
        const wrapper = mountSideBar()
        await flushPromises()
        expect(isExpanded(wrapper, "Workspace")).toBe(true)
        expect(isExpanded(wrapper, "Resources")).toBe(false)

        await navigate("/namespaces", "namespaces/list")

        expect(isExpanded(wrapper, "Workspace")).toBe(true)
        expect(isExpanded(wrapper, "Resources")).toBe(true)
    })

    it("keeps opened sections open when the sidebar mounts again under another layout", async () => {
        mountSideBar().unmount()
        await navigate("/namespaces", "namespaces/list")

        const wrapper = mountSideBar()
        await flushPromises()

        expect(isExpanded(wrapper, "Workspace")).toBe(true)
        expect(isExpanded(wrapper, "Resources")).toBe(true)
    })
})

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {flushPromises} from "@vue/test-utils"
import {KsSideBarSection} from "@kestra-io/design-system"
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
    {id: "catalog", title: "Catalog", defaultCollapsed: false, child: [{id: "apps", title: "Apps", href: "/apps"}]},
    {id: "admin", title: "Admin", child: [{id: "iam", title: "IAM", href: "/iam"}]},
]

const goTo = async (path: string) => {
    Object.assign(route, {fullPath: path, path, name: path.slice(1)})
    await flushPromises()
}

const mountSideBar = async () => {
    const wrapper = i18nMount(SideBar, {
        attachTo: document.body,
        props: {menu},
        global: {stubs: {SidebarCustomizeModal: true, BookmarkLinkList: true}},
    })
    await flushPromises()

    const collapsed = () => Object.fromEntries(
        wrapper.findAllComponents(KsSideBarSection).map((section) => [section.props("title"), section.props("collapsed")]),
    )

    return {wrapper, collapsed}
}

describe("SideBar section collapse", () => {
    beforeEach(async () => {
        setActivePinia(createPinia())
        vi.stubGlobal("matchMedia", (query: string) => ({
            matches: false,
            media: query,
            addEventListener: vi.fn(),
            removeEventListener: vi.fn(),
            addListener: vi.fn(),
            removeListener: vi.fn(),
        }))
        await goTo("/flows")
    })

    afterEach(() => {
        vi.unstubAllGlobals()
        document.body.innerHTML = ""
        localStorage.clear()
    })

    it("opens the section of the current page and the ones that ask to start open", async () => {
        const {wrapper, collapsed} = await mountSideBar()

        expect(collapsed()).toEqual({Workspace: false, Catalog: false, Admin: true})

        wrapper.unmount()
    })

    it("keeps a section the user closed, even one that starts open", async () => {
        localStorage.setItem("menuSectionsCollapsed", JSON.stringify({catalog: true}))
        setActivePinia(createPinia())
        const {wrapper, collapsed} = await mountSideBar()

        expect(collapsed().Catalog).toBe(true)

        wrapper.unmount()
    })

    it("shows a section the user closed as open while they are on one of its pages, and closed again once they leave it", async () => {
        localStorage.setItem("menuSectionsCollapsed", JSON.stringify({admin: true}))
        setActivePinia(createPinia())
        const {wrapper, collapsed} = await mountSideBar()

        await goTo("/iam")

        expect(collapsed().Admin).toBe(false)
        expect(JSON.parse(localStorage.getItem("menuSectionsCollapsed")!)).toEqual({admin: true})

        await goTo("/flows")

        expect(collapsed().Admin).toBe(true)

        wrapper.unmount()
    })

    it("leaves a section the user closed alone when they come back to it through a page of no section", async () => {
        localStorage.setItem("menuSectionsCollapsed", JSON.stringify({workspace: true}))
        setActivePinia(createPinia())
        const {wrapper, collapsed} = await mountSideBar()

        await goTo("/settings")
        await goTo("/flows")

        expect(collapsed().Workspace).toBe(true)

        wrapper.unmount()
    })

    it("leaves a section the user closed alone when the menu changes under the current page", async () => {
        localStorage.setItem("menuSectionsCollapsed", JSON.stringify({admin: true}))
        setActivePinia(createPinia())
        const {wrapper, collapsed} = await mountSideBar()

        await wrapper.setProps({menu: [
            {id: "catalog", title: "Catalog", child: [{id: "apps", title: "Apps", href: "/apps"}]},
            {id: "admin", title: "Admin", child: [{id: "flows", title: "Flows", href: "/flows"}]},
        ]})
        await flushPromises()

        expect(collapsed().Admin).toBe(true)

        wrapper.unmount()
    })

    it("closes a section shown open for the current page when the user closes it by hand", async () => {
        localStorage.setItem("menuSectionsCollapsed", JSON.stringify({admin: true}))
        setActivePinia(createPinia())
        const {wrapper, collapsed} = await mountSideBar()
        await goTo("/iam")

        wrapper.findAllComponents(KsSideBarSection)[2].vm.$emit("update:collapsed", true)
        await flushPromises()

        expect(collapsed().Admin).toBe(true)

        wrapper.unmount()
    })

    it("leaves the current section closed when the user closes it while on one of its pages", async () => {
        const {wrapper, collapsed} = await mountSideBar()

        wrapper.findAllComponents(KsSideBarSection)[0].vm.$emit("update:collapsed", true)
        await flushPromises()

        expect(collapsed().Workspace).toBe(true)

        wrapper.unmount()
    })
})

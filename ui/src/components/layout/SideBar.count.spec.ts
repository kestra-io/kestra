import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {flushPromises} from "@vue/test-utils"
import {KsBadge} from "@kestra-io/design-system"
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

const mountWith = async (approvals: {count?: number}) => {
    const wrapper = i18nMount(SideBar, {
        attachTo: document.body,
        props: {
            menu: [{
                id: "workspace",
                title: "Workspace",
                child: [
                    {id: "flows", title: "Flows", href: "/flows"},
                    {id: "approvals", title: "Approvals", href: "/approvals", ...approvals},
                ],
            }],
        },
        global: {stubs: {SidebarCustomizeModal: true, BookmarkLinkList: true}},
    })
    await flushPromises()
    return wrapper
}

describe("SideBar item count", () => {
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

    it("shows the count of an item next to its title, capped at 99", async () => {
        const wrapper = await mountWith({count: 120})

        const badges = wrapper.findAllComponents(KsBadge)
        expect(badges).toHaveLength(1)
        expect(badges[0].text()).toBe("99+")

        wrapper.unmount()
    })

    it("shows no count for an item that has none or has zero", async () => {
        const none = await mountWith({})
        expect(none.findAllComponents(KsBadge)).toHaveLength(0)
        none.unmount()

        const zero = await mountWith({count: 0})
        expect(zero.findAllComponents(KsBadge)).toHaveLength(0)
        zero.unmount()
    })
})

import {afterEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {i18nMount} from "../../../tests/unit/i18nMount"
import BasicSettings from "./BasicSettings.vue"

const success = vi.fn()

vi.mock("../../utils/toast", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../utils/toast")>(),
    useToast: () => ({success}),
}))

vi.mock("override/stores/namespaces", () => ({
    useNamespacesStore: () => ({autocomplete: [], loadAutocomplete: vi.fn()}),
}))

const leftMenu = vi.hoisted(() => ({menu: [] as Array<{title: string; child?: Array<{title: string}>}>}))

vi.mock("override/components/useLeftMenu", () => ({
    useLeftMenu: () => leftMenu,
}))

vi.mock("../../composables/useRouteContext", () => ({default: () => {}}))

describe("BasicSettings", () => {
    afterEach(() => {
        leftMenu.menu = []
        localStorage.clear()
        success.mockReset()
    })

    it("should not save the default namespace when the page opens without one", async () => {
        const pinia = createPinia()
        setActivePinia(pinia)

        i18nMount(BasicSettings, {
            global: {
                plugins: [pinia],
                stubs: {TopNavBar: true, SidebarCustomizeModal: true, KsEditor: {template: "<div />"}},
            },
        })
        await flushPromises()

        expect(success).not.toHaveBeenCalled()
    })

    const mountedText = async () => {
        const pinia = createPinia()
        setActivePinia(pinia)
        const wrapper = i18nMount(BasicSettings, {
            global: {
                plugins: [pinia],
                stubs: {TopNavBar: true, SidebarCustomizeModal: true, KsEditor: {template: "<div />"}},
            },
        })
        await flushPromises()
        return wrapper.text()
    }

    it("offers to customize the sidebar when the menu has a section to reorder", async () => {
        leftMenu.menu = [{title: "Workspace", child: [{title: "Flows"}]}]

        expect(await mountedText()).toContain("customize sidebar")
    })

    it("leaves the sidebar block out when the menu has no section", async () => {
        leftMenu.menu = [{title: "Catalog"}, {title: "Requests"}]

        expect(await mountedText()).not.toContain("customize sidebar")
    })
})

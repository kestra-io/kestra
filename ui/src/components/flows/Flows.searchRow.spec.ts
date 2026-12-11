import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {reactive} from "vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

const route = reactive({
    name: "flows/list",
    params: {tenant: "main"} as Record<string, string>,
    query: {q: "demo"} as Record<string, string>,
    meta: {},
})

vi.mock("vue-router", async (importOriginal) => ({
    ...(await importOriginal<typeof import("vue-router")>()),
    useRoute: () => route,
    useRouter: () => ({push: vi.fn(), replace: vi.fn(), resolve: vi.fn(() => ({href: "/flows/search"}))}),
}))

import Flows from "./Flows.vue"

describe("Flows search row", () => {
    let originalTitle: string

    beforeEach(() => {
        originalTitle = document.title
        setActivePinia(createPinia())
    })

    afterEach(() => {
        document.title = originalTitle
    })

    it("shows the matched flows line without an icon", () => {
        const wrapper = i18nMount(Flows, {
            global: {
                plugins: [createPinia()],
                stubs: {
                    TopNavBar: true,
                    KSFilter: true,
                    KsDataTable: {template: "<div><slot name=\"top\" /></div>"},
                },
            },
        })

        const row = wrapper.find(".source-row")
        expect(row.exists()).toBe(true)
        expect(row.text()).toContain("flows_matched_query")
        expect(row.findComponent({name: "KsIcon"}).exists()).toBe(false)
    })
})

import {describe, it, expect, afterAll, beforeAll, vi} from "vitest"

vi.mock("vue-router", () => ({
    useRoute: () => ({name: "home"}),
}))

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({user: {isAllowed: () => true}}),
}))

const miscConfigs = vi.hoisted(() => ({edition: "EE"}))

vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({configs: miscConfigs}),
}))

vi.mock("../../../stores/dashboard", () => ({
    useDashboardStore: () => ({list: async () => ({results: []}), saveDefaults: vi.fn(), delete: vi.fn()}),
}))

vi.mock("../../../utils/toast", () => ({
    useToast: () => ({confirm: vi.fn(), deleted: vi.fn()}),
}))

import Header from "./Header.vue"
import TopNavBar from "../../layout/TopNavBar.vue"
import {i18nShallowMount} from "../../../../tests/unit/i18nMount"

const bookmarkLabelOf = (dashboard: Record<string, unknown>) => {
    const wrapper = i18nShallowMount(Header, {props: {dashboard}})
    const bookmarkLabel = wrapper.findComponent(TopNavBar).props("bookmarkLabel")
    wrapper.unmount()
    return bookmarkLabel
}

describe("dashboard Header bookmark label", () => {
    let originalTitle: string

    beforeAll(() => {
        originalTitle = document.title
    })

    afterAll(() => {
        document.title = originalTitle
    })

    it("should name the section and the default dashboard with translated parts", () => {
        expect(bookmarkLabelOf({id: "default", title: "", deleted: false, charts: []}))
            .toEqual([{key: "dashboards.labels.plural"}, {key: "dashboards.default"}])
    })

    it("should keep the title of a custom dashboard as plain text", () => {
        expect(bookmarkLabelOf({id: "sales", title: "Sales KPIs", deleted: false, charts: []}))
            .toEqual([{key: "dashboards.labels.plural"}, "Sales KPIs"])
    })
})

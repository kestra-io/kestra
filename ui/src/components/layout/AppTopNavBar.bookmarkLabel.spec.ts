import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {mount} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {createI18n} from "vue-i18n"

vi.mock("vue-router", () => ({
    useRoute: () => ({
        fullPath: "/main/dashboards/dash1/edit",
        name: "dashboards/update",
        meta: {},
        params: {},
        query: {},
    }),
    useRouter: () => ({
        resolve: vi.fn(() => ({name: "resolved"})),
        push: vi.fn(),
    }),
}))

vi.mock("./GlobalSearch.vue", () => ({
    default: {name: "GlobalSearch", template: "<div />"},
}))


vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({contextInfoBarOpenTab: "", lastContextTab: ""}),
}))

vi.mock("override/components/useLeftMenu", () => ({
    useLeftMenu: () => ({menu: {value: []}}),
}))

import AppTopNavBar from "./AppTopNavBar.vue"
import {useTopNavStore} from "../../stores/topNav"
import {useBookmarksStore} from "../../stores/bookmarks"

const i18n = createI18n({
    legacy: false,
    locale: "en",
    messages: {en: {dashboards: {labels: {plural: "Dashboards"}}}},
})

const KsTopNavBarStub = {name: "KsTopNavBar", template: "<div><slot name=\"search\" /></div>"}

const starCurrentPage = () => {
    const wrapper = mount(AppTopNavBar, {
        global: {plugins: [i18n], stubs: {KsTopNavBar: KsTopNavBarStub}},
    })
    wrapper.findComponent(KsTopNavBarStub).vm.$emit("star-click")
    return useBookmarksStore().pages
}

describe("AppTopNavBar favourite label", () => {
    beforeEach(() => {
        localStorage.removeItem("starred.bookmarks")
        setActivePinia(createPinia())
    })

    afterEach(() => {
        localStorage.removeItem("starred.bookmarks")
    })

    it("uses the page provided bookmark label when there is one", () => {
        const topNavStore = useTopNavStore()
        topNavStore.title = "dash1"
        topNavStore.breadcrumb = [{label: "Edit Dashboard"}]
        topNavStore.bookmarkLabel = "dash1"

        expect(starCurrentPage()).toEqual([{path: "/main/dashboards/dash1/edit", label: "dash1", custom: false}])
    })

    it("falls back to the breadcrumb and title pair without a bookmark label", () => {
        const topNavStore = useTopNavStore()
        topNavStore.title = "dash1"
        topNavStore.breadcrumb = [{label: "Edit Dashboard"}]

        expect(starCurrentPage()).toEqual([{path: "/main/dashboards/dash1/edit", label: "Edit Dashboard: dash1", custom: false}])
    })

    it("falls back to the title alone without a breadcrumb", () => {
        useTopNavStore().title = "Executions"

        expect(starCurrentPage()).toEqual([{path: "/main/dashboards/dash1/edit", label: "Executions", custom: false}])
    })

    it("keeps the label parts of a page that describes its label with translated words", () => {
        const topNavStore = useTopNavStore()
        topNavStore.title = "Ops"
        topNavStore.bookmarkLabel = [{key: "dashboards.labels.plural"}, "Ops"]

        expect(starCurrentPage()).toEqual([{
            path: "/main/dashboards/dash1/edit",
            label: "Dashboards: Ops",
            labelParts: [{key: "dashboards.labels.plural"}, "Ops"],
            custom: false,
        }])
    })
})

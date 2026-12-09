import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import KestraDesignSystem from "@kestra-io/design-system"
import MultiPanelGenericEditorView from "./MultiPanelGenericEditorView.vue"
import type {EditorElement, Tab} from "../utils/multiPanelTypes"
import {i18nMount} from "../../tests/unit/i18nMount"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "flow"}),
    useRouter: () => ({replace: vi.fn(), push: vi.fn()}),
}))

vi.mock("./MultiPanelTabs.vue", () => ({
    default: {template: "<div />", props: ["modelValue"]},
}))

vi.mock("./MultiPanelEditorTabs.vue", () => ({
    default: {
        template: "<div><slot /></div>",
        props: ["tabs", "openTabs", "shownTabs"],
        emits: ["update:tabs"],
    },
}))

const globalConfig = {
    plugins: [KestraDesignSystem],
}

function makeElement(uid: string, extra: Partial<EditorElement> = {}): EditorElement {
    const tab: Tab = {uid, button: {label: uid, icon: {template: "<span/>"}}, component: {template: "<div/>"}}
    return {...tab, ...extra, deserialize: (v: string) => v === uid ? tab : undefined}
}

const placementElements = [
    makeElement("code", {main: true}),
    makeElement("nocode", {main: true}),
    makeElement("doc"),
    makeElement("blueprints"),
]

function mountPlacement(defaultActiveTabs: string[]) {
    return i18nMount(MultiPanelGenericEditorView, {
        global: globalConfig,
        props: {editorElements: placementElements, defaultActiveTabs},
    })
}

function layout(wrapper: ReturnType<typeof mountPlacement>) {
    return wrapper.vm.panels.map(p => ({tabs: p.tabs.map(t => t.uid), active: p.activeTab.uid}))
}

describe("MultiPanelGenericEditorView view placement", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        localStorage.clear()
    })

    afterEach(() => {
        localStorage.clear()
    })

    test("opens a main view as a tab of the main panel and a companion in the panel beside it", () => {
        const wrapper = mountPlacement(["code", "doc"])

        wrapper.vm.setTabValue("nocode")
        wrapper.vm.setTabValue("blueprints")

        expect(layout(wrapper)).toEqual([
            {tabs: ["code", "nocode"], active: "nocode"},
            {tabs: ["doc", "blueprints"], active: "blueprints"},
        ])
    })

    test("opens a second panel for the first companion when only one panel is open", () => {
        const wrapper = mountPlacement(["code"])

        wrapper.vm.setTabValue("doc")
        wrapper.vm.setTabValue("blueprints")

        expect(layout(wrapper)).toEqual([
            {tabs: ["code"], active: "code"},
            {tabs: ["doc", "blueprints"], active: "blueprints"},
        ])
    })

    test("keeps one panel per view and closes an open view when no element is main", () => {
        const wrapper = i18nMount(MultiPanelGenericEditorView, {
            global: globalConfig,
            props: {editorElements: [makeElement("code"), makeElement("doc"), makeElement("blueprints")], defaultActiveTabs: ["code", "doc"]},
        })

        wrapper.vm.setTabValue("blueprints")
        wrapper.vm.setTabValue("code")

        expect(wrapper.vm.panels.map(p => p.tabs.map(t => t.uid))).toEqual([[], ["doc"], ["blueprints"]])
    })

    test("focuses an open view hidden behind another tab of its panel", () => {
        const wrapper = mountPlacement(["code", "doc"])
        wrapper.vm.setTabValue("nocode")

        wrapper.vm.setTabValue("code")

        expect(layout(wrapper)[0]).toEqual({tabs: ["code", "nocode"], active: "code"})
    })

    test("closes an open view that is already shown in its panel", () => {
        const wrapper = mountPlacement(["code", "doc"])
        wrapper.vm.setTabValue("nocode")

        wrapper.vm.setTabValue("nocode")

        expect(layout(wrapper)[0]).toEqual({tabs: ["code"], active: "code"})
    })
})

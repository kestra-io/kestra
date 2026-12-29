import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {markRaw} from "vue"
import KestraDesignSystem, {KsMessageBox} from "@kestra-io/design-system"
import MultiPanelGenericEditorView from "./MultiPanelGenericEditorView.vue"
import MultiPanelEditorTabs from "./MultiPanelEditorTabs.vue"
import type {EditorElement, Tab, TabLive} from "../utils/multiPanelTypes"
import {i18nMount} from "../../tests/unit/i18nMount"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "flow"}),
    useRouter: () => ({replace: vi.fn(), push: vi.fn()}),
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

const IconStub = markRaw({template: "<span/>"})
const PaneStub = markRaw({template: "<div/>"})

function makeElement(uid: string, extra: Partial<EditorElement> = {}): EditorElement {
    const tab: Tab = {uid, button: {label: uid, icon: IconStub}, component: PaneStub}
    return {...tab, ...extra, deserialize: (v: string) => v === uid ? {...tab} : undefined}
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
        vi.restoreAllMocks()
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

    test("keeps one panel per view and closes an open view when no element is main", async () => {
        const wrapper = i18nMount(MultiPanelGenericEditorView, {
            global: globalConfig,
            props: {editorElements: [makeElement("code"), makeElement("doc"), makeElement("blueprints")], defaultActiveTabs: ["code", "doc"]},
        })

        wrapper.vm.setTabValue("blueprints")
        await wrapper.vm.$nextTick()
        wrapper.vm.setTabValue("code")
        await wrapper.vm.$nextTick()

        expect(layout(wrapper)).toEqual([
            {tabs: ["doc"], active: "doc"},
            {tabs: ["blueprints"], active: "blueprints"},
        ])
    })

    test("confirms discarding changes before closing a shown dirty tab from the top bar", async () => {
        const confirm = vi.spyOn(KsMessageBox, "confirm")
            .mockRejectedValueOnce("cancel")
            .mockResolvedValueOnce("confirm" as Awaited<ReturnType<typeof KsMessageBox.confirm>>)
        const wrapper = mountPlacement(["code", "doc"])
        const tab: TabLive = wrapper.vm.panels[0].tabs[0]
        tab.dirty = true
        tab.confirmDiscardOnClose = true
        const topBar = wrapper.getComponent(MultiPanelEditorTabs)

        topBar.vm.$emit("update:tabs", "code")
        await flushPromises()

        expect(confirm).toHaveBeenCalledTimes(1)
        expect(wrapper.vm.openTabs).toEqual(["code", "doc"])
        expect(wrapper.emitted("remove-tab")).toBeUndefined()

        topBar.vm.$emit("update:tabs", "code")
        await flushPromises()

        expect(confirm).toHaveBeenCalledTimes(2)
        expect(wrapper.vm.openTabs).toEqual(["doc"])
        expect(wrapper.emitted("remove-tab")).toEqual([["code"]])
    })

    test("closes an unguarded dirty tab from the top bar without prompting", async () => {
        const confirm = vi.spyOn(KsMessageBox, "confirm")
        const wrapper = mountPlacement(["code", "doc"])
        const tab: TabLive = wrapper.vm.panels[0].tabs[0]
        tab.dirty = true
        const topBar = wrapper.getComponent(MultiPanelEditorTabs)

        topBar.vm.$emit("update:tabs", "code")
        await flushPromises()

        expect(confirm).not.toHaveBeenCalled()
        expect(wrapper.vm.openTabs).toEqual(["doc"])
        expect(wrapper.emitted("remove-tab")).toEqual([["code"]])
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

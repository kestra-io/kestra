import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {markRaw, nextTick} from "vue"
import {createPinia, setActivePinia} from "pinia"
import KestraDesignSystem, {KsMessageBox} from "@kestra-io/design-system"
import MultiPanelGenericEditorView from "./MultiPanelGenericEditorView.vue"
import type {EditorElement, Tab, TabLive} from "../utils/multiPanelTypes"
import {i18nMount} from "../../tests/unit/i18nMount"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "flow"}),
    useRouter: () => ({replace: vi.fn(), push: vi.fn()}),
}))

const IconStub = markRaw({template: "<span />"})
const PaneStub = markRaw({template: "<div />"})

function makeElement(uid: string, extra: Partial<EditorElement> = {}): EditorElement {
    const tab: Tab = {uid, button: {label: uid, icon: IconStub}, component: PaneStub}
    return {...tab, ...extra, deserialize: (value: string) => value === uid ? {...tab} : undefined}
}

const editorElements = [
    makeElement("code"),
    makeElement("topology"),
    makeElement("files", {prepend: true}),
]

function mountEditor(defaultActiveTabs = ["code", "topology"]) {
    return i18nMount(MultiPanelGenericEditorView, {
        global: {plugins: [KestraDesignSystem]},
        props: {editorElements, defaultActiveTabs},
    })
}

const visibleTabs = (wrapper: ReturnType<typeof mountEditor>) =>
    wrapper.findAll(".editor-tabs-container .editor-tab .tab-title").map(t => t.text())

const headerButton = (wrapper: ReturnType<typeof mountEditor>, label: string) =>
    wrapper.findAll(".tabs-wrapper .tabs > button").find(b => b.text() === label)!

async function maximizeFirstPanel(wrapper: ReturnType<typeof mountEditor>) {
    await wrapper.find("[data-test='panel-maximize']").trigger("click")
    expect(visibleTabs(wrapper)).toEqual(["code"])
}

describe("MultiPanelGenericEditorView with a maximized panel", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        localStorage.clear()
    })

    afterEach(() => {
        localStorage.clear()
        vi.restoreAllMocks()
    })

    test("opening a closed tab from the header leaves fullscreen so the new panel is visible", async () => {
        // Given
        const wrapper = mountEditor(["code"])
        await maximizeFirstPanel(wrapper)

        // When
        await headerButton(wrapper, "topology").trigger("click")
        await nextTick()

        // Then
        expect(visibleTabs(wrapper)).toEqual(["code", "topology"])
    })

    test("opening a tab that is prepended does not swap the maximized panel", async () => {
        // Given
        const wrapper = mountEditor(["code"])
        await maximizeFirstPanel(wrapper)

        // When
        await headerButton(wrapper, "files").trigger("click")
        await nextTick()

        // Then
        expect(visibleTabs(wrapper)).toEqual(["files", "code"])
    })

    test("closing a tab hidden behind the maximized panel leaves fullscreen to show the outcome", async () => {
        // Given
        const wrapper = mountEditor()
        await maximizeFirstPanel(wrapper)

        // When
        await headerButton(wrapper, "topology").trigger("click")
        await nextTick()

        // Then
        expect(visibleTabs(wrapper)).toEqual(["code"])
        expect(wrapper.find(".panel-maximized").exists()).toBe(false)
    })

    test("closing a tab in a panel before the maximized one leaves fullscreen instead of shifting it", async () => {
        // Given
        const wrapper = mountEditor(["code", "topology", "files"])
        await wrapper.findAll("[data-test='panel-maximize']")[1].trigger("click")
        expect(visibleTabs(wrapper)).toEqual(["topology"])

        // When
        await headerButton(wrapper, "code").trigger("click")
        await nextTick()

        // Then
        expect(wrapper.find(".panel-maximized").exists()).toBe(false)
        expect(visibleTabs(wrapper)).toEqual(["topology", "files"])
    })

    test("canceling a dirty tab close from the header keeps the current panel maximized", async () => {
        const confirm = vi.spyOn(KsMessageBox, "confirm").mockRejectedValueOnce("cancel")
        const wrapper = mountEditor()
        const hiddenTab: TabLive = wrapper.vm.panels[1].tabs[0]
        hiddenTab.dirty = true
        hiddenTab.confirmDiscardOnClose = true
        await maximizeFirstPanel(wrapper)

        await headerButton(wrapper, "topology").trigger("click")
        await flushPromises()

        expect(confirm).toHaveBeenCalledTimes(1)
        expect(wrapper.vm.openTabs).toEqual(["code", "topology"])
        expect(wrapper.get("[data-test='panel-maximize']").attributes("aria-pressed")).toBe("true")
        expect(visibleTabs(wrapper)).toEqual(["code"])
    })

    test("focusing a tab hidden behind the maximized panel leaves fullscreen and shows it", async () => {
        // Given
        const wrapper = mountEditor()
        await maximizeFirstPanel(wrapper)

        // When
        wrapper.vm.focusTab("topology")
        await nextTick()

        // Then
        expect(wrapper.find(".panel-maximized").exists()).toBe(false)
        expect(visibleTabs(wrapper)).toEqual(["code", "topology"])
    })

    test("focusing the tab of the maximized panel keeps fullscreen", async () => {
        // Given
        const wrapper = mountEditor()
        await maximizeFirstPanel(wrapper)

        // When
        wrapper.vm.focusTab("code")
        await nextTick()

        // Then
        expect(wrapper.find(".panel-maximized").exists()).toBe(true)
        expect(visibleTabs(wrapper)).toEqual(["code"])
    })

    test("clicking a main-view tab hidden behind the maximized panel brings it to the front", async () => {
        // Given
        const wrapper = i18nMount(MultiPanelGenericEditorView, {
            global: {plugins: [KestraDesignSystem]},
            props: {editorElements: [makeElement("code", {main: true}), makeElement("topology")], defaultActiveTabs: ["code", "topology"]},
        })
        await maximizeFirstPanel(wrapper)

        // When
        await headerButton(wrapper, "topology").trigger("click")
        await nextTick()

        // Then
        expect(wrapper.find(".panel-maximized").exists()).toBe(false)
        expect(visibleTabs(wrapper)).toEqual(["code", "topology"])
    })

    test("marks each header button as shown, hidden behind the maximized panel, or closed", async () => {
        // Given
        const wrapper = mountEditor()

        // When
        await maximizeFirstPanel(wrapper)

        // Then
        const states = Object.fromEntries(["code", "topology", "files"]
            .map(label => [label, headerButton(wrapper, label).attributes("data-panel-state")]))
        expect(states).toEqual({code: "shown", topology: "hidden", files: "closed"})
    })
})

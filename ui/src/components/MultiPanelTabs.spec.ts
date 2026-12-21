import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {markRaw, ref} from "vue"
import KestraDesignSystem, {KsMessageBox} from "@kestra-io/design-system"
import MultiPanelTabs from "./MultiPanelTabs.vue"
import type {Panel, TabLive} from "../utils/multiPanelTypes"
import {i18nMount} from "../../tests/unit/i18nMount"

const splitterWidth = ref(0)

vi.mock("@vueuse/core", async (importOriginal) => ({
    ...await importOriginal<typeof import("@vueuse/core")>(),
    useElementSize: () => ({width: splitterWidth, height: ref(0)}),
}))

const IconStub = markRaw({template: "<span class='icon-stub' />"})
const PaneStub = markRaw({name: "PaneStub", template: "<div class='pane-stub' />"})

function makePanel(uid: string, dirty = false, confirmDiscardOnClose = dirty): Panel<TabLive> {
    const tab = {uid, button: {label: uid, icon: IconStub}, component: PaneStub, dirty, confirmDiscardOnClose}
    return {tabs: [tab], activeTab: tab, size: 50}
}

const globalConfig = {
    plugins: [KestraDesignSystem],
}

function mountTabs(modelValue = [makePanel("a"), makePanel("b")]) {
    return i18nMount(MultiPanelTabs, {
        global: globalConfig,
        props: {modelValue},
    })
}

describe("MultiPanelTabs maximize", () => {
    beforeEach(() => setActivePinia(createPinia()))

    test("shows a maximize toggle with an accessible label on every panel", () => {
        const wrapper = mountTabs()
        const buttons = wrapper.findAll("[data-test='panel-maximize']")

        expect(buttons.length).toBe(2)
        expect(buttons[0].attributes("aria-label")).toBeTruthy()
    })

    test("maximizing a panel renders only that panel and hides the others", async () => {
        const wrapper = mountTabs()
        expect(wrapper.findAll(".content-panel").length).toBe(2)

        await wrapper.findAll("[data-test='panel-maximize']")[0].trigger("click")

        expect(wrapper.findAll(".content-panel").length).toBe(1)
        expect(wrapper.find("[data-test='panel-maximize']").attributes("aria-pressed")).toBe("true")
    })

    test("toggling the same panel restores all panels", async () => {
        const wrapper = mountTabs()
        const maximize = () => wrapper.find("[data-test='panel-maximize']")

        await maximize().trigger("click")
        expect(wrapper.findAll(".content-panel").length).toBe(1)

        await maximize().trigger("click")
        expect(wrapper.findAll(".content-panel").length).toBe(2)
        expect(maximize().attributes("aria-pressed")).toBe("false")
    })

    test("closing the maximized panel's last tab drops maximize instead of moving it to another panel", async () => {
        const wrapper = i18nMount(MultiPanelTabs, {
            global: globalConfig,
            props: {modelValue: [makePanel("a"), makePanel("b"), makePanel("c")]},
        })

        // Maximize the middle panel
        await wrapper.findAll("[data-test='panel-maximize']")[1].trigger("click")
        expect(wrapper.findAll(".content-panel").length).toBe(1)

        // Empty that panel's tabs — the zero-tab watch removes it and indices shift
        const vm = wrapper.vm as unknown as {panels: {tabs: unknown[]}[]}
        vm.panels[1].tabs.splice(0)
        await wrapper.vm.$nextTick()
        await wrapper.vm.$nextTick()

        // Maximize must be dropped, not silently reassigned to the shifted panel
        expect(wrapper.findAll(".content-panel").length).toBe(2)
        expect(wrapper.find("[data-test='panel-maximize'][aria-pressed='true']").exists()).toBe(false)
    })

    test("activating a tab in a hidden panel exits fullscreen so the tab is shown", async () => {
        const second = makePanel("b")
        const other = {uid: "c", button: {label: "c", icon: IconStub}, component: PaneStub}
        second.tabs.push(other)
        const wrapper = i18nMount(MultiPanelTabs, {
            global: globalConfig,
            props: {modelValue: [makePanel("a"), second]},
        })
        await wrapper.findAll("[data-test='panel-maximize']")[0].trigger("click")

        const vm = wrapper.vm as unknown as {panels: {activeTab: unknown}[]}
        vm.panels[1].activeTab = other
        await wrapper.vm.$nextTick()

        expect(wrapper.findAll(".content-panel").length).toBe(2)
    })
})

describe("MultiPanelTabs close", () => {
    beforeEach(() => setActivePinia(createPinia()))
    afterEach(() => vi.restoreAllMocks())

    function mockCloseConfirmation() {
        type Confirmation = Awaited<ReturnType<typeof KsMessageBox.confirm>>
        let accept!: () => void
        let cancel!: () => void
        const pending = new Promise<Confirmation>((resolve, reject) => {
            accept = () => resolve("confirm" as Confirmation)
            cancel = () => reject("cancel")
        })
        const confirm = vi.spyOn(KsMessageBox, "confirm").mockReturnValue(pending)
        return {confirm, accept, cancel}
    }

    test("closes a clean tab with X without prompting", async () => {
        const confirm = vi.spyOn(KsMessageBox, "confirm")
        const wrapper = mountTabs()

        await wrapper.get("[data-tab-id='a'] [data-test='tab-close']").trigger("click")

        expect(confirm).not.toHaveBeenCalled()
        expect(wrapper.find("[data-tab-id='a']").exists()).toBe(false)
        expect(wrapper.emitted("removeTab")).toEqual([["a"]])
    })

    test.each([
        {action: "X", confirmed: true},
        {action: "X", confirmed: false},
        {action: "middle-click", confirmed: true},
        {action: "middle-click", confirmed: false},
    ])("handles $action on a dirty tab with confirmation $confirmed", async ({action, confirmed}) => {
        const {confirm, accept, cancel} = mockCloseConfirmation()
        const wrapper = mountTabs([makePanel("a", true), makePanel("b")])
        const tab = wrapper.get("[data-tab-id='a']")

        if (action === "X") {
            await tab.get("[data-test='tab-close']").trigger("click")
        } else {
            await tab.trigger("mouseup", {button: 1})
        }

        expect(confirm).toHaveBeenCalledTimes(1)
        expect(wrapper.get("[data-tab-id='a']").find("[data-test='tab-dirty']").exists()).toBe(true)
        expect(wrapper.emitted("removeTab")).toBeUndefined()

        if (confirmed) accept()
        else cancel()
        await flushPromises()

        expect(wrapper.find("[data-tab-id='a']").exists()).toBe(!confirmed)
        expect(wrapper.find("[data-tab-id='b']").exists()).toBe(true)
        expect(wrapper.emitted("removeTab")).toEqual(confirmed ? [["a"]] : undefined)
    })

    test.each(["X", "middle-click"] as const)("closes an unguarded dirty tab via %s without prompting", async (action) => {
        const confirm = vi.spyOn(KsMessageBox, "confirm")
        const wrapper = mountTabs([makePanel("a", true, false), makePanel("b")])
        const tab = wrapper.get("[data-tab-id='a']")
        expect(tab.find("[data-test='tab-dirty']").exists()).toBe(true)

        if (action === "X") {
            await tab.get("[data-test='tab-close']").trigger("click")
        } else {
            await tab.trigger("mouseup", {button: 1})
        }

        expect(confirm).not.toHaveBeenCalled()
        expect(wrapper.find("[data-tab-id='a']").exists()).toBe(false)
        expect(wrapper.emitted("removeTab")).toEqual([["a"]])
    })

    function mountBulkClose(confirmDiscardOnClose = true) {
        const first = makePanel("a", true, confirmDiscardOnClose)
        first.tabs.push(makePanel("b", true, confirmDiscardOnClose).activeTab)
        return i18nMount(MultiPanelTabs, {
            global: {
                ...globalConfig,
                stubs: {
                    KsDropdown: {template: "<div><slot name='dropdown' /></div>"},
                    KsDropdownMenu: {template: "<div><slot /></div>"},
                    KsDropdownItem: {template: "<button><slot /></button>"},
                },
            },
            props: {modelValue: [first, makePanel("c", true, confirmDiscardOnClose)]},
        })
    }

    test.each([
        {action: "close_all_tabs", remaining: ["c"]},
        {action: "close_all_panels", remaining: []},
    ])("closes unguarded dirty tabs via $action without prompting", async ({action, remaining}) => {
        const confirm = vi.spyOn(KsMessageBox, "confirm")
        const wrapper = mountBulkClose(false)

        await wrapper.findAll("button").find(button => button.text() === `multi_panel_editor.${action}`)!.trigger("click")

        expect(confirm).not.toHaveBeenCalled()
        expect(wrapper.findAll("[role='tab']").map(tab => tab.attributes("data-tab-id"))).toEqual(remaining)
    })

    test.each([
        {action: "close_all_tabs", confirmed: true, remaining: ["c"]},
        {action: "close_all_tabs", confirmed: false, remaining: ["a", "b", "c"]},
        {action: "close_all_panels", confirmed: true, remaining: []},
        {action: "close_all_panels", confirmed: false, remaining: ["a", "b", "c"]},
    ])("prompts once for $action with confirmation $confirmed", async ({action, confirmed, remaining}) => {
        const {confirm, accept, cancel} = mockCloseConfirmation()
        const wrapper = mountBulkClose()
        const openTabs = () => wrapper.findAll("[role='tab']").map(tab => tab.attributes("data-tab-id"))

        await wrapper.findAll("button").find(button => button.text() === `multi_panel_editor.${action}`)!.trigger("click")

        expect(confirm).toHaveBeenCalledTimes(1)
        expect(openTabs()).toEqual(["a", "b", "c"])

        if (confirmed) accept()
        else cancel()
        await flushPromises()

        expect(openTabs()).toEqual(remaining)
        expect(confirm).toHaveBeenCalledTimes(1)
    })

    test("closes the original tab after its panel moves", async () => {
        const {accept} = mockCloseConfirmation()
        const first = makePanel("a", true)
        const second = makePanel("b")
        const wrapper = mountTabs([first, second])
        await wrapper.get("[data-tab-id='a'] [data-test='tab-close']").trigger("click")
        await wrapper.setProps({modelValue: [second, first]})

        accept()
        await flushPromises()

        expect(wrapper.findAll("[role='tab']").map(tab => tab.attributes("data-tab-id"))).toEqual(["b"])
    })

    test.each([
        {action: "close_all_tabs", remaining: ["d", "c"]},
        {action: "close_all_panels", remaining: ["d"]},
    ])("keeps clean tabs opened during $action confirmation", async ({action, remaining}) => {
        const {accept} = mockCloseConfirmation()
        const wrapper = mountBulkClose()
        await wrapper.findAll("button").find(button => button.text() === `multi_panel_editor.${action}`)!.trigger("click")
        wrapper.props("modelValue")[0].tabs.push(makePanel("d").activeTab)

        accept()
        await flushPromises()

        expect(wrapper.findAll("[role='tab']").map(tab => tab.attributes("data-tab-id"))).toEqual(remaining)
    })

    test("keeps a tab that becomes dirty while bulk confirmation is open", async () => {
        const {accept} = mockCloseConfirmation()
        const wrapper = mountBulkClose()
        const newlyDirtyTab = wrapper.props("modelValue")[1].tabs[0]
        newlyDirtyTab.dirty = false
        await wrapper.findAll("button").find(button => button.text() === "multi_panel_editor.close_all_panels")!.trigger("click")
        newlyDirtyTab.dirty = true

        accept()
        await flushPromises()

        expect(wrapper.findAll("[role='tab']").map(tab => tab.attributes("data-tab-id"))).toEqual(["c"])
    })
})

describe("MultiPanelTabs split", () => {
    beforeEach(() => setActivePinia(createPinia()))

    function mountWithTwoTabs() {
        const first = makePanel("a")
        const second = {uid: "c", button: {label: "c", icon: IconStub}, component: PaneStub}
        first.tabs.push(second)
        return i18nMount(MultiPanelTabs, {
            global: globalConfig,
            props: {modelValue: [first, makePanel("b")]},
        })
    }

    test("disables the split when a third panel would fall below the minimum width", () => {
        splitterWidth.value = 900
        const split = mountWithTwoTabs().find("[data-test='panel-split']")

        expect(split.attributes("disabled")).toBeDefined()
        expect(split.attributes("title")).toBe("multi_panel_editor.split_panel_no_room")
    })

    test("splits the active tab into a new panel when there is room", async () => {
        splitterWidth.value = 1600
        const wrapper = mountWithTwoTabs()

        await wrapper.find("[data-test='panel-split']").trigger("click")

        expect(wrapper.findAll(".content-panel").length).toBe(3)
    })
})

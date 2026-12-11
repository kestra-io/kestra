import {beforeEach, describe, expect, it, vi} from "vitest"
import {mount} from "@vue/test-utils"
import {computed, defineComponent, h, inject, markRaw, ref, type Ref} from "vue"

import {
    generateSubflowUid,
    getTabFromSubflow,
    parseSubflowUid,
    useInitialSubflowTabs,
    useSubflowPanels,
} from "./useSubflowPanels"
import {SUBFLOW_CLOSE_TAB_INJECTION_KEY, SUBFLOW_OPEN_TAB_INJECTION_KEY} from "./subflowPanelKeys"
import type {EditorElement, Panel, Tab} from "../../utils/multiPanelTypes"
import type {SubflowReference} from "../../services/subflowReferences"

const {registerSubflowOpenHandler, unregister} = vi.hoisted(() => {
    const unregister = vi.fn()
    return {unregister, registerSubflowOpenHandler: vi.fn((_handler: (target: SubflowReference) => void) => unregister)}
})

vi.mock("../../composables/monaco/languages/subflowLinkProvider", () => ({registerSubflowOpenHandler}))
vi.mock("../../composables/usePanelDefaultSize", () => ({usePanelDefaultSize: () => computed(() => 30)}))
vi.mock("./SubflowCodePanel.vue", () => ({default: defineComponent({name: "SubflowCodePanel", render: () => null})}))

const child: SubflowReference = {namespace: "company.team", flowId: "child"}

const staticTab = (uid: string): Tab => ({uid, button: {label: uid, icon: markRaw({render: () => null})}, component: markRaw({render: () => null})})

function mountWith(initial: Panel[]) {
    const panels: Ref<Panel[]> = ref(initial)
    const focusTab = vi.fn()
    let open!: (target: SubflowReference) => void
    let close!: (target: SubflowReference) => void

    const Child = defineComponent({
        setup() {
            open = inject(SUBFLOW_OPEN_TAB_INJECTION_KEY)!
            close = inject(SUBFLOW_CLOSE_TAB_INJECTION_KEY)!
            return () => null
        },
    })

    const wrapper = mount(defineComponent({
        setup() {
            useSubflowPanels(panels, focusTab)
            return () => h(Child)
        },
    }))

    return {panels, focusTab, open, close, wrapper}
}

const panelOf = (...uids: string[]): Panel => {
    const tabs = uids.map(staticTab)
    return {tabs, activeTab: tabs[0], size: 50}
}

const layout = (panels: Ref<Panel[]>) => panels.value.map(p => p.tabs.map(t => t.uid))

describe("subflow tab uid", () => {
    it.each([
        [child, "subflow-company.team/child"],
        [{...child, revision: 3}, "subflow-company.team/child@3"],
    ])("round-trips %o", (target, uid) => {
        expect(generateSubflowUid(target)).toBe(uid)
        expect(parseSubflowUid(uid)).toEqual(target)
    })

    it.each([
        "subflow",
        "files-company.team/child",
        "subflow-company.team",
        "subflow-company.team/child/extra",
        "subflow-../admin/child",
        "subflow-company.team/..",
        "subflow-company.team/child@0",
        "subflow-company.team/child@latest",
        "subflow-company.team/child@3@4",
    ])("rejects %s", (uid) => {
        expect(parseSubflowUid(uid)).toBeUndefined()
    })
})

describe("useInitialSubflowTabs", () => {
    it("restores a stored subflow tab and the empty panel, and drops a tampered one", () => {
        const element = {...staticTab("subflow"), deserialize: () => undefined} as EditorElement
        useInitialSubflowTabs([element])

        expect(element.deserialize("subflow", false)).toBe(element)
        expect(element.deserialize("subflow-company.team/child@2", false)?.uid).toBe("subflow-company.team/child@2")
        expect(element.deserialize("subflow-company.team/../x", false)).toBeUndefined()
    })
})

describe("useSubflowPanels", () => {
    beforeEach(() => {
        registerSubflowOpenHandler.mockClear()
        unregister.mockClear()
    })

    it("opens a new panel right of the main editor when no host panel exists", () => {
        const {panels, open, focusTab} = mountWith([panelOf("code"), panelOf("files")])

        open(child)

        expect(layout(panels)).toEqual([["code"], ["subflow-company.team/child"], ["files"]])
        expect(focusTab).toHaveBeenCalledWith("subflow-company.team/child")
    })

    it("joins the topology panel when there is one", () => {
        const {panels, open} = mountWith([panelOf("code"), panelOf("topology")])

        open(child)

        expect(layout(panels)).toEqual([["code"], ["topology", "subflow-company.team/child"]])
        expect(panels.value[1].activeTab.uid).toBe("subflow-company.team/child")
    })

    it("stacks further subflows next to the first one", () => {
        const {panels, open} = mountWith([panelOf("code"), panelOf("doc")])

        open(child)
        open({...child, flowId: "other", revision: 2})

        expect(layout(panels)).toEqual([["code"], ["doc", "subflow-company.team/child", "subflow-company.team/other@2"]])
    })

    it("fills the empty subflow tab in place", () => {
        const {panels, open} = mountWith([panelOf("code"), panelOf("topology", "subflow")])

        open(child)

        expect(layout(panels)).toEqual([["code"], ["topology", "subflow-company.team/child"]])
    })

    it("focuses an already open subflow instead of duplicating it", () => {
        const {panels, open, focusTab} = mountWith([panelOf("code"), panelOf("topology")])

        open(child)
        open(child)

        expect(layout(panels)).toEqual([["code"], ["topology", "subflow-company.team/child"]])
        expect(focusTab).toHaveBeenCalledTimes(2)
    })

    it("ignores a malformed target", () => {
        const {panels, open, focusTab} = mountWith([panelOf("code")])

        open({namespace: "../admin", flowId: "child"})

        expect(layout(panels)).toEqual([["code"]])
        expect(focusTab).not.toHaveBeenCalled()
    })

    it("closes a subflow tab and activates its neighbour", () => {
        const {panels, open, close} = mountWith([panelOf("code"), panelOf("topology")])
        open(child)

        close(child)

        expect(layout(panels)).toEqual([["code"], ["topology"]])
        expect(panels.value[1].activeTab.uid).toBe("topology")
    })

    it("routes code links to the panel while mounted, and stops when unmounted", () => {
        const {panels, wrapper} = mountWith([panelOf("code")])
        const [handler] = registerSubflowOpenHandler.mock.calls[0]

        handler(child)
        expect(layout(panels)).toEqual([["code"], ["subflow-company.team/child"]])

        wrapper.unmount()
        expect(unregister).toHaveBeenCalledOnce()
    })

    it("labels the tab with the flow id and the pinned revision", () => {
        expect(getTabFromSubflow(child).button.label).toBe("child")
        expect(getTabFromSubflow({...child, revision: 5}).button.label).toBe("child@5")
    })
})

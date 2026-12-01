import {h, markRaw, onScopeDispose, provide, Ref} from "vue"
import FileCodeOutlineIcon from "vue-material-design-icons/FileCodeOutline.vue"
import SubflowCodePanel from "./SubflowCodePanel.vue"
import {SUBFLOW_CLOSE_TAB_INJECTION_KEY, SUBFLOW_OPEN_TAB_INJECTION_KEY, SUBFLOW_PREFIX} from "./subflowPanelKeys"
import {toSubflowReference, type SubflowReference} from "../../services/subflowReferences"
import {registerSubflowOpenHandler} from "../../composables/monaco/languages/subflowLinkProvider"
import {usePanelDefaultSize} from "../../composables/usePanelDefaultSize"
import {EditorElement, Panel, Tab} from "../../utils/multiPanelTypes"

const TAB_PREFIX = `${SUBFLOW_PREFIX}-`
const MAIN_TAB_UIDS = ["code", "nocode"]
const HOST_TAB_UIDS = ["topology", "doc"]

export function generateSubflowUid(target: SubflowReference): string {
    const revision = target.revision === undefined ? "" : `@${target.revision}`
    return `${TAB_PREFIX}${target.namespace}/${target.flowId}${revision}`
}

export function parseSubflowUid(uid: string): SubflowReference | undefined {
    if (!uid.startsWith(TAB_PREFIX)) {
        return undefined
    }
    const match = /^([^/@]+)\/([^/@]+)(?:@([^/@]+))?$/.exec(uid.substring(TAB_PREFIX.length))
    if (!match) {
        return undefined
    }
    const [, namespace, flowId, revision] = match
    const reference = toSubflowReference({namespace, flowId, revision})
    if (!reference || (revision !== undefined && reference.revision === undefined)) {
        return undefined
    }
    return reference
}

export function isSubflowTabUid(uid: string): boolean {
    return uid === SUBFLOW_PREFIX || uid.startsWith(TAB_PREFIX)
}

export function getTabFromSubflow(target: SubflowReference): Tab {
    return {
        uid: generateSubflowUid(target),
        button: {
            label: target.revision === undefined ? target.flowId : `${target.flowId}@${target.revision}`,
            icon: markRaw(FileCodeOutlineIcon),
        },
        component: () => h(markRaw(SubflowCodePanel), {...target}),
    }
}

export function useInitialSubflowTabs(EDITOR_ELEMENTS: EditorElement[]) {
    const subflowElement = EDITOR_ELEMENTS.find(e => e.uid === SUBFLOW_PREFIX)
    if (!subflowElement) {
        return
    }
    subflowElement.deserialize = (value: string) => {
        if (value === SUBFLOW_PREFIX) {
            return subflowElement
        }
        const target = parseSubflowUid(value)
        return target ? getTabFromSubflow(target) : undefined
    }
}

function hasTab(panel: Panel, matches: (uid: string) => boolean) {
    return panel.tabs.some(t => matches(t.uid))
}

export function useSubflowPanels(panels: Ref<Panel[]>, focusTab?: (uid: string) => void) {
    const defaultSize = usePanelDefaultSize(panels)

    function focus(uid: string) {
        if (focusTab) {
            focusTab(uid)
            return
        }
        for (const panel of panels.value) {
            const tab = panel.tabs.find(t => t.uid === uid)
            if (tab) {
                panel.activeTab = tab
            }
        }
    }

    function placeTab(tab: Tab) {
        const emptyTabPanel = panels.value.find(p => hasTab(p, uid => uid === SUBFLOW_PREFIX))
        if (emptyTabPanel) {
            const index = emptyTabPanel.tabs.findIndex(t => t.uid === SUBFLOW_PREFIX)
            emptyTabPanel.tabs.splice(index, 1, tab)
            emptyTabPanel.activeTab = tab
            return
        }

        const host = panels.value.find(p => hasTab(p, uid => uid.startsWith(TAB_PREFIX)))
            ?? HOST_TAB_UIDS.map(hostUid => panels.value.find(p => hasTab(p, uid => uid === hostUid))).find(Boolean)
        if (host) {
            host.tabs.push(tab)
            host.activeTab = tab
            return
        }

        const mainIndex = panels.value.findIndex(p => hasTab(p, uid => MAIN_TAB_UIDS.includes(uid) || uid.startsWith("nocode-")))
        const insertAt = mainIndex === -1 ? panels.value.length : mainIndex + 1
        panels.value.splice(insertAt, 0, {tabs: [tab], activeTab: tab, size: defaultSize.value})
    }

    function openSubflowTab(value: SubflowReference) {
        const target = toSubflowReference(value)
        if (!target) {
            return
        }
        const uid = generateSubflowUid(target)
        if (!panels.value.some(p => hasTab(p, tabUid => tabUid === uid))) {
            placeTab(getTabFromSubflow(target))
        }
        focus(uid)
    }

    function closeSubflowTab(target: SubflowReference) {
        const uid = generateSubflowUid(target)
        for (const panel of panels.value) {
            const index = panel.tabs.findIndex(t => t.uid === uid)
            if (index === -1) {
                continue
            }
            const wasActive = panel.activeTab?.uid === uid
            panel.tabs.splice(index, 1)
            if (wasActive) {
                panel.activeTab = panel.tabs[Math.min(index, panel.tabs.length - 1)]
            }
        }
    }

    provide(SUBFLOW_OPEN_TAB_INJECTION_KEY, openSubflowTab)
    provide(SUBFLOW_CLOSE_TAB_INJECTION_KEY, closeSubflowTab)
    onScopeDispose(registerSubflowOpenHandler(openSubflowTab))

    return {openSubflowTab, closeSubflowTab}
}

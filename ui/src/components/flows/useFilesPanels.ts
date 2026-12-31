import {computed, h, markRaw, onScopeDispose, provide, ref, Ref, watch, watchEffect} from "vue"
import {useI18n} from "vue-i18n"
import FlowFileEditorTab, {EditorTabProps, FILES_REFRESH_CONTENT_INJECTION_KEY, FILES_SET_DIRTY_INJECTION_KEY, FILES_UPDATE_CONTENT_INJECTION_KEY} from "../inputs/FlowFileEditorTab.vue"
import TypeIcon from "../utils/icons/Type.vue"
import {EditorElement, Panel, Tab, TabLive} from "../../utils/multiPanelTypes"
import {FILES_ACTIVE_PATH_INJECTION_KEY, FILES_CLOSE_TAB_INJECTION_KEY, FILES_MOVE_TABS_INJECTION_KEY, FILES_OPEN_TAB_INJECTION_KEY} from "../inputs/FileExplorer.vue"
import {useNamespacesStore} from "override/stores/namespaces"
import {usePanelDefaultSize} from "../../composables/usePanelDefaultSize"
import {useFlowStore} from "../../stores/flow"
import {confirmOutdatedFileSave} from "../../utils/confirmOutdatedSave"
import {PANEL_TAB_CLICK_INJECTION_KEY} from "../no-code/injectionKeys"

export const CODE_PREFIX = "code"

function generateUid(tab: Pick<EditorTabProps, "path">){
    if(tab.path === "Flow.yaml"){
        return CODE_PREFIX
    }
    return `${CODE_PREFIX}-${tab.path}`
}

export function getTabFromFilesTab(tab: EditorTabProps): Tab {
    return {
        uid: generateUid(tab),
        button: {
            label: tab.name,
            icon: () => h(TypeIcon, {name:tab.name}),
        },
        component: () => h(markRaw(FlowFileEditorTab), tab),
        confirmDiscardOnClose: !tab.flow,
    } satisfies Tab
}

export function getTabPropsFromFilePath(filePath: string, flow: boolean = false): EditorTabProps {
    return {
        name: filePath.split("/").pop()!,
        path: filePath,
        extension: filePath.split(".").pop()!,
        flow,
        dirty: false,
    }
}

interface TabLiveWithContent extends TabLive {
    content?: string
    namespace?: string
    path?: string
}

export function useInitialFilesTabs(EDITOR_ELEMENTS: EditorElement[]){
    const codeElement = EDITOR_ELEMENTS.find(e => e.uid === CODE_PREFIX)!
    codeElement.deserialize = (value: string) => setupInitialCodeTab(value, codeElement)

    function setupInitialCodeTab(tab: string, element: EditorElement){
        const flow = CODE_PREFIX === tab
        if(!flow && !tab.startsWith(`${CODE_PREFIX}-`)){
            return
        }
        const filePath = flow ? "Flow.yaml" : tab.substring(5)
        const editorTab = getTabPropsFromFilePath(filePath, flow)
        return flow ? element : getTabFromFilesTab(editorTab)
    }

    return {setupInitialCodeTab}
}

export function useFilesPanels(panels: Ref<Panel[]>, namespace: Ref<string | undefined>) {
    function focusTab(tabValue: string){
        for(const panel of panels.value){
            const t = panel.tabs.find(e => e.uid === tabValue)
            if(t) panel.activeTab = t
        }
    }

    const flowStore = useFlowStore()

    const isEditorUid = (uid?: string): uid is string => uid === CODE_PREFIX || !!uid?.startsWith(`${CODE_PREFIX}-`)

    const lastActivatedUid = ref<string>()
    watch(() => panels.value.map(p => p.activeTab?.uid), (uids, previous) => {
        const rearranged = uids.some((uid, index) => uid && previous?.includes(uid) && previous.indexOf(uid) !== index)
        if (rearranged) {
            return
        }
        const activated = uids.find(uid => isEditorUid(uid) && !previous?.includes(uid))
        if (activated) {
            lastActivatedUid.value = activated
        }
    }, {immediate: true})

    provide(PANEL_TAB_CLICK_INJECTION_KEY, (uid) => {
        if (isEditorUid(uid)) {
            lastActivatedUid.value = uid
        }
    })

    provide(FILES_ACTIVE_PATH_INJECTION_KEY, computed(() => {
        const last = lastActivatedUid.value
        const uid = last && panels.value.some(p => p.tabs.some(t => t.uid === last))
            ? last
            : panels.value.map(p => p.activeTab?.uid).find(isEditorUid)
        return uid?.startsWith(`${CODE_PREFIX}-`) ? uid.substring(CODE_PREFIX.length + 1) : undefined
    }))

    provide(FILES_OPEN_TAB_INJECTION_KEY, (tab) => {
        if(!tab.path){
            return
        }
        const uid = generateUid(tab)
        const existing = panels.value.some(p => p.tabs.some(t => t.uid === uid))
        if(!existing){
            const panelTab = getTabFromFilesTab(tab)
            if(flowStore.haveChange && tab.flow){
                (panelTab as TabLive).dirty = true
            }
            const firstPanelWithCodeTab = panels.value.find(p => p.tabs.some(t => t.uid.startsWith("code")))
            if(firstPanelWithCodeTab){
                firstPanelWithCodeTab.tabs.push(panelTab)
                firstPanelWithCodeTab.activeTab = panelTab
            }else{
                panels.value.push({
                    activeTab: panelTab,
                    tabs: [panelTab],
                    size: defaultSize.value,
                })
            }
        }
        lastActivatedUid.value = uid
        focusTab(uid)
    })

    provide(FILES_CLOSE_TAB_INJECTION_KEY, (tab) => {
        const uid = generateUid(tab)
        let closed = false
        for(const panel of panels.value){
            // Exact match: uids are `code-<path>`, so a prefix test picks `a.python` when asked
            // for `a.py`, whenever the longer path is listed first. A folder also matches what is
            // under `<path>/`.
            let tabIndex
            while ((tabIndex = panel.tabs.findIndex(e => e.uid === uid || (tab.folder && e.uid.startsWith(`${uid}/`)))) > -1) {
                closed = true
                const wasActive = panel.activeTab?.uid === panel.tabs[tabIndex].uid
                panel.tabs.splice(tabIndex, 1)
                // Only move the active tab when the one just closed was active; closing a
                // background tab must leave the user's current tab in place.
                if (wasActive && panel.tabs.length > 0) {
                    panel.activeTab = panel.tabs[
                        Math.min(
                            tabIndex,
                            panel.tabs.length - 1,
                        )
                    ]
                }
            }
        }
        return closed
    })

    provide(FILES_MOVE_TABS_INJECTION_KEY, ({from, to}) => {
        const prefix = generateUid({path: from})
        for(const panel of panels.value){
            panel.tabs.forEach((tab, index) => {
                if (tab.uid !== prefix && !tab.uid.startsWith(`${prefix}/`)) {
                    return
                }
                const live = tab as TabLiveWithContent
                const props = getTabPropsFromFilePath(to + tab.uid.substring(prefix.length))
                if (live.dirty) {
                    props.content = live.content
                }
                const moved: TabLiveWithContent = getTabFromFilesTab(props)
                moved.dirty = live.dirty
                moved.content = live.content
                moved.path = props.path
                panel.tabs[index] = moved
                if (panel.activeTab?.uid === tab.uid) {
                    panel.activeTab = moved
                }
                if (lastActivatedUid.value === tab.uid) {
                    lastActivatedUid.value = moved.uid
                }
            })
        }
    })

    provide(FILES_SET_DIRTY_INJECTION_KEY, ({path, dirty}) => {
        const uid = generateUid({path})
        const tab = panels.value.flatMap(p => p.tabs).find(t => t.uid === uid) as TabLive
        if(tab){
            tab.dirty = dirty
        }
    })

    provide(FILES_UPDATE_CONTENT_INJECTION_KEY, ({path, content}) => {
        const uid = generateUid({path})
        const tab = panels.value.flatMap(p => p.tabs).find(t => t.uid === uid) as TabLiveWithContent
        if(tab){
            tab.content = content
            tab.path = path
        }
    })

    const externalContentUpdates = ref<Record<string, {content: string}>>({})
    provide(FILES_REFRESH_CONTENT_INJECTION_KEY, externalContentUpdates)

    const namespacesStore = useNamespacesStore()
    const {t} = useI18n()

    // on save all files, save all namespace files
    // and set all tabs as not dirty
    const saveAllFiles = async () => {
        const files:{
            file: Parameters<typeof namespacesStore.saveOrCreateFile>[0]
            tab: TabLiveWithContent
        }[] = []
        for(const panel of panels.value){
            for(const tab of panel.tabs as TabLiveWithContent[]){
                if(!tab.uid.startsWith(`${CODE_PREFIX}-`) || tab.content === undefined || !tab.path || !tab.dirty){
                    continue
                }
                if(namespace.value === undefined){
                    throw new Error(`Cannot save file "${tab.path}": namespace is undefined`)
                }
                files.push({
                    file:{
                        namespace: namespace.value,
                        path: tab.path,
                        content: tab.content,
                    },
                    tab,
                })
            }
        }
        // one at a time, so that two outdated files do not stack their confirmations
        const confirmed: typeof files = []
        for(const file of files){
            if(await namespacesStore.isFileOutdated(file.file) && !(await confirmOutdatedFileSave(t, file.file.path))){
                continue
            }
            confirmed.push(file)
        }
        if(confirmed.length > 0){
            // parallelize saving of files
            await Promise.all(
                confirmed.map(file => namespacesStore.saveOrCreateFile(file.file)
                    // only remove the dirty flag once the file was saved, and only if nothing was typed meanwhile
                    .then(() => {
                        if (file.tab.content === file.file.content) {
                            externalContentUpdates.value[file.file.path] = {content: file.file.content}
                            file.tab.dirty = false
                        }
                    })),
            )
        }
    }

    flowStore.filesSaveAll = saveAllFiles
    onScopeDispose(() => {
        if (flowStore.filesSaveAll === saveAllFiles) {
            flowStore.filesSaveAll = null
        }
        flowStore.hasDirtyEditorFiles = false
    })

    watchEffect(() => {
        flowStore.hasDirtyEditorFiles = panels.value.some(p =>
            p.tabs.some(t =>
                t.uid.startsWith(`${CODE_PREFIX}-`) && (t as TabLive).dirty,
            ),
        )
    })

    const defaultSize = usePanelDefaultSize(panels)
}
import {beforeEach, describe, expect, it, vi} from "vitest"
import {mount} from "@vue/test-utils"
import {defineComponent, h, inject, nextTick, ref, type Ref} from "vue"

import {getTabFromFilesTab, getTabPropsFromFilePath, useFilesPanels} from "./useFilesPanels"
import {FILES_ACTIVE_PATH_INJECTION_KEY, FILES_CLOSE_TAB_INJECTION_KEY, FILES_MOVE_TABS_INJECTION_KEY, FILES_OPEN_TAB_INJECTION_KEY} from "../inputs/FileExplorer.vue"
import {FILES_REFRESH_CONTENT_INJECTION_KEY, FILES_UPDATE_CONTENT_INJECTION_KEY} from "../inputs/FlowFileEditorTab.vue"
import type {Panel, TabLive} from "../../utils/multiPanelTypes"
import {PANEL_TAB_CLICK_INJECTION_KEY} from "../no-code/injectionKeys"

const saveOrCreateFile = vi.fn()
const isFileOutdated = vi.fn()
const confirmOutdatedFileSave = vi.fn()
const flowStore: {haveChange: boolean; filesSaveAll?: (() => Promise<void>) | null} = {haveChange: false}

vi.mock("override/stores/namespaces", () => ({
    useNamespacesStore: () => ({saveOrCreateFile, isFileOutdated}),
}))
vi.mock("vue-i18n", () => ({
    useI18n: () => ({t: (key: string) => key}),
}))
vi.mock("../../utils/confirmOutdatedSave", () => ({
    confirmOutdatedFileSave: (...args: unknown[]) => confirmOutdatedFileSave(...args),
}))
vi.mock("../../stores/flow", () => ({
    useFlowStore: () => flowStore,
}))
vi.mock("../../composables/usePanelDefaultSize", () => ({
    usePanelDefaultSize: () => ({defaultSize: ref(50)}),
}))
vi.mock("../inputs/FlowFileEditorTab.vue", () => ({
    default: defineComponent({name: "FlowFileEditorTab", template: "<div />"}),
    FILES_REFRESH_CONTENT_INJECTION_KEY: Symbol("files-refresh-content"),
    FILES_SET_DIRTY_INJECTION_KEY: Symbol("files-set-dirty"),
    FILES_UPDATE_CONTENT_INJECTION_KEY: Symbol("files-update-content"),
}))

const tabFor = (path: string) => getTabFromFilesTab({
    name: path.split("/").pop()!,
    path,
    extension: path.split(".").pop()!,
    flow: false,
    dirty: false,
})

/**
 * `useFilesPanels` publishes its handlers with `provide`, so the close handler is captured the
 * way a descendant receives it: a parent runs the composable, a child injects the result.
 */
function mountWithTabs(paths: string[]) {
    const panels: Ref<Panel[]> = ref([])
    let closeTab!: (tab: {path: string; folder?: boolean}) => boolean
    let moveTabs!: (move: {from: string; to: string}) => void
    let updateContent!: (payload: {path: string; content: string}) => void
    let refreshedContents!: Ref<Record<string, {content: string}>>
    let activePath!: Readonly<Ref<string | undefined>>
    let clickTab!: (uid: string) => void
    let openTab!: (tab: ReturnType<typeof getTabPropsFromFilePath>) => void

    const Child = defineComponent({
        setup() {
            closeTab = inject(FILES_CLOSE_TAB_INJECTION_KEY)!
            moveTabs = inject(FILES_MOVE_TABS_INJECTION_KEY)!
            updateContent = inject(FILES_UPDATE_CONTENT_INJECTION_KEY)!
            refreshedContents = inject(FILES_REFRESH_CONTENT_INJECTION_KEY)!
            activePath = inject(FILES_ACTIVE_PATH_INJECTION_KEY)!
            clickTab = inject(PANEL_TAB_CLICK_INJECTION_KEY)!
            openTab = inject(FILES_OPEN_TAB_INJECTION_KEY)!
            return () => null
        },
    })

    mount(defineComponent({
        setup() {
            useFilesPanels(panels, ref("io.kestra.test"))
            const tabs = paths.map(tabFor)
            panels.value = [{activeTab: tabs[0], tabs, size: 50}]
            return () => h(Child)
        },
    }))

    return {panels, closeTab, moveTabs, updateContent, refreshedContents, activePath, clickTab, openTab}
}

const openPaths = (panels: Ref<Panel[]>) =>
    panels.value.flatMap(panel => panel.tabs.map(tab => tab.uid))

describe("getTabFromFilesTab", () => {
    it("should enable close confirmation for namespace file tabs only", () => {
        expect(getTabFromFilesTab(getTabPropsFromFilePath("scripts/run.py", false)).confirmDiscardOnClose).toBe(true)
        expect(getTabFromFilesTab(getTabPropsFromFilePath("Flow.yaml", true)).confirmDiscardOnClose).toBe(false)
    })
})

describe("useFilesPanels close handler", () => {
    /**
     * Tab order matters: the handler takes the first match, so a prefix test only picks the
     * wrong tab when the longer path sits earlier in the list. `a.py` / `a.python` collide
     * because "code-a.python" does start with "code-a.py".
     */
    it("should close the requested tab when a longer path listed before it shares its prefix", () => {
        const {panels, closeTab} = mountWithTabs(["a.python", "a.py"])

        const closed = closeTab({path: "a.py"})

        expect(closed).toBe(true)
        expect(openPaths(panels)).toEqual(["code-a.python"])
    })

    it("should close a nested path without touching a longer sibling listed before it", () => {
        const {panels, closeTab} = mountWithTabs(["src/a.python.py", "src/a.py"])

        closeTab({path: "src/a.py"})

        expect(openPaths(panels)).toEqual(["code-src/a.python.py"])
    })

    it("should report false when no tab is open for the path", () => {
        const {panels, closeTab} = mountWithTabs(["1.txt"])

        expect(closeTab({path: "other.txt"})).toBe(false)
        expect(openPaths(panels)).toEqual(["code-1.txt"])
    })

    it("should move the active tab to a surviving one after closing the active tab", () => {
        const {panels, closeTab} = mountWithTabs(["a.txt", "b.txt"])

        closeTab({path: "a.txt"})

        expect(panels.value[0].activeTab.uid).toBe("code-b.txt")
    })

    it("should keep the active tab when a background tab is closed", () => {
        const {panels, closeTab} = mountWithTabs(["a.txt", "b.txt", "c.txt"])
        // a.txt is active by default; close background tab c.txt.

        closeTab({path: "c.txt"})

        expect(panels.value[0].activeTab.uid).toBe("code-a.txt")
        expect(openPaths(panels)).toEqual(["code-a.txt", "code-b.txt"])
    })

    it("should close every tab inside a deleted folder, and only those", () => {
        const {panels, closeTab} = mountWithTabs(["docs/a.py", "docs/sub/b.py", "docs2/c.py", "docs.md"])

        expect(closeTab({path: "docs", folder: true})).toBe(true)

        expect(openPaths(panels)).toEqual(["code-docs2/c.py", "code-docs.md"])
    })
})

describe("useFilesPanels move handler", () => {
    beforeEach(() => {
        saveOrCreateFile.mockReset().mockResolvedValue(undefined)
    })

    it("should point a moved file's tab at its new path and keep it active", () => {
        const {panels, moveTabs} = mountWithTabs(["README.md", "other.md"])

        moveTabs({from: "README.md", to: "docs/README.md"})

        expect(openPaths(panels)).toEqual(["code-docs/README.md", "code-other.md"])
        expect(panels.value[0].activeTab.uid).toBe("code-docs/README.md")
    })

    it("should move the tabs of files inside a moved folder, and only those", () => {
        const {panels, moveTabs} = mountWithTabs(["docs/a.py", "docs/sub/b.py", "docs2/c.py"])

        moveTabs({from: "docs", to: "archive/docs"})

        expect(openPaths(panels)).toEqual(["code-archive/docs/a.py", "code-archive/docs/sub/b.py", "code-docs2/c.py"])
    })

    it("should keep unsaved edits when a file is renamed, and save them to the new path", async () => {
        const {panels, moveTabs, updateContent} = mountWithTabs(["notes.md"])
        updateContent({path: "notes.md", content: "original\nunsaved"})
        ;(panels.value[0].tabs[0] as TabLive).dirty = true

        moveTabs({from: "notes.md", to: "notes2.md"})

        const moved = panels.value[0].tabs[0] as TabLive
        expect(moved.uid).toBe("code-notes2.md")
        expect(moved.dirty).toBe(true)
        await flowStore.filesSaveAll!()
        expect(saveOrCreateFile).toHaveBeenCalledTimes(1)
        expect(saveOrCreateFile).toHaveBeenCalledWith({namespace: "io.kestra.test", path: "notes2.md", content: "original\nunsaved"})
    })
})

describe("useFilesPanels active file path", () => {
    it("should follow the editor tab activated last, across split panels", async () => {
        const {panels, activePath} = mountWithTabs(["a.txt", "b.txt"])
        await nextTick()
        expect(activePath.value).toBe("a.txt")

        const nested = tabFor("dir/c.txt")
        panels.value.push({activeTab: nested, tabs: [nested], size: 50})
        await nextTick()
        expect(activePath.value).toBe("dir/c.txt")

        panels.value[0].activeTab = panels.value[0].tabs[1]
        await nextTick()
        expect(activePath.value).toBe("b.txt")
    })

    it("should follow a click on a tab that is already active in another panel", async () => {
        const {panels, activePath, clickTab} = mountWithTabs(["a.txt"])
        const other = tabFor("b.txt")
        panels.value.push({activeTab: other, tabs: [other], size: 50})
        await nextTick()
        expect(activePath.value).toBe("b.txt")

        clickTab("code-a.txt")

        expect(activePath.value).toBe("a.txt")
    })

    it("should follow a tree click on a file already active in another panel", async () => {
        const {panels, activePath, openTab} = mountWithTabs(["a.txt"])
        const other = tabFor("b.txt")
        panels.value.push({activeTab: other, tabs: [other], size: 50})
        await nextTick()
        expect(activePath.value).toBe("b.txt")

        openTab(getTabPropsFromFilePath("a.txt"))

        expect(activePath.value).toBe("a.txt")
    })

    it("should keep the file when its tab is split into a new panel", async () => {
        const {panels, activePath} = mountWithTabs(["a.txt", "b.txt"])
        await nextTick()

        const [a, b] = panels.value[0].tabs
        panels.value = [{activeTab: b, tabs: [b], size: 50}, {activeTab: a, tabs: [a], size: 50}]
        await nextTick()

        expect(activePath.value).toBe("a.txt")
    })

    it("should point at no file once Flow Code is activated", async () => {
        const {panels, activePath} = mountWithTabs(["a.txt", "Flow.yaml"])
        await nextTick()

        panels.value[0].activeTab = panels.value[0].tabs[1]
        await nextTick()

        expect(activePath.value).toBeUndefined()
    })

    it("should keep the file while another kind of tab hides it, and fall back once it is closed", async () => {
        const {panels, closeTab, activePath} = mountWithTabs(["a.txt"])
        const file = tabFor("b.txt")
        const topology = {...tabFor("topology"), uid: "topology"}
        panels.value.push({activeTab: file, tabs: [file, topology], size: 50})
        await nextTick()

        panels.value[1].activeTab = topology
        await nextTick()
        expect(activePath.value).toBe("b.txt")

        closeTab({path: "b.txt"})
        await nextTick()
        expect(activePath.value).toBe("a.txt")
    })
})

describe("useFilesPanels save all", () => {
    beforeEach(() => {
        saveOrCreateFile.mockReset()
    })

    function editFile(path: string, content: string) {
        const mounted = mountWithTabs([path])
        mounted.updateContent({path, content})
        const tab = mounted.panels.value[0].tabs[0] as TabLive
        tab.dirty = true
        return mounted
    }

    it("should give the editor the saved content as its new baseline", async () => {
        saveOrCreateFile.mockResolvedValue(undefined)
        const {panels, refreshedContents} = editFile("data.txt", "edited")

        await flowStore.filesSaveAll!()

        expect(saveOrCreateFile).toHaveBeenCalledWith({namespace: "io.kestra.test", path: "data.txt", content: "edited"})
        expect((panels.value[0].tabs[0] as TabLive).dirty).toBe(false)
        expect(refreshedContents.value["data.txt"]).toEqual({content: "edited"})
    })

    it("should leave out a file saved from elsewhere when the user declines to overwrite it, and still save the others", async () => {
        saveOrCreateFile.mockResolvedValue(undefined)
        const {panels, updateContent} = mountWithTabs(["outdated.txt", "current.txt"])
        for (const tab of panels.value[0].tabs as TabLive[]) {
            updateContent({path: tab.uid.replace("code-", ""), content: "edited"})
            tab.dirty = true
        }
        isFileOutdated.mockImplementation(async ({path}: {path: string}) => path === "outdated.txt")
        confirmOutdatedFileSave.mockResolvedValue(false)

        await flowStore.filesSaveAll!()

        expect(confirmOutdatedFileSave).toHaveBeenCalledExactlyOnceWith(expect.any(Function), "outdated.txt")
        expect(saveOrCreateFile).toHaveBeenCalledExactlyOnceWith({namespace: "io.kestra.test", path: "current.txt", content: "edited"})
        expect((panels.value[0].tabs as TabLive[]).map(tab => tab.dirty)).toEqual([true, false])
    })

    it("should overwrite a file saved from elsewhere once the user confirms", async () => {
        saveOrCreateFile.mockResolvedValue(undefined)
        isFileOutdated.mockResolvedValue(true)
        confirmOutdatedFileSave.mockResolvedValue(true)
        const {panels} = editFile("data.txt", "edited")

        await flowStore.filesSaveAll!()

        expect(saveOrCreateFile).toHaveBeenCalledWith({namespace: "io.kestra.test", path: "data.txt", content: "edited"})
        expect((panels.value[0].tabs[0] as TabLive).dirty).toBe(false)
    })

    it("should keep a file dirty when it was edited while it was being saved", async () => {
        let finishSave: () => void = () => {}
        saveOrCreateFile.mockReturnValue(new Promise<void>((resolve) => finishSave = resolve))
        const {panels, updateContent, refreshedContents} = editFile("data.txt", "edited")

        const saving = flowStore.filesSaveAll!()
        updateContent({path: "data.txt", content: "edited again"})
        finishSave()
        await saving

        expect((panels.value[0].tabs[0] as TabLive).dirty).toBe(true)
        expect(refreshedContents.value["data.txt"]).toBeUndefined()
    })

    it("should save a file emptied in the editor as an empty file", async () => {
        saveOrCreateFile.mockResolvedValue(undefined)
        const {panels} = editFile("data.txt", "")

        await flowStore.filesSaveAll!()

        expect(saveOrCreateFile).toHaveBeenCalledWith({namespace: "io.kestra.test", path: "data.txt", content: ""})
        expect((panels.value[0].tabs[0] as TabLive).dirty).toBe(false)
    })
})

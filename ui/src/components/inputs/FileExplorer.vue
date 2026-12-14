<template>
    <div
        ref="sidebar"
        class="sidebar"
        data-test="file-explorer"
        @contextmenu.prevent="onTabContextMenu"
        @click="onRootClick"
    >
        <div class="toolbar">
            <KsSelect
                data-test="file-explorer-filter-select"
                v-model="filter"
                :placeholder="$t('namespace files.filter')"
                filterable
                remote
                :remoteMethod="filesStore.searchFilesList"
                class="filter"
            >
                <template #prefix>
                    <Magnify />
                </template>
                <KsOption
                    data-test="file-explorer-choose-search-results"
                    v-for="item in filesStore.searchResults"
                    :key="item"
                    :label="item"
                    :value="item"
                    @click.prevent.stop="chooseSearchResults(item)"
                />
            </KsSelect>
            <KsButtonGroup class="toolbar-actions">
                <KsTooltip
                    :content="canManageFiles ? $t('namespace files.create.file') : $t('namespace files.read_only')"
                >
                    <KsButton
                        data-test="file-explorer-toggle-dialog"
                        class="toolbar-button"
                        :aria-label="$t('namespace files.create.file')"
                        :disabled="!canManageFiles"
                        @click="toggleDialog(true, 'file')"
                    >
                        <FilePlus />
                    </KsButton>
                </KsTooltip>
                <KsTooltip
                    :content="canManageFiles ? $t('namespace files.create.folder') : $t('namespace files.read_only')"
                >
                    <KsButton
                        data-test="file-explorer-namespace-files-create-folder"
                        class="toolbar-button"
                        :aria-label="$t('namespace files.create.folder')"
                        :disabled="!canManageFiles"
                        @click="toggleDialog(true, 'folder')"
                    >
                        <FolderPlus />
                    </KsButton>
                </KsTooltip>
                <input
                    data-test="file-explorer-hidden-input"
                    ref="filePicker"
                    type="file"
                    multiple
                    class="hidden"
                    @change="importFiles"
                >
                <input
                    data-test="file-explorer-folder-input"
                    ref="folderPicker"
                    type="file"
                    webkitdirectory
                    class="hidden"
                    @change="importFiles"
                >
                <KsTooltip
                    :content="canManageFiles ? $t('import') : $t('namespace files.read_only')"
                >
                    <KsDropdown data-test="file-explorer-import-files-dropdown" :disabled="!canManageFiles">
                        <KsButton data-test="file-explorer-import" class="toolbar-button" :aria-label="$t('import')" :disabled="!canManageFiles">
                            <Upload />
                        </KsButton>
                        <template #dropdown>
                            <KsDropdownMenu>
                                <KsDropdownItem data-test="file-explorer-namespace-files-import-files-item" @click="filePicker?.click()">
                                    {{ $t("namespace files.import.files") }}
                                </KsDropdownItem>
                                <KsDropdownItem
                                    data-test="file-explorer-namespace-files-import-folder-item"
                                    @click="folderPicker?.click()"
                                >
                                    {{ $t("namespace files.import.folder") }}
                                </KsDropdownItem>
                            </KsDropdownMenu>
                        </template>
                    </KsDropdown>
                </KsTooltip>
                <KsTooltip
                    :content="$t('namespace files.export')"
                >
                    <KsButton data-test="file-explorer-export-files" class="toolbar-button" :aria-label="$t('namespace files.export')" @click="exportFiles()">
                        <FolderDownloadOutline />
                    </KsButton>
                </KsTooltip>
            </KsButtonGroup>
        </div>

        <KsTree
            ref="tree"
            lazy
            :load="filesStore.loadNodes"
            :data="filesStore.fileTree"
            :allowDrop="allowDrop"
            :draggable="canManageFiles"
            nodeKey="id"
            v-ks-loading="filesStore.fileTree === undefined"
            :props="treeProps"
            class="file-tree"
            variant="files"
            :class="{'is-drop-not-allow': isDropOutsideSidebar}"
            @node-drag-start="onNodeDragStart"
            @node-drop="nodeMoved"
            @keydown.delete.prevent="removeSelectedFiles"
        >
            <template #empty>
                <div class="empty">
                    <img alt="" :src="FileExplorerEmpty">
                    <h3>{{ $t("namespace files.no_items.heading") }}</h3>
                    <p>{{ $t("namespace files.no_items.paragraph") }}</p>
                </div>
            </template>
            <template #default="{data, node}">
                <KsDropdown
                    data-test="file-explorer-create-file-dropdown"
                    :ref="(el) => setDropdownRef(data.id as string, el)"
                    @contextmenu.prevent.stop="toggleDropdown(data.id)"
                    trigger="contextmenu"
                    class="tree-node-dropdown"
                >
                    <div
                        class="tree-node-hitbox"
                        data-test="file-tree-node"
                        :data-selected="selectedNodes.includes(data.id)"
                        @mousedown.stop
                        @click.stop="(e) => { if(!selectionMode) onRowClickWrapper(data, node, e) }"
                    >
                        <div class="item-line">
                            <KsCheckbox
                                data-test="file-explorer-item-prefix-checkbox"
                                v-if="selectionMode"
                                class="item-prefix"
                                :modelValue="selectedNodes.includes(data.id)"
                                @change="checked => toggleCheckboxSelection(checked, node)"
                                @mousedown.stop
                                @click.stop
                            />
                            <TypeIcon
                                :name="data.fileName"
                                :folder="!data.leaf"
                                class="item-prefix"
                            />
                            <span
                                data-test="file-explorer-if"
                                class="filename"
                                :class="{'is-highlighted': node.isCurrent || selectedNodes.includes(data.id)}"
                                @click="(e) => { if(selectionMode) onRowClickWrapper(data, node, e) }"
                            >{{ data.fileName }}</span>
                        </div>
                    </div>
                    <template #dropdown>
                        <KsDropdownMenu>
                            <KsDropdownItem
                                data-test="file-explorer-toggle-dialog-item"
                                v-if="!data.leaf && !multiSelected"
                                :disabled="!canManageFiles"
                                @click="toggleDialog(true, 'file', node)"
                            >
                                {{ $t("namespace files.create.file") }}
                            </KsDropdownItem>
                            <KsDropdownItem
                                data-test="file-explorer-namespace-files-create-folder-item"
                                v-if="!data.leaf && !multiSelected"
                                :disabled="!canManageFiles"
                                @click="toggleDialog(true, 'folder', node)"
                            >
                                {{ $t("namespace files.create.folder") }}
                            </KsDropdownItem>
                            <KsDropdownItem data-test="file-explorer-show-revisions-history-item" v-if="data.leaf && !multiSelected" @click="showRevisionsHistory(data)">
                                {{ $t("namespace files.revisions.history") }}
                            </KsDropdownItem>
                            <KsDropdownItem data-test="file-explorer-copy-path-item" v-if="!multiSelected" @click="copyPath(data)">
                                {{ $t("namespace files.path.copy") }}
                            </KsDropdownItem>
                            <KsDropdownItem data-test="file-explorer-export-file-item" v-if="data.leaf && !multiSelected" @click="exportFile(data)">
                                {{ $t("namespace files.export_single") }}
                            </KsDropdownItem>
                            <KsDropdownItem
                                data-test="file-explorer-toggle-rename-dialog-item"
                                v-if="data.leaf && !multiSelected"
                                :disabled="!canManageFiles"
                                @click="
                                    toggleRenameDialog(
                                        true,
                                        !data.leaf ? 'folder' : 'file',
                                        data.fileName,
                                        node,
                                    )
                                "
                            >
                                {{
                                    $t(
                                        `namespace files.rename.${
                                            !data.leaf ? "folder" : "file"
                                        }`,
                                    )
                                }}
                            </KsDropdownItem>
                            <KsDropdownItem data-test="file-explorer-remove-selected-files-item" :disabled="!canManageFiles" @click="removeSelectedFiles(data, node)">
                                {{
                                    selectedNodes.length <= 1 ? $t(
                                        `namespace files.delete.${
                                            !data.leaf ? "folder" : "file"
                                        }`,
                                    ) : $t(
                                        `namespace files.delete.${
                                            !data.leaf ? "folders" : "files"
                                        }`
                                        , {count: selectedNodes.length})
                                }}
                            </KsDropdownItem>
                        </KsDropdownMenu>
                    </template>
                </KsDropdown>
            </template>
        </KsTree>

        <!-- Creation dialog -->
        <KsDialog
            data-test="file-explorer-create-dialog"
            v-model="dialog.visible"
            :title="
                dialog.type === 'file'
                    ? $t('namespace files.create.file')
                    : $t('namespace files.create.folder')
            "
            width="500"
            appendToBody
            @keydown.enter.prevent="dialog.name?.trim() ? dialogHandler() : undefined"
            @opened="focusCreationInput"
        >
            <div class="dialog-label">
                <span>
                    {{ $t(`namespace files.dialog.name.${dialog.type}`) }}
                </span>
            </div>
            <KsInput
                data-test="file-explorer-name-input"
                ref="creation_name"
                v-model="dialog.name"
                size="large"
                class="dialog-field name-field"
            />

            <div class="parent-folder-label">
                <span>
                    {{ $t("namespace files.dialog.parent_folder") }}
                </span>
            </div>
            <KsSelect
                data-test="file-explorer-folder-select"
                v-model="dialog.folder"
                clearable
                size="large"
                class="dialog-field"
            >
                <KsOption
                    v-for="folder in filesStore.folders"
                    :key="folder"
                    :value="folder"
                    :label="folder"
                />
            </KsSelect>
            <template #footer>
                <div>
                    <KsButton data-test="file-explorer-cancel" @click="toggleDialog(false)">
                        {{ $t("cancel") }}
                    </KsButton>
                    <KsButton
                        data-test="file-explorer-dialog-handler"
                        type="primary"
                        :disabled="!dialog.name?.trim()"
                        @click="dialogHandler"
                    >
                        {{ $t("namespace files.create.label") }}
                    </KsButton>
                </div>
            </template>
        </KsDialog>

        <!-- Renaming dialog -->
        <KsDialog
            data-test="file-explorer-cancel-dialog"
            v-model="renameDialog.visible"
            :title="$t(`namespace files.rename.${renameDialog.type}`)"
            @keydown.enter.prevent="renameItem()"
            @opened="focusRenamingInput"
        >
            <div class="dialog-label">
                <span>
                    {{ $t(`namespace files.rename.new_${renameDialog.type}`) }}
                </span>
            </div>
            <KsInput
                data-test="file-explorer-dialog-field-input"
                ref="renaming_name"
                v-model="renameDialog.name"
                size="large"
                class="dialog-field name-field"
            />
            <template #footer>
                <div>
                    <KsButton data-test="file-explorer-toggle-rename-dialog" @click="toggleRenameDialog(false)">
                        {{ $t("cancel") }}
                    </KsButton>
                    <KsButton
                        data-test="file-explorer-rename-item"
                        type="primary"
                        :disabled="!renameDialog.name || isRenaming"
                        :loading="isRenaming"
                        @click="renameItem()"
                    >
                        {{ $t("namespace files.rename.label") }}
                    </KsButton>
                </div>
            </template>
        </KsDialog>

        <KsDialog
            data-test="file-explorer-delete-dialog"
            v-model="confirmation.visible"
            :title="$t('namespace files.dialog.deletion.title')"
            @keydown.enter.prevent="removeItems()"
        >
            <i18n-t :keypath="deletionMessage.keypath" tag="span" scope="global">
                <template v-for="(value, name) in deletionMessage.params" :key="name" #[name]>
                    <code>{{ value }}</code>
                </template>
            </i18n-t>
            <template #footer>
                <div>
                    <KsButton data-test="file-explorer-delete-cancel" @click="confirmation.visible = false">
                        {{ $t("cancel") }}
                    </KsButton>
                    <KsButton data-test="file-explorer-remove-items" type="primary" @click="removeItems()">
                        {{ $t("namespace files.dialog.deletion.confirm") }}
                    </KsButton>
                </div>
            </template>
        </KsDialog>

        <KsDialog
            data-test="file-explorer-revisions-history-dialog"
            v-model="revisionsHistory.visible"
            :title="$t('namespace files.revisions.history')"
            top="10vh"
            width="min(1200px, 90vw)"
            appendToBody
        >
            <Revisions
                v-if="revisionsHistory.visible"
                :lang="revisionsHistory.path.split('.').pop()!"
                :revisions="revisionsHistory.revisions"
                :revisionSource="fetchRevisionSource"
                @restore="restore"
                :editRouteQuery="false"
                class="revision-history-dialog-body"
            >
                <template #crud="{revision}">
                    <Crud permission="FLOW" :detail="{resourceType: 'NAMESPACE_FILE', namespace: route.params.namespace, path: revisionsHistory.path, revision}" />
                </template>
            </Revisions>
        </KsDialog>

        <KsMenu
            v-if="tabContextMenu.visible"
            ref="tabContextMenuEl"
            :style="{
                left: `${tabContextMenu.x}px`,
                top: `${tabContextMenu.y}px`,
            }"
            class="tabs-context"
            data-test="file-explorer-context-menu"
            @click="hideTabContextMenu"
        >
            <KsMenuItem index="create-file" data-test="file-explorer-namespace-files-create-file" :disabled="!canManageFiles" @click="toggleDialog(true, 'file')">
                {{ $t("namespace files.create.file") }}
            </KsMenuItem>
            <KsMenuItem index="create-folder" data-test="file-explorer-create-folder" :disabled="!canManageFiles" @click="toggleDialog(true, 'folder')">
                {{ $t("namespace files.create.folder") }}
            </KsMenuItem>
        </KsMenu>
    </div>
</template>

<script lang="ts">
    import {InjectionKey, Ref} from "vue"
    import {EditorTabProps} from "./FlowFileEditorTab.vue"

    export const FILES_OPEN_TAB_INJECTION_KEY = Symbol("files-open-tab-injection-key") as InjectionKey<(tab: EditorTabProps) => void>
    /** Returns whether a tab was actually open for that path, so callers can reopen it elsewhere. */
    export const FILES_CLOSE_TAB_INJECTION_KEY = Symbol("files-close-tab-injection-key") as InjectionKey<(tab: {path: string; folder?: boolean}) => boolean>
    /** Points the tabs open at `from`, or under it when it is a folder, at `to`, keeping unsaved edits. */
    export const FILES_MOVE_TABS_INJECTION_KEY = Symbol("files-move-tabs-injection-key") as InjectionKey<(move: {from: string; to: string}) => void>
    export const FILES_ACTIVE_PATH_INJECTION_KEY = Symbol("files-active-path-injection-key") as InjectionKey<Readonly<Ref<string | undefined>>>
</script>

<script lang="ts" setup>
    import {ref, computed, inject, watch, useTemplateRef} from "vue"
    import {useRoute} from "vue-router"
    import {onClickOutside, onKeyStroke} from "@vueuse/core"
    import {apiUrl} from "override/utils/route"
    import {useNamespacesStore} from "override/stores/namespaces"
    import {safePath} from "../../composables/useBaseNamespaces"
    import {handled} from "../../utils/kestraHttp"
    import * as Utils from "../../utils/utils"
    import FileExplorerEmpty from "../../assets/icons/file_explorer_empty.svg"
    import Magnify from "vue-material-design-icons/Magnify.vue"
    import FilePlus from "vue-material-design-icons/FilePlus.vue"
    import FolderPlus from "vue-material-design-icons/FolderPlus.vue"
    import Upload from "vue-material-design-icons/Upload.vue"
    import FolderDownloadOutline from "vue-material-design-icons/FolderDownloadOutline.vue"
    import TypeIcon from "../utils/icons/Type.vue"
    import {KsInput, KsTree, type KsTreeInstance, type TreeOptionProps} from "@kestra-io/design-system"
    import {useI18n} from "vue-i18n"
    import {useRestrictDropTo} from "../../composables/useRestrictDropTo"
    import {useToast} from "../../utils/toast"
    import {
        ElTreeNode,
        getFileNameWithExtension,
        isDirectory,
        TreeNode,
        TreeNodeFile,
        useFileExplorerStore,
    } from "../../stores/fileExplorer"
    import Revisions, {Revision} from "../layout/Revisions.vue"
    import {FILES_REFRESH_CONTENT_INJECTION_KEY} from "./FlowFileEditorTab.vue"
    import Crud from "override/components/auth/Crud.vue"
    import {useAuthStore} from "override/stores/auth"
    import resource from "../../models/resource"
    import action from "../../models/action"

    const DIALOG_DEFAULTS:Dialog = {
        visible: false,
        type: "file",
        name: undefined,
        folder: undefined,
        path: undefined,
    }

    const RENAME_DEFAULTS:Dialog = {
        visible: false,
        type: "file",
        name: undefined,
        old: undefined,
    }

    const props = defineProps<{
        currentNS?: string | null;
    }>()

    const openTab = inject(FILES_OPEN_TAB_INJECTION_KEY)
    const closeTab = inject(FILES_CLOSE_TAB_INJECTION_KEY)
    const moveTabs = inject(FILES_MOVE_TABS_INJECTION_KEY, undefined)
    const refreshTabContent = inject(FILES_REFRESH_CONTENT_INJECTION_KEY, undefined)
    const activePath = inject(FILES_ACTIVE_PATH_INJECTION_KEY, undefined)

    // exposed so parents (e.g. the dedicated empty state) can reuse the
    // create dialog instead of duplicating file-creation logic
    defineExpose({
        openCreationDialog: (type: "file" | "folder" = "file") => toggleDialog(true, type),
    })

    const route = useRoute()
    const namespacesStore = useNamespacesStore()
    const filesStore = useFileExplorerStore()
    const authStore = useAuthStore()

    watch(
        () => props.currentNS,
        (newNS) => {
            if(newNS){
                filesStore.namespaceId = newNS
                filesStore.loadNodes()
            }
        },
    )

    if(props.currentNS){
        filesStore.namespaceId = props.currentNS
    }

    interface Dialog{
        visible: boolean;
        type: "file" | "folder";
        name?: string;
        folder?: string;
        path?: string;
        old?: string;
        node?: ElTreeNode;
    }

    const filter = ref<string>("")
    const dialog = ref<Dialog>({...DIALOG_DEFAULTS})
    const renameDialog = ref<Dialog>({...RENAME_DEFAULTS})
    const isRenaming = ref(false)
    const sidebar = ref<HTMLElement>()
    const {start: startRestrictDrop, isOutside: isDropOutsideSidebar} = useRestrictDropTo(sidebar)
    const tree = ref<KsTreeInstance<TreeNode>>()
    const filePicker = ref<HTMLInputElement>()
    const folderPicker = ref<HTMLInputElement>()
    type DropdownInstance = {handleClose: () => void; handleOpen: () => void}
    const dropdowns = ref<Record<string, DropdownInstance>>({})

    function setDropdownRef(id: string, el: unknown) {
        if (el) {
            dropdowns.value[id] = el as DropdownInstance
        }
    }
    const revisionsHistory = ref<{ visible: boolean, path: string, revisions: Revision[] }>({visible: false, path: "", revisions: []})
    const confirmation = ref<{ visible: boolean; data?: TreeNode; nodes?: TreeNode[] }>({visible: false, nodes: []})
    const nodeBeforeDrag = ref<{
        parent: string;
        path: string;
    }>()
    const tabContextMenu = ref<{ visible: boolean; x: number; y: number }>({visible: false, x: 0, y: 0})
    const tabContextMenuEl = useTemplateRef("tabContextMenuEl")
    const selectedNodes = ref<string[]>([])
    const selectionMode = computed(() => selectedNodes.value.length > 1)
    const lastClickedIndex = ref<number | null>(null)
    const bulkDragSiblings = ref<{ path: string; fileName: string }[]>()

    const selectedFiles = computed(() => {
        return selectedNodes.value.map(id => filesStore.getPath(id)).filter((p): p is string => !!p)
    })

    const flatTree = computed(() => {
        return flattenTree(filesStore.fileTree ?? [])
    })

    const {t} = useI18n()
    const toast = useToast()

    const namespaceId = computed<string>(() => props.currentNS ?? route.params.namespace as string)

    // Namespace files write operations (create / import / rename / delete) all hit
    // endpoints guarded by NAMESPACE:MANAGE_FILES; gate the matching UI actions so a
    // read-only user sees them disabled instead of triggering a rejected request.
    const canManageFiles = computed<boolean>(() =>
        authStore.user?.isAllowed(resource.NAMESPACE, action.MANAGE_FILES, namespaceId.value) ?? false,
    )

    const multiSelected = computed(() => selectedNodes.value.length > 1)

    const deletionMessage = computed((): {keypath: string, params: Record<string, string | number>} => {
        const files = confirmation.value.nodes?.filter(n => n.type === "File") ?? []
        const folders = confirmation.value.nodes?.filter(n => n.type === "Directory") ?? []
        if (folders.length === 1) return {keypath: "namespace files.dialog.deletion.folder_single", params: {name: folders[0].fileName}}
        if (files.length === 1) return {keypath: "namespace files.dialog.deletion.file_single", params: {name: files[0].fileName}}
        if (folders.length > 0 && files.length > 0) return {keypath: "namespace files.dialog.deletion.mixed", params: {folders: folders.length, files: files.length}}
        if (folders.length > 0) return {keypath: "namespace files.dialog.deletion.folders", params: {count: folders.length}}
        return {keypath: "namespace files.dialog.deletion.files", params: {count: files.length}}
    })

    function nodeClass(data: TreeNode) {
        if (selectedNodes.value.includes(data.id)) {
            return "is-selected"
        }
        return ""
    }

    const treeProps: TreeOptionProps = {
        class: (data) => nodeClass(data as TreeNode),
        isLeaf: "leaf",
    }

    interface FlatTreeNode {
        path: string
        fileName: string
        id: string
    }

    function flattenTree(itemsArr: TreeNode[], parentPath = ""): FlatTreeNode[] {
        const result: FlatTreeNode[] = []
        for (const item of itemsArr) {
            const fullPath = `${parentPath}${item.fileName}`
            result.push({path: fullPath, fileName: item.fileName, id: item.id})
            if (isDirectory(item) && item.children?.length > 0) {
                result.push(...flattenTree(item.children, `${fullPath}/`))
            }
        }
        return result.filter(i => i.path)
    }

    function handleNodeClick(data: TreeNode, node: ElTreeNode, event: MouseEvent | null = null) {
        const path = filesStore.getPath(node.data.id) ?? ""
        const flatList = flatTree.value
        const currentIndex = flatList.findIndex(item => item.path === path)
        if (currentIndex === -1) return

        const isCtrl = !!event && (event.ctrlKey || event.metaKey)
        const isShift = !!event && event.shiftKey

        if (isShift) {
            let anchorIndex = lastClickedIndex.value

            if (anchorIndex === null) {
                if (selectedNodes.value.length === 1) {
                    const anchorId = selectedNodes.value[0]
                    const anchorPath = filesStore.getPath(anchorId) ?? ""
                    const idx = flatList.findIndex(i => i.path === anchorPath)
                    anchorIndex = idx !== -1 ? idx : currentIndex
                } else {
                    anchorIndex = currentIndex
                }
            }

            const start = Math.min(anchorIndex, currentIndex)
            const end = Math.max(anchorIndex, currentIndex)
            const slice = flatList.slice(start, end + 1)

            selectedNodes.value = slice.map(item => item.id)

            if (selectedNodes.value.length == 1){
                tree.value?.setCurrentKey(selectedNodes.value[0])
            }

            syncTreeCurrentKey()
            return
        }

        if (isCtrl) {
            const isSelected = selectedNodes.value.includes(node.data.id)

            if (isSelected) {
                selectedNodes.value = selectedNodes.value.filter(id => id !== node.data.id)
            } else {
                selectedNodes.value.push(node.data.id)
            }
            lastClickedIndex.value = currentIndex

            syncTreeCurrentKey()
            return
        }

        selectedNodes.value = [node.data.id]
        lastClickedIndex.value = currentIndex
        syncTreeCurrentKey()

        if (data.leaf) {
            openTab?.({
                name: data.fileName,
                path,
                extension: data.fileName.split(".").pop() ?? "",
                flow: false,
                dirty: false,
            })
        }
    }

    function onRowClickWrapper(data: TreeNode, node: ElTreeNode, event: MouseEvent) {

        const target = event.target as HTMLElement
        if (target.closest("input, .neon-checkbox, .checkbox")) {
            return
        }
        const isCtrl = event.ctrlKey || event.metaKey
        const isShift = event.shiftKey

        if (selectionMode.value && !isShift && !isCtrl) {
            selectedNodes.value = [node.data.id]

            const flatList = flatTree.value
            lastClickedIndex.value = flatList.findIndex(
                i => i.id === node.data.id,
            )

            syncTreeCurrentKey()

            if (data.leaf) {
                openTab?.({
                    name: data.fileName,
                    path: filesStore.getPath(node.data.id) ?? "",
                    extension: data.fileName.split(".").pop()!,
                    flow: false,
                    dirty: false,
                })
            }
            return
        }
        handleNodeClick(data, node, event)
    }

    function onRootClick(event: MouseEvent) {
        const target = event.target as HTMLElement
        if (target.closest("[role='treeitem'], .filename, .neon-checkbox, button, input, .name-field")) {
            return
        }
        selectedNodes.value = []
        lastClickedIndex.value = null
        syncTreeCurrentKey()
    }

    function syncTreeCurrentKey() {
        const treeRef = tree.value
        if (!treeRef) return

        if (selectedNodes.value.length === 1) {
            treeRef.setCurrentKey(selectedNodes.value[0])
        } else {
            treeRef.setCurrentKey(null)
        }
    }

    let revealRequest = 0

    async function revealActiveFile(path: string | undefined) {
        const request = ++revealRequest
        const segments = path?.split("/") ?? []
        for (let depth = 1; depth < segments.length; depth++) {
            const folder = filesStore.findNodeByPath(segments.slice(0, depth).join("/"))
            const node = folder ? tree.value?.getNode(folder.id) : undefined
            if (!node) break
            if (!node.expanded) {
                await new Promise<void>(resolve => node.expand(resolve))
                if (request !== revealRequest) return
            }
        }
        const file = path ? filesStore.findNodeByPath(path) : null
        selectedNodes.value = file ? [file.id] : []
        lastClickedIndex.value = file ? flatTree.value.findIndex(i => i.id === file.id) : null
        syncTreeCurrentKey()
    }

    watch(
        () => [activePath?.value, filesStore.rootLoaded, tree.value] as const,
        ([path, rootLoaded, treeRef]) => {
            if (activePath && rootLoaded && treeRef) {
                revealActiveFile(path)
            }
        },
        {immediate: true, flush: "post"},
    )

    function toggleCheckboxSelection(checked: boolean, node: ElTreeNode) {
        const path = filesStore.getPath(node.data.id) ?? ""
        const nodeId = node.data.id
        if (checked) {
            if (!selectedNodes.value.includes(nodeId)) {
                selectedNodes.value.push(nodeId)
            }
            const flatList = flatTree.value
            lastClickedIndex.value = flatList.findIndex(i => i.path === path)
            syncTreeCurrentKey()
            return
        }
        selectedNodes.value = selectedNodes.value.filter(id => id !== nodeId)
        if(selectedNodes.value.length === 0){
            lastClickedIndex.value = null
        }
        syncTreeCurrentKey()
    }

    async function fetchRevisionSource(revision: number): Promise<string> {
        const {content, notFound} = await namespacesStore.readFile({namespace: namespaceId.value, path: revisionsHistory.value.path, revision})
        // readFile silences the global 404 toast, so surface the missing revision here rather than
        // rendering a silent empty diff.
        if (notFound) {
            toast.error(t("namespace files.revisions.load_error", {revision}))
        }
        return content ?? ""
    }

    async function restore(source: string) {
        const path = revisionsHistory.value.path

        await namespacesStore.saveOrCreateFile({
            namespace: namespaceId.value,
            path,
            content: source,
        })

        toast.success(t("namespace files.revisions.restore.success"))

        if (refreshTabContent) {
            refreshTabContent.value[path] = {content: source}
        }

        openTab?.({
            name: path.split("/").pop()!,
            path,
            extension: path.split(".").pop()!,
            flow: false,
            dirty: false,
        })

        const newRevision = revisionsHistory.value.revisions.map(r => r.revision).sort((a, b) => a - b).reverse()[0] + 1
        revisionsHistory.value.revisions = [...revisionsHistory.value.revisions, {
            revision: newRevision,
            source: source,
        }]
    }

    async function removeSelectedFiles(_data?: unknown, node?: ElTreeNode) {
        // Guards the keyboard-delete path, which bypasses the disabled context-menu item
        if (!canManageFiles.value) return
        if (selectedFiles.value.length <= 1 && node) {
            selectedNodes.value = [node.data.id]
        }
        const nodes = selectedFiles.value.map((filePath) => {
            return filesStore.findNodeByPath(filePath)
        })
        confirmRemove(nodes)
    }

    function chooseSearchResults(item: string) {
        const name = item.split("/").pop()
        if(!name) return
        openTab?.({
            name,
            extension: item.split(".").pop()!,
            path: item,
            flow: false,
            dirty: false,
        })
        filter.value = ""
    }

    function toggleDropdown(id: string) {
        hideTabContextMenu()
        const path = filesStore.getPath(id) ?? ""
        if (!selectedNodes.value.includes(id)) {
            selectedNodes.value = [id]
            const flatList = flatTree.value
            lastClickedIndex.value = flatList.findIndex(i => i.path === path)
        }

        for(const dd in dropdowns.value){
            if(dd !== id){
                dropdowns.value[dd]?.handleClose()
            }
        }
        if(typeof dropdowns.value[id]?.handleOpen === "function") {
            dropdowns.value[id].handleOpen()
        }
    }

    async function dialogHandler() {
        if (!canManageFiles.value) return
        if (dialog.value.type === "file") {
            await addFile({creation: true})
        } else {
            await addFolder(undefined, true)
        }
    }

    function toggleDialog(isShown: boolean, type?: "file" | "folder", node?: ElTreeNode | string) {
        if (isShown) {
            let folder
            if (typeof node === "object" && node?.data?.leaf === false) {
                folder = filesStore.getPath(node.data.id)
            } else {
                const selectedKey = tree.value?.getCurrentKey ? tree.value.getCurrentKey() : null
                const selectedNode = selectedKey ? tree.value?.getNode(selectedKey) : null
                if (selectedNode?.data?.leaf === false) {
                    node = selectedNode.data.id
                    folder = filesStore.getPath(selectedNode.data.id)
                }
            }
            if(!type) return
            dialog.value.visible = true
            dialog.value.type = type
            dialog.value.folder = folder
        } else {
            dialog.value.visible = false
            dialog.value = {...DIALOG_DEFAULTS}
        }
    }

    function toggleRenameDialog(isShown: boolean, type?: "file" | "folder", name?: string, node?: ElTreeNode) {
        if (isShown && type) {
            renameDialog.value = {
                visible: true,
                type,
                name,
                old: name,
                node,
            }
        } else {
            renameDialog.value = {...RENAME_DEFAULTS}
        }
    }

    async function renameItem() {
        // The Enter handler on the dialog is not gated by the button's disabled state, so
        // without this a second Enter fires a duplicate rename whose `old` path is already gone.
        if (!canManageFiles.value || isRenaming.value) return

        const {node, old: oldName, name: newName} = renameDialog.value
        if (!newName) return

        const path = node?.data.id ? filesStore.getPath(node.data.id) ?? "" : ""
        const start = path.substring(0, path.lastIndexOf("/") + 1)
        const oldPath = `${start}${oldName}`
        const newPath = `${start}${newName}`

        isRenaming.value = true
        try {
            await namespacesStore.renameFileDirectory({
                namespace: namespaceId.value,
                old: oldPath,
                new: newPath,
            })
        } catch (error) {
            handled(error)
            // The tree is left untouched on purpose: it used to be renamed before the response
            // arrived, so a refused rename (an existing name answers 500) still looked applied.
            console.error(`Failed to rename ${oldPath} to ${newPath}`, error)
            toast.error(t("namespace files.rename.error", {name: newName}))
            return
        } finally {
            isRenaming.value = false
        }

        if (node) {
            const treeNode = tree.value?.getNode(node.data.id)
            if (treeNode) {
                treeNode.data.fileName = newName
            }
        }
        renameDialog.value = {...RENAME_DEFAULTS}

        // Tabs are keyed by path, so a renamed file or folder left them pointing at a path that
        // no longer exists. Move them across, unsaved edits included.
        moveTabs?.({from: oldPath, to: newPath})
    }

    function onNodeDragStart(draggingNode: ElTreeNode) {
        startRestrictDrop()

        nodeBeforeDrag.value = {
            parent: draggingNode.parent?.data.id,
            path: filesStore.getPath(draggingNode.data.id) ?? "",
        }
    
        bulkDragSiblings.value = undefined

        const isBulkDrag = selectedNodes.value.length > 1 && selectedNodes.value.includes(draggingNode.data.id)
        if (!isBulkDrag) {
            return
        }

        // handle bulk drag
        const draggedPath = nodeBeforeDrag.value.path
        const selectedPaths = selectedFiles.value

        if (selectedPaths.some(p => draggedPath.startsWith(`${p}/`))) {
            return
        }

        bulkDragSiblings.value = selectedNodes.value
            // ignore the main node
            .filter(id => id !== draggingNode.data.id)
            .map(id => filesStore.getPath(id))
            .filter((path): path is string => !!path && !selectedPaths.some(p => p !== path && path.startsWith(`${p}/`)))
            .map(path => ({path, fileName: path.split("/").pop() ?? ""}))
    }

    function allowDrop(draggingNode: ElTreeNode, dropNode: ElTreeNode, dropType: string) {
        if (dropType === "inner" && dropNode.data?.leaf) {
            return false
        }
        const targetFolder = dropType === "inner" ? dropNode : dropNode.parent
        return targetFolder !== draggingNode.parent || Boolean(bulkDragSiblings.value?.length)
    }

    async function nodeMoved(draggedNode: ElTreeNode) {
        // Guards the drag-and-drop move path, which bypasses the disabled toolbar actions
        if (!canManageFiles.value) {
            tree.value?.remove(draggedNode)
            tree.value?.append(draggedNode.data, nodeBeforeDrag.value?.parent)
            return
        }
        const oldPath = nodeBeforeDrag.value?.path ?? ""
        const newPath = filesStore.getPath(draggedNode.data.id) ?? ""

        if (newPath !== oldPath) {
            try {
                await namespacesStore.moveFileDirectory({
                    namespace: namespaceId.value,
                    old: oldPath,
                    new: newPath,
                })
            } catch {
                tree.value?.remove(draggedNode)
                tree.value?.append(draggedNode.data, nodeBeforeDrag.value?.parent)
                bulkDragSiblings.value = undefined
                return
            }
            moveTabs?.({from: oldPath, to: newPath})
        }

        const siblings = bulkDragSiblings.value
        bulkDragSiblings.value = undefined

        // handle siblings move
        const targetFolder = newPath.includes("/") ? newPath.substring(0, newPath.lastIndexOf("/")) : ""
        const moves = (siblings ?? [])
            .map((sibling) => ({old: sibling.path, new: targetFolder ? `${targetFolder}/${sibling.fileName}` : sibling.fileName}))
            .filter((move) => move.old !== move.new)
        if (!moves.length) {
            return
        }

        const results = await Promise.allSettled(moves.map(async (move) => {
            await namespacesStore.moveFileDirectory({
                namespace: namespaceId.value,
                ...move,
            })
            moveTabs?.({from: move.old, to: move.new})
        }))

        await filesStore.loadNodes()
        revealActiveFile(activePath?.value)

        const failedCount = results.filter(r => r.status === "rejected").length

        if (failedCount > 0) {
            return toast.error(t("namespace files.move.bulk_error", {count: failedCount}))
        }
        return toast.success(t("namespace files.move.bulk_success"))
    }

    const creation_name = ref<InstanceType<typeof KsInput>>()
    const renaming_name = ref<InstanceType<typeof KsInput>>()

    function focusCreationInput() {
        if (creation_name.value?.focus) {
            creation_name.value.focus()
        } else {
            (creation_name.value?.$el as HTMLElement | undefined)?.querySelector("input")?.focus()
        }
    }

    function focusRenamingInput() {
        if (renaming_name.value?.focus) {
            renaming_name.value.focus()
        } else {
            (renaming_name.value?.$el as HTMLElement | undefined)?.querySelector("input")?.focus()
        }
    }

    async function importFiles(event: Event) {
        const importedFiles = (event.target as HTMLInputElement).files
        if (!importedFiles || !canManageFiles.value) return
        try {
            // Awaited so the success toast only fires once the upload actually
            // succeeds; a rejected upload (e.g. missing permission) surfaces the error instead
            await filesStore.importFiles(importedFiles)
            toast.success(t("namespace files.import.success"))
        } catch (error) {
            toast.requestError(error, t("namespace files.import.error"))
        } finally {
            (event.target as HTMLInputElement).value = ""
            dialog.value = {...DIALOG_DEFAULTS}
            revealActiveFile(activePath?.value)
        }
    }

    function exportFiles() {
        namespacesStore.exportFileDirectory({
            namespace: namespaceId.value,
        })
    }

    async function addFile({file, creation, shouldReset = true}: { file?: Omit<TreeNodeFile, "id" | "type">; creation?: boolean; shouldReset?: boolean }) {
        let FILE: Omit<TreeNodeFile, "id" | "type">
        if (creation && dialog.value.name) {
            const [fileName, extension] = getFileNameWithExtension(dialog.value.name.trim())
            FILE = {fileName, extension, content: "", leaf: true}
        } else {
            if(!file) return
            FILE = file
        }

        const parentFolder = dialog.value.folder
        const {path, file: createdFile} = await filesStore.addFile(FILE, parentFolder, creation)
        if (creation) {
            if(path === undefined || createdFile === undefined) return
            reloadFolder(parentFolder)
            openTab?.({
                name: createdFile.fileName,
                path,
                extension: createdFile.extension ?? "",
                flow: false,
                dirty: false,
            })
            dialog.value.folder = path.substring(0, path.lastIndexOf("/"))
        }

        if (shouldReset) {
            dialog.value = {...DIALOG_DEFAULTS}
        }
    }

    function confirmRemove(nodes: (TreeNode | null | undefined)[]) {
        confirmation.value = {
            visible: true,
            nodes: nodes.filter((n): n is TreeNode => Boolean(n)),
        }
    }

    async function removeItems() {
        if(confirmation.value.nodes === undefined) return
        const results = await Promise.allSettled(confirmation.value.nodes.map(async (node) => {
            const path = filesStore.getPath(node.id) ?? ""
            try {
                await namespacesStore.deleteFileDirectory({
                    namespace: props.currentNS ?? route.params.namespace as string,
                    path,
                })
                tree.value?.remove(node)
                closeTab?.({
                    path,
                    folder: !node.leaf,
                })
            } catch (error) {
                console.error(`Failed to delete file: ${node.fileName}`, error)
                throw error
            }
        }))
        confirmation.value = {visible: false, nodes: []}

        const failedCount = results.filter(r => r.status === "rejected").length

        if (failedCount === 0) {
            toast.success(t("namespace files.delete.bulk_success"))
        } else if (failedCount < results.length) {
            toast.error(t("namespace files.delete.bulk_partial_error", {totalCount: results.length, failedCount}))
        } else {
            toast.error(t("namespace files.delete.all_failed_error"))
        }
    }

    async function addFolder(folder?: {fileName: string, children?: TreeNode[]}, creation?: boolean) {
        const parentPath = dialog.value.folder || ""
        const payload = {
            fileName: dialog.value.name?.trim() ?? "unknown",
            parentPath,
            ...folder,
        }
        dialog.value = {...DIALOG_DEFAULTS}
        await filesStore.addFolder(payload, creation)
        reloadFolder(parentPath)
    }

    /** Re-fetches an already loaded folder, since the tree only diffs its own root level and would otherwise stay stale until a refresh. */
    function reloadFolder(path?: string) {
        const node = path ? tree.value?.getNode(filesStore.findNodeByPath(path)?.id) : undefined
        if (!node?.loaded) {
            return
        }
        node.loaded = false
        node.expand()
    }

    async function showRevisionsHistory(data: TreeNode) {
        revisionsHistory.value.path = filesStore.getPath(data.id) ?? ""
        revisionsHistory.value.revisions = (await namespacesStore.fileRevisions({
            namespace: namespaceId.value,
            path: revisionsHistory.value.path,
        }))
        revisionsHistory.value.visible = true
    }

    function copyPath(name: TreeNode) {
        const path = filesStore.getPath(name.id) ?? ""
        try {
            Utils.copy(path)
            toast.success(t("namespace files.path.success"))
        } catch {
            toast.error(t("namespace files.path.error"))
        }
    }

    function exportFile(file: TreeNode) {
        // `getPath` resolves the tree's own uid; it used to be handed Element Plus's numeric
        // internal node id, which never matched, so the request asked for the namespace root
        // and silently downloaded nothing.
        const path = filesStore.getPath(file.id)
        if (!path) {
            toast.error(t("namespace files.export_error", {name: file.fileName}))
            return
        }

        Utils.downloadUrl(`${apiUrl()}/namespaces/${namespaceId.value}/files?path=/${safePath(path)}`, file.fileName)
    }

    function onTabContextMenu(event: MouseEvent) {
        tabContextMenu.value = {
            visible: true,
            x: event.clientX,
            y: event.clientY,
        }
    }

    function hideTabContextMenu() {
        tabContextMenu.value.visible = false
    }

    onClickOutside(() => tabContextMenuEl.value?.$el, hideTabContextMenu)

    onKeyStroke("Escape", () => {
        if (tabContextMenu.value.visible) hideTabContextMenu()
    })

</script>

<style scoped>

.revision-history-dialog-body {
    /* We subtract the dialog margins and title height (78px) */
    height: calc(100vh - (var(--kel-dialog-margin-top) * 2) - 78px);
}

.dialog-label {
    padding-bottom: var(--ks-spacing-1);
}

.parent-folder-label {
    padding-block: var(--ks-spacing-1);
}

.dialog-field {
    margin-bottom: var(--ks-spacing-4);
}

.sidebar {
    padding: var(--ks-spacing-2);
    background: var(--ks-bg-surface);
    border-right: 1px solid var(--ks-border-default);
    overflow-x: hidden;
    min-width: calc(20% - 11px);
    width: 20%;

    & .toolbar,
    & .toolbar-actions {
        display: flex;
    }

    & .tree-node-dropdown {
        width: 100%;
    }

    .filter {
        --ks-select-height: 32px;
        --ks-select-padding: 4px 0 4px 12px;
    }

    .empty {
        margin: var(--ks-spacing-5);
        position: relative;
        top: 100px;
        text-align: center;
        color: var(--ks-text-secondary);

        & img {
            margin-bottom: 2rem;
        }

        & h3 {
            font-size: var(--ks-font-size-lg);
            font-weight: 500;
            margin-bottom: 0.5rem;
            color: var(--ks-text-secondary);
        }

        & p {
            font-size: var(--ks-font-size-sm);
        }
    }

    & .toolbar .toolbar-actions .toolbar-button {
        border: 0;
        background: none;
        outline: none;
        opacity: 0.5;
        padding-inline: var(--ks-spacing-2);
    }

    .hidden {
        display: none;
    }

    .filename {
        font-size: var(--ks-font-size-sm);

        &:hover {
            color: var(--ks-text-link);
        }
    }

    ul.tabs-context {
        /* Element Plus falls back to a light primary tint for the hover fill, which is near-white in dark mode */
        --kel-menu-bg-color: var(--ks-bg-elevated);
        --kel-menu-hover-bg-color: var(--ks-bg-hover-elevated);
        --kel-menu-text-color: var(--ks-text-primary);
        --kel-menu-hover-text-color: var(--ks-text-primary);

        position: fixed;
        z-index: var(--ks-z-top);
        border: 1px solid var(--ks-border-strong);
        border-radius: var(--ks-radius-base);
        box-shadow: 0 8px 24px 0 var(--ks-shadow-elevated);

        & li {
            height: 30px;
            padding: var(--ks-spacing-4);
            font-size: var(--ks-font-size-sm);
            color: var(--ks-text-primary);
        }
    }

    & .file-tree {
        margin-top: var(--ks-spacing-4);
        height: calc(100% - 64px);
        overflow: auto;
        background: var(--ks-bg-surface);

        & .filename.is-highlighted {
            color: var(--ks-btn-primary-text);
        }
    }

    & .tree-node-hitbox {
        width: 100%;
        flex: 1;
        display: flex;
        align-items: center;
    }

    .item-line{
        display: flex;
        align-items: center;

        & .item-prefix {
            margin-right: var(--ks-spacing-2);
        }
    }
}
</style>

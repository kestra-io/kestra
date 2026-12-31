<template>
    <div class="h-100 d-flex flex-column">
        <img
            v-if="['jpg', 'jpeg', 'png', 'gif', 'webp', 'webm', 'avif'].includes(extension)"
            :src="fileUrl"
            class="image-preview"
        >
        <div v-else-if="bigFile || binaryFile" class="file-download-warning" data-test="file-download-warning">
            <KsAlert type="warning" :closable="false">
                {{ bigFile ? $t("file_preview.big_file_download_only", {size: humanSize}) : $t("file_preview.binary_file_warning") }}
            </KsAlert>
            <KsButtonGroup>
                <KsButton v-if="!bigFile" data-test="binary-file-open-anyway" @click="openAnyway()">
                    {{ $t("file_preview.open_anyway") }}
                </KsButton>
                <KsButton
                    type="primary"
                    tag="a"
                    :href="fileUrl"
                    :download="name"
                    :icon="Download"
                    rel="noopener noreferrer"
                >
                    {{ $t("download") }}
                </KsButton>
            </KsButtonGroup>
        </div>
        <KsEditor
            v-else
            v-bind="editorBindings"
            id="flowFileEditorTab"
            ref="editorRefElement"
            class="flex-1"
            :modelValue="previewSource ?? source"
            :original="previewSource ? source : undefined"
            :schemaType="flow ? 'flow': undefined"
            :lang="lang"
            :navbar="false"
            :readOnly="flow && (flowStore.isReadOnly || previewSource !== undefined)"
            :path="path"
            :options="{
                creating: isCreating,
                diffOverviewBar: false,
                scrollKey: editorScrollKey,
                diffSideBySide: false,
                editor: {padding: {top: 16}},
            }"
            @update:model-value="editorUpdate"
            @cursor="updatePluginDocumentation"
            @save="flow ? saveFlowYaml(): saveFileContent()"
            @execute="execute"
            @mouse-move="(e) => highlightHoveredTask(e.target?.position?.lineNumber)"
            @mouse-leave="() => highlightHoveredTask(-1)"
        >
            <template #absolute>
                <ContentSave v-if="!flow" :class="{'save-disabled': !isDirty}" @click="isDirty && saveFileContent()" />
            </template>
            <template v-if="playgroundStore.enabled" #widget-content>
                <PlaygroundRunTaskButton :taskId="highlightedLines?.taskId" />
            </template>
        </KsEditor>
    </div>
</template>

<script lang="ts">
    export const FILES_SET_DIRTY_INJECTION_KEY = Symbol("files-set-dirty-injection-key") as InjectionKey<(payload: { path: string; dirty: boolean }) => void>
    export const FILES_UPDATE_CONTENT_INJECTION_KEY = Symbol("files-update-content-injection-key") as InjectionKey<(payload: { path: string; content: string }) => void>
    // Shared channel that lets actions outside the editor (e.g. restoring a revision)
    // push fresh content into an already-open file tab so it refreshes in place.
    // Keyed by file path; the entry object reference changes on each push so the
    // editor tab can react even when restoring the same content twice.
    export const FILES_REFRESH_CONTENT_INJECTION_KEY = Symbol("files-refresh-content-injection-key") as InjectionKey<Ref<Record<string, { content: string }>>>

    export interface EditorTabProps {
        name: string;
        extension: string;
        path: string;
        flow: boolean;
        dirty: boolean;
    }
</script>

<script setup lang="ts">
    import {computed, onActivated, onMounted, ref, provide, onBeforeUnmount, watch, InjectionKey, inject, type Ref} from "vue"
    import {useRoute} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {apiUrl} from "override/utils/route"
    import {safePath} from "../../composables/useBaseNamespaces"
    import {confirmOutdatedFileSave} from "../../utils/confirmOutdatedSave"
    import type * as monaco from "monaco-editor/editor/editor.api"

    import {EDITOR_CURSOR_INJECTION_KEY, EDITOR_WRAPPER_INJECTION_KEY} from "../no-code/injectionKeys"
    import {usePluginsStore} from "../../stores/plugins"
    import {useFlowStore} from "../../stores/flow"
    import {useFlowEditorActions} from "../flows/useFlowEditorActions"
    import {useNamespacesStore} from "override/stores/namespaces"
    import {useMiscStore} from "override/stores/misc"
    import {useAiEnabled} from "../../composables/useAiEnabled"
    import {useProductTourStore} from "../../stores/productTour"
    import useFlowEditorRunTaskButton from "../../composables/playground/useFlowEditorRunTaskButton"

    import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
    import {KsEditor} from "@kestra-io/design-system"
    import {useEditorBindings} from "../../composables/useEditorBindings"

    import ContentSave from "vue-material-design-icons/ContentSave.vue"
    import Download from "vue-material-design-icons/Download.vue"
    import {humanFileSize} from "../../utils/utils"
    import PlaygroundRunTaskButton from "./PlaygroundRunTaskButton.vue"
    import {FILES_CLOSE_TAB_INJECTION_KEY} from "./FileExplorer.vue"

    const route = useRoute()
    const {t} = useI18n()

    const {save} = useFlowEditorActions()
    const flowStore = useFlowStore()
    const editorBindings = useEditorBindings()

    const cursor = ref()

    // Ctrl/⌘+Alt+Shift+K opens the AI Copilot (the v2 context-dock tab). Suppressed during the
    // guided onboarding tour.
    const toggleAiShortcut = (event: KeyboardEvent) => {
        if (tourStore.isGuidedActive || !aiEnabled.value) {
            return
        }
        if (event.code === "KeyK" && (event.ctrlKey || event.metaKey) && event.altKey && event.shiftKey && props.flow) {
            event.preventDefault()
            event.stopPropagation()
            event.stopImmediatePropagation()
            miscStore.openCopilot()
        }
    }

    provide(EDITOR_CURSOR_INJECTION_KEY, cursor)

    const props = defineProps<EditorTabProps>()

    provide(EDITOR_WRAPPER_INJECTION_KEY, props.flow)

    const sourceNS = ref("")
    const savedSourceNS = ref("")

    const source = computed(() => props.flow ? flowStore.flowYaml : sourceNS.value)
    const savedSource = computed(() => props.flow ? flowStore.flowYamlOrigin : savedSourceNS.value)

    const previewSource = computed(() => props.flow ? flowStore.previewSource : undefined)

    /** 1MB */
    const BIG_FILE_THRESHOLD = 1024 * 1024
    const BINARY_EXTENSIONS = ["pdf", "zip", "gz", "tgz", "tar", "7z", "rar", "jar", "bin", "exe", "dll", "so", "class", "xls", "xlsx", "doc", "docx", "ppt", "pptx", "odt", "ods", "parquet", "avro", "orc", "ico", "bmp", "tif", "tiff", "mp3", "mp4", "mov", "wav", "woff", "woff2", "ttf"]

    const fileSize = ref<number>()
    const forceOpen = ref(false)
    const bigFile = computed(() => (fileSize.value ?? 0) >= BIG_FILE_THRESHOLD)
    const binaryFile = computed(() => !forceOpen.value && BINARY_EXTENSIONS.includes(props.extension?.toLowerCase()))

    function openAnyway() {
        forceOpen.value = true
        loadFile()
    }

    async function loadFile() {
        if (props.dirty || props.flow) return

        if (!fileNamespace.value) return

        try {
            const stats = await namespacesStore.fileMetadata({
                namespace: fileNamespace.value,
                path: props.path ?? "",
            })
            fileSize.value = stats?.size
        } catch {
            /** the size guard must not block the file when stats are unavailable */
            fileSize.value = undefined
        }
        if (bigFile.value || binaryFile.value) return

        // read before the content: a save landing in between is then reported instead of silently overwritten
        await namespacesStore.trackFileRevision({
            namespace: fileNamespace.value,
            path: props.path ?? "",
        })

        const result = await namespacesStore.readFile({
            namespace: fileNamespace.value,
            path: props.path ?? "",
        })

        if(result.notFound) {
            console.error(result.error)
            closeCurrentTab()
            return
        }

        if(result.error){
            console.error(result.error)
            return
        }

        if (result.content) {
            sourceNS.value = result.content
            savedSourceNS.value = result.content
        }
    }

    const closeTab = inject(FILES_CLOSE_TAB_INJECTION_KEY, () => false)

    function closeCurrentTab() {
        closeTab(props)
    }

    const isDirty = computed(() => source.value !== savedSource.value)

    watch(() => props.dirty, (newVal) => {
        if (!newVal && !props.flow) {
            savedSourceNS.value = sourceNS.value
        }
    })

    const setDirty = inject(FILES_SET_DIRTY_INJECTION_KEY)
    watch(isDirty, (newVal) => {
        if(props.path){
            setDirty?.({path: props.path, dirty: newVal})
        }
    })

    onMounted(() => {
        loadFile()
        window.addEventListener("keydown", handleGlobalSave)
        window.addEventListener("keydown", toggleAiShortcut)
    })

    const LANGS_WITH_WORKERS_MAP = {
        yaml: "yaml",
        yml: "yaml",
        json: "json",
        js: "javascript",
        ts: "typescript",
        jsx: "javascript",
        tsx: "typescript",
    }

    const lang = computed(() => {
        if (props.extension in LANGS_WITH_WORKERS_MAP) {
            return LANGS_WITH_WORKERS_MAP[props.extension as keyof typeof LANGS_WITH_WORKERS_MAP]
        }
        return undefined
    })

    onActivated(() => {
        loadFile()
    })

    onBeforeUnmount(() => {
        window.removeEventListener("keydown", handleGlobalSave)
        window.removeEventListener("keydown", toggleAiShortcut)
        pluginsStore.editorPlugin = undefined
    })

    const editorRefElement = ref<InstanceType<typeof KsEditor>>()

    const namespace = computed(() => flowStore.flow?.namespace)
    const fileNamespace = computed(() => (namespace.value ?? route.params?.namespace)?.toString())
    const humanSize = computed(() => fileSize.value === undefined ? "" : humanFileSize(fileSize.value))
    const fileUrl = computed(() => `${apiUrl()}/namespaces/${fileNamespace.value}/files?path=/${safePath(props.path)}`)
    const isCreating = computed(() => flowStore.isCreating)

    const timeout = ref<any>(null)

    const editorContent = computed(() => source.value)

    const pluginsStore = usePluginsStore()
    const namespacesStore = useNamespacesStore()
    const miscStore = useMiscStore()
    const tourStore = useProductTourStore()
    const aiEnabled = useAiEnabled()
    const hash = computed<number>(() => miscStore.configs?.pluginsHash ?? 0)

    const editorScrollKey = computed(() => {
        if (props.flow) {
            const ns = flowStore.flow?.namespace ?? ""
            const id = flowStore.flow?.id ?? ""
            return `flow:${ns}/${id}:code`
        }
        const ns = namespace.value
        if (ns && props.path) {
            return `file:${ns}:${props.path}`
        }
        return undefined
    })


    const updateContent = inject(FILES_UPDATE_CONTENT_INJECTION_KEY)

    // React to content pushed from outside the editor (e.g. restoring a revision):
    // refresh the already-open tab in place instead of relying on a close/reopen,
    // which is a no-op for an open file because the tab keeps the same cached uid.
    const externalContentUpdates = inject(FILES_REFRESH_CONTENT_INJECTION_KEY, undefined)
    watch(() => (props.path ? externalContentUpdates?.value[props.path] : undefined), (update) => {
        if (!update || props.flow) return
        sourceNS.value = update.content
        // restored content becomes the new clean baseline so the tab is not flagged dirty
        savedSourceNS.value = update.content
        if (props.path) {
            updateContent?.({path: props.path, content: update.content})
        }
    })

    function editorUpdate(newValue: string){
        if (editorContent.value === newValue || previewSource.value !== undefined) {
            return
        }
        if (props.flow) {
            flowStore.flowYaml = newValue
        }
        sourceNS.value = newValue
        if(props.path){
            updateContent?.({path: props.path, content: newValue})
        }

        // only validate and update graph for flow files
        if(!props.flow) return

        // throttle the trigger of the flow update
        clearTimeout(timeout.value)
        timeout.value = setTimeout(() => {
            flowStore.onEdit({
                source: newValue,
                editorViewType: "YAML", // this is to be opposed to the no-code editor
                topologyVisible: true,
            })
        }, 1000)
    }

    onBeforeUnmount(() => {
        clearTimeout(timeout.value)
    })

    function updatePluginDocumentation(event: {position: monaco.Position, model: monaco.editor.ITextModel}) {
        const cls = YAML_UTILS.getTypeAtPosition(source.value, event.position, pluginsStore.allTypes)
        const version = YAML_UTILS.getVersionAtPosition(source.value, event.position)
        pluginsStore.updateDocumentation({cls, version, hash: hash.value})
    }

    // Delegate to the shared save action so Ctrl+S / the editor's save event go through the same
    // path as the Save button — including auto-install of missing plugins before persisting.
    const saveFlowYaml = async () => {
        clearTimeout(timeout.value)
        if(!editorRefElement.value?.getEditor()) return

        await save()
    }

    const saveFileContent = async () => {
        clearTimeout(timeout.value)
        if(!namespace.value || !props.path || props.flow) return
        const file = {namespace: namespace.value, path: props.path}
        if (await namespacesStore.isFileOutdated(file) && !(await confirmOutdatedFileSave(t, props.path))) return
        await namespacesStore.saveOrCreateFile({
            ...file,
            content: editorContent.value || "",
        })
        savedSourceNS.value = source.value
    }

    const handleGlobalSave = (event: KeyboardEvent) => {
        if ((event.ctrlKey || event.metaKey) && event.key === "s") {
            event.preventDefault()
            if (props.flow) {
                saveFlowYaml()
            } else if (isDirty.value) {
                saveFileContent()
            }
        }
    }

    const execute = () => {
        flowStore.executeFlow = true
    }

    const {
        playgroundStore,
        highlightHoveredTask,
        highlightedLines,
    } = useFlowEditorRunTaskButton(computed(() => props.flow), editorRefElement, source)
</script>

<style scoped lang="scss">
    .image-preview {
        margin: 2rem;
    }

    .file-download-warning {
        display: flex;
        flex-direction: column;
        align-items: end;
        gap: var(--ks-spacing-4);
        margin: var(--ks-spacing-6);
    }

    .save-disabled {
        opacity: 0.4;
        cursor: not-allowed;
        pointer-events: none;
    }
</style>

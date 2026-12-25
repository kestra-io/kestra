<template>
    <div class="h-100 d-flex flex-column">
        <img
            v-if="['jpg', 'jpeg', 'png', 'gif', 'webp', 'webm', 'avif'].includes(extension)"
            :src="`${apiUrl()}/namespaces/${namespace}/files?path=/${path}`"
            class="image-preview"
        >
        <div v-else-if="bigFile" class="big-file-warning" data-test="big-file-warning">
            <el-alert type="warning" :closable="false">
                {{ $t("file_preview.big_file_download_only", {size: humanSize}) }}
            </el-alert>
            <el-button type="primary" data-test="big-file-download" :icon="Download" @click="downloadFile()">
                {{ $t("download") }}
            </el-button>
        </div>
        <Editor
            v-else
            id="editorWrapper"
            ref="editorRefElement"
            class="flex-1"
            :modelValue="hasDraft ? draftSource : source"
            :schemaType="flow ? 'flow': undefined"
            :lang="lang"
            :extension="extension"
            :navbar="false"
            :readOnly="flow ? flowStore.isReadOnly : !canWriteFiles"
            :creating="isCreating"
            :path="path"
            :diffOverviewBar="false"
            :scrollKey="editorScrollKey"
            @update:model-value="editorUpdate"
            @cursor="updatePluginDocumentation"
            @save="flow ? saveFlowYaml(): saveFileContent()"
            @execute="execute"
            @mouse-move="(e) => highlightHoveredTask(e.target?.position?.lineNumber)"
            @mouse-leave="() => highlightHoveredTask(-1)"
            :original="hasDraft ? source : undefined"
            :diffSideBySide="false"
        >
            <template #absolute>
                <AITriggerButton
                    v-if="aiCopilotAllowed"
                    :show="flow"
                    :opened="aiCopilotOpened"
                    @click="onAiCopilotButtonClick"
                />
                <el-tooltip
                    v-if="!flow && !canWriteFiles"
                    effect="light"
                    :content="$t('namespace files.read_only')"
                    placement="left"
                >
                    <span class="save-read-only">
                        <ContentSave data-test="file-save" />
                    </span>
                </el-tooltip>
                <ContentSave v-else-if="!flow" data-test="file-save" @click="saveFileContent" />
            </template>
            <template v-if="playgroundStore.enabled" #widget-content>
                <PlaygroundRunTaskButton :taskId="highlightedLines?.taskId" />
            </template>
            <template #buttons>
                <AcceptDecline :visible="hasDraft" @accept="acceptDraft" @reject="declineDraft" />
            </template>
        </Editor>
        <!-- Backdrop overlay -->
        <Transition name="backdrop-fade">
            <div
                v-if="aiCopilotOpened"
                class="ai-copilot-backdrop"
                @click="closeAiCopilot"
            />
        </Transition>

        <!-- AI Copilot with enhanced animations -->
        <Transition name="copilot-slide">
            <AiCopilot
                v-if="aiCopilotOpened"
                class="position-absolute prompt ai-copilot-popup"
                @close="closeAiCopilot"
                :flow="editorContent"
                :conversationId="conversationId"
                :namespace="namespace"
                @generated-yaml="(yaml: string) => {draftSource = yaml; aiCopilotOpened = false}"
                :generationType="aiGenerationTypes.FLOW"
            />
        </Transition>
    </div>
</template>

<script lang="ts">
    export const FILES_SET_DIRTY_INJECTION_KEY = Symbol("files-set-dirty-injection-key") as InjectionKey<(payload: { path: string; dirty: boolean }) => void>;
    export const FILES_UPDATE_CONTENT_INJECTION_KEY = Symbol("files-update-content-injection-key") as InjectionKey<(payload: { path: string; content: string }) => void>;
    export const FILES_REFRESH_CONTENT_INJECTION_KEY = Symbol("files-refresh-content-injection-key") as InjectionKey<Ref<Record<string, { content: string }>>>;

    export interface EditorTabProps {
        name: string;
        extension: string;
        path: string;
        flow: boolean;
        dirty: boolean;
    }
</script>

<script setup lang="ts">
    import {computed, onActivated, onMounted, ref, provide, onBeforeUnmount, watch, InjectionKey, inject, Ref} from "vue";
    import {useRoute, useRouter} from "vue-router";
    import {useI18n} from "vue-i18n";
    import {apiUrl} from "override/utils/route";
    import type * as monaco from "monaco-editor/esm/vs/editor/editor.api";

    import {EDITOR_CURSOR_INJECTION_KEY, EDITOR_WRAPPER_INJECTION_KEY} from "../no-code/injectionKeys";
    import {usePluginsStore} from "../../stores/plugins";
    import {isSuccessfulFlowSaveOutcome, useFlowStore} from "../../stores/flow";
    import {useApiStore} from "../../stores/api";
    import {useAuthStore} from "override/stores/auth"
    import {useNamespacesStore} from "override/stores/namespaces";
    import {useMiscStore} from "override/stores/misc";
    import {useOnboardingV2Store} from "../../stores/onboardingV2";
    import useFlowEditorRunTaskButton from "../../composables/playground/useFlowEditorRunTaskButton";
    import {aiGenerationTypes} from "../../utils/constants";

    import * as YAML_UTILS from "@kestra-io/ui-libs/flow-yaml-utils";

    import Editor from "./Editor.vue";
    import ContentSave from "vue-material-design-icons/ContentSave.vue";
    import Download from "vue-material-design-icons/Download.vue";
    import AiCopilot from "../ai/AiCopilot.vue";
    import AITriggerButton from "../ai/AITriggerButton.vue";
    import PlaygroundRunTaskButton from "./PlaygroundRunTaskButton.vue";
    import Utils from "../../utils/utils";
    import {FILES_CLOSE_TAB_INJECTION_KEY} from "./FileExplorer.vue";
    import {confirmOutdatedFileSave} from "../../utils/confirmOutdatedSave";
    import permission from "../../models/permission"
    import action from "../../models/action"
    import AcceptDecline from "./AcceptDecline.vue";

    const route = useRoute();
    const router = useRouter();
    const {t} = useI18n();

    const flowStore = useFlowStore();
    const authStore = useAuthStore();

    const cursor = ref();

    const toggleAiShortcut = (event: KeyboardEvent) => {
        if (onboardingStore.isGuidedActive) {
            return;
        }
        if (event.code === "KeyK" && (event.ctrlKey || event.metaKey) && event.altKey && event.shiftKey && props.flow) {
            event.preventDefault();
            event.stopPropagation();
            event.stopImmediatePropagation();
            draftSource.value = undefined;
            aiCopilotOpened.value = !aiCopilotOpened.value;
        }
    };
    const aiCopilotOpened = ref(false);
    const draftSource = ref<string | undefined>(undefined);

    provide(EDITOR_CURSOR_INJECTION_KEY, cursor);

    const props = defineProps<EditorTabProps>();

    provide(EDITOR_WRAPPER_INJECTION_KEY, props.flow);

    const sourceNS = ref("")
    const savedSourceNS = ref("")

    const source = computed(() => props.flow ? flowStore.flowYaml : sourceNS.value);
    const savedSource = computed(() => props.flow ? flowStore.flowYamlOrigin : savedSourceNS.value);

    const aiCopilotAllowed = computed(() => {
        return !onboardingStore.isGuidedActive && authStore.user?.isAllowed(permission.AI_COPILOT, action.READ, namespace.value);
    });

    // Saving a namespace file hits POST /namespaces/{namespace}/files, guarded by NAMESPACE:CREATE.
    const canWriteFiles = computed<boolean>(() => {
        const fileNamespace = namespace.value ?? route.params?.namespace;
        return authStore.user?.isAllowed(permission.NAMESPACE, action.CREATE, fileNamespace?.toString()) ?? false;
    });

    /** 10MB */
    const BIG_FILE_THRESHOLD = 10 * 1024 * 1024;

    const bigFile = ref(false);
    const fileSize = ref<number>();

    async function loadFile() {
        if (props.dirty || props.flow) return;

        if (!fileNamespace.value) return;

        try {
            const stats = await namespacesStore.fileMetadata({
                namespace: fileNamespace.value,
                path: props.path ?? ""
            });
            fileSize.value = stats?.size;
        } catch {
            /** the size guard must not block the file when stats are unavailable */
            fileSize.value = undefined;
        }
        bigFile.value = (fileSize.value ?? 0) >= BIG_FILE_THRESHOLD;
        if (bigFile.value) return;

        // read before the content: a save landing in between is then reported instead of silently overwritten
        await namespacesStore.trackFileRevision({
            namespace: fileNamespace.value,
            path: props.path ?? ""
        });

        const result = await namespacesStore.readFile({
            namespace: fileNamespace.value,
            path: props.path ?? ""
        });

        if(result.notFound) {
            console.error(result.error);
            closeCurrentTab();
            return
        }

        if(result.error){
            console.error(result.error);
            return
        }

        if (result.content) {
            sourceNS.value = result.content;
            savedSourceNS.value = result.content;
        }
    }

    async function downloadFile() {
        if (!fileNamespace.value) return;
        const blob = await namespacesStore.downloadFile({
            namespace: fileNamespace.value,
            path: props.path ?? ""
        });
        Utils.downloadUrl(window.URL.createObjectURL(blob), props.name);
    }

    const closeTab = inject(FILES_CLOSE_TAB_INJECTION_KEY, () => {});

    function closeCurrentTab() {
        closeTab(props);
    }

    const isDirty = computed(() => source.value !== savedSource.value);

    watch(() => props.dirty, (newVal) => {
        if (!newVal && !props.flow) {
            savedSourceNS.value = sourceNS.value;
        }
    });

    const setDirty = inject(FILES_SET_DIRTY_INJECTION_KEY);
    watch(isDirty, (newVal) => {
        if(props.path){
            setDirty?.({path: props.path, dirty: newVal});
        }
    });

    onMounted(() => {
        if(props.flow){
            pluginsStore.lazyLoadSchemaType({type: "flow"});
        }
        loadFile();
        window.addEventListener("keydown", handleGlobalSave);
        window.addEventListener("keydown", toggleAiShortcut);
        if(route.query.ai === "open" && !onboardingStore.isGuidedActive) {
            draftSource.value = undefined;
            aiCopilotOpened.value = true;
        }
    });

    const LANGS_WITH_WORKERS_MAP = {
        yaml: "yaml",
        yml: "yaml",
        json: "json",
        js: "javascript",
        ts: "typescript",
        jsx: "javascript",
        tsx: "typescript",
    };

    const lang = computed(() => {
        if (props.extension in LANGS_WITH_WORKERS_MAP) {
            return LANGS_WITH_WORKERS_MAP[props.extension as keyof typeof LANGS_WITH_WORKERS_MAP];
        }
        return undefined;
    });

    watch(() => flowStore.openAiCopilot, (newVal) => {
        if (onboardingStore.isGuidedActive) {
            return;
        }
        if (newVal) {
            draftSource.value = undefined;
            aiCopilotOpened.value = true;
            flowStore.setOpenAiCopilot(false);
        }
    });

    onActivated(() => {
        loadFile();
    });

    onBeforeUnmount(() => {
        window.removeEventListener("keydown", handleGlobalSave);
        window.removeEventListener("keydown", toggleAiShortcut);
        pluginsStore.editorPlugin = undefined;
    });

    const editorRefElement = ref<InstanceType<typeof Editor>>();

    const namespace = computed(() => flowStore.flow?.namespace);
    const fileNamespace = computed(() => (namespace.value ?? route.params?.namespace)?.toString());
    const humanSize = computed(() => fileSize.value === undefined ? "" : Utils.humanFileSize(fileSize.value));
    const isCreating = computed(() => flowStore.isCreating);

    const timeout = ref<any>(null);

    const editorContent = computed(() => {
        return draftSource.value ?? source.value;
    });

    const pluginsStore = usePluginsStore();
    const namespacesStore = useNamespacesStore();
    const miscStore = useMiscStore();
    const apiStore = useApiStore();
    const onboardingStore = useOnboardingV2Store();
    const hash = computed<number>(() => miscStore.configs?.pluginsHash ?? 0);

    const editorScrollKey = computed(() => {
        if (props.flow) {
            const ns = flowStore.flow?.namespace ?? "";
            const id = flowStore.flow?.id ?? "";
            return `flow:${ns}/${id}:code`;
        }
        const ns = namespace.value;
        if (ns && props.path) {
            return `file:${ns}:${props.path}`;
        }
        return undefined;
    });


    const updateContent = inject(FILES_UPDATE_CONTENT_INJECTION_KEY);

    const externalContentUpdates = inject(FILES_REFRESH_CONTENT_INJECTION_KEY, undefined);
    watch(() => (props.path ? externalContentUpdates?.value[props.path] : undefined), (update) => {
        if (!update || props.flow) return;
        sourceNS.value = update.content;
        savedSourceNS.value = update.content;
    });

    function editorUpdate(newValue: string){
        if (editorContent.value === newValue) {
            return;
        }
        if (props.flow) {
            if (hasDraft.value) {
                draftSource.value = newValue;
            } else {
                flowStore.flowYaml = newValue;
            }
        }
        sourceNS.value = newValue;
        if(props.path){
            updateContent?.({path: props.path, content: newValue});
        }

        // only validate and update graph for flow files
        if(!props.flow) return

        // throttle the trigger of the flow update
        clearTimeout(timeout.value);
        timeout.value = setTimeout(() => {
            flowStore.onEdit({
                source: newValue,
                editorViewType: "YAML", // this is to be opposed to the no-code editor
                topologyVisible: true,
            });
        }, 1000);
    }

    onBeforeUnmount(() => {
        clearTimeout(timeout.value);
    });

    function updatePluginDocumentation(event: {position: monaco.Position, model: monaco.editor.ITextModel}) {
        const cls = YAML_UTILS.getTypeAtPosition(source.value, event.position, pluginsStore.allTypes);
        const version = YAML_UTILS.getVersionAtPosition(source.value, event.position);
        pluginsStore.updateDocumentation({cls, version, hash: hash.value});
    }

    const saveFlowYaml = async () => {
        clearTimeout(timeout.value);
        const editorRef = editorRefElement.value
        if(!editorRef?.$refs.monacoEditor) return

        const isCreating = flowStore.isCreating;

        // Use saveAll() for consistency with the Save button behavior
        const result = isCreating
            ? await flowStore.save()
            : await flowStore.saveAll();

        if (result === "redirect_to_update") {
            await router.push({
                name: "flows/update",
                params: {
                    id: flowStore.flow?.id,
                    namespace: flowStore.flow?.namespace,
                    tab: "edit",
                    tenant: route.params?.tenant,
                },
            });
        }

        if (isSuccessfulFlowSaveOutcome(result)) {
            onboardingStore.recordSave();
        }
    };

    // The tab stays dirty until the request returns, so without this a click during a slow save sends the file again.
    const sendingContent = ref<string>();

    const saveFileContent = async () => {
        clearTimeout(timeout.value);
        const content = source.value;
        if(!namespace.value || !props.path || props.flow || !canWriteFiles.value || content === sendingContent.value) return
        sendingContent.value = content;
        try {
            const file = {namespace: namespace.value, path: props.path};
            if (await namespacesStore.isFileOutdated(file) && !(await confirmOutdatedFileSave(t, props.path))) return;
            await namespacesStore.saveOrCreateFile({
                ...file,
                content: content || "",
            });
            savedSourceNS.value = content;
        } finally {
            if (sendingContent.value === content) {
                sendingContent.value = undefined;
            }
        }
    }

    const handleGlobalSave = (event: KeyboardEvent) => {
        if ((event.ctrlKey || event.metaKey) && event.key === "s") {
            event.preventDefault();
            if (props.flow) {
                saveFlowYaml();
            } else {
                saveFileContent();
            }
        }
    };

    const execute = () => {
        flowStore.executeFlow = true;
    };

    const conversationId = ref<string>(Utils.uid());

    function trackAiCopilotAction(action: string) {
        apiStore.posthogEvents({
            type: "AI_COPILOT",
            action,
            ai_copilot_configured: miscStore.configs?.isAiEnabled === true,
        });
    }

    function onAiCopilotButtonClick() {
        trackAiCopilotAction("open_click");
        draftSource.value = undefined;
        aiCopilotOpened.value = true;
    }

    function acceptDraft() {
        trackAiCopilotAction("changes_apply");
        const accepted = draftSource.value;
        draftSource.value = undefined;
        conversationId.value = Utils.uid();
        editorUpdate(accepted!);
    }

    function declineDraft() {
        trackAiCopilotAction("changes_reject");
        draftSource.value = undefined;
        aiCopilotOpened.value = true;
    }

    function closeAiCopilot() {
        aiCopilotOpened.value = false;
        const currentQuery = {...route.query, ai: undefined};
        router.replace({
            name: route.name,
            params: route.params,
            query: currentQuery
        });
    }

    const hasDraft = computed(() => draftSource.value !== undefined);

    const {
        playgroundStore,
        highlightHoveredTask,
        highlightedLines,
    } = useFlowEditorRunTaskButton(computed(() => props.flow), editorRefElement, source);
</script>

<style scoped lang="scss">
    .save-read-only {
        display: inline-flex;
        opacity: 0.4;
        cursor: not-allowed;
    }

    .prompt {
        bottom: 10%;
        width: calc(100% - 5rem);
        left: 3rem;
        max-width: 700px;
        background-color: var(--ks-background-panel);
        box-shadow: 0 2px 4px 0 var(--ks-card-shadow);
    }

    // Enhanced AI Copilot animations
    .ai-copilot-backdrop {
        position: fixed;
        top: 0;
        left: 0;
        width: 100%;
        height: 100%;
        background-color: rgba(0, 0, 0, 0.4);
        z-index: 1000;
    }

    .ai-copilot-popup {
        z-index: 1001;
        transform-origin: center bottom;
    }

    // Backdrop fade transition (faster)
    .backdrop-fade-enter-active,
    .backdrop-fade-leave-active {
        transition: opacity 0.2s ease;
    }

    .backdrop-fade-enter-from,
    .backdrop-fade-leave-to {
        opacity: 0;
    }

    // Copilot transition (scaleX only, no vertical movement)
    .copilot-slide-enter-active {
        transition: transform 0.45s cubic-bezier(0.2, 0.8, 0.2, 1), opacity 0.15s ease;
    }

    .copilot-slide-leave-active {
        transition: transform 0.35s cubic-bezier(0.4, 0.0, 1, 1);
    }

    .copilot-slide-enter-from {
        opacity: 0;
        transform: scaleX(0.85);
    }

    .copilot-slide-leave-to {
        transform: scaleX(0.95);
    }

    // Responsive design
    @media (max-width: 768px) {
        .prompt {
            width: calc(100% - 2rem);
            left: 1rem;
            bottom: 5%;
        }
    }

    @media (max-width: 480px) {
        .prompt {
            width: calc(100% - 1rem);
            left: 0.5rem;
            bottom: 2%;
        }
    }

    .image-preview {
        margin: 2rem;
    }

    .big-file-warning {
        display: flex;
        flex-direction: column;
        align-items: end;
        gap: 1rem;
        margin: 1.5rem;
    }
</style>

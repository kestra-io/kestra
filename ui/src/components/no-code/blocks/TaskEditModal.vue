<template>
    <KsDialog
        data-test="task-edit-modal-settings-label-dialog"
        :modelValue="true"
        width="min(1400px, 94vw)"
        top="4vh"
        fill
        :showClose="false"
        :closeOnPressEscape="false"
        appendToBody
        data-authoring-overlay
        @close="emit('close')"
    >
        <template #header>
            <div class="task-edit-modal-header">
                <span class="task-edit-modal-title">{{ title }}</span>
                <KsIconButton
                    v-if="!outsideFlow"
                    class="task-edit-modal-header-action"
                    :type="docsOpen ? 'primary' : 'default'"
                    :aria-label="$t('documentation.documentation')"
                    :tooltip="$t('documentation.documentation')"
                    data-test="task-edit-modal-docs-toggle"
                    @click="toggleDocs"
                >
                    <FileDocumentIcon />
                </KsIconButton>
                <KsIconButton
                    class="task-edit-modal-header-action"
                    :aria-label="$t('block_editor.open_in_tabs')"
                    :tooltip="$t('block_editor.open_in_tabs')"
                    data-test="task-edit-modal-open-in-tabs"
                    @click="emit('open-in-tabs')"
                >
                    <DockWindow />
                </KsIconButton>
                <KsIconButton
                    class="task-edit-modal-header-action"
                    :aria-label="$t('close')"
                    :tooltip="$t('close')"
                    data-test="task-edit-modal-close"
                    @click="emit('close')"
                >
                    <Close />
                </KsIconButton>
            </div>
        </template>

        <div class="task-edit-modal-body">
            <div class="task-edit-modal-form">
                <FieldNavBreadcrumb
                    v-if="crumbs.length > 1"
                    class="task-edit-modal-breadcrumb"
                    :frames="crumbs.slice(1)"
                    :rootLabel="crumbs[0].label"
                    @navigate="(index) => emit('navigate', index + 1)"
                    @back="emit('navigate', crumbs.length - 2)"
                />
                <BlockCreateForm
                    v-if="creating"
                    :key="`${editorKey}:create`"
                    :parentPath="parentPath"
                    :refPath="refPath"
                    :blockSchemaPath="blockSchemaPath"
                    data-test="task-edit-modal-create"
                    @created="(...args) => emit('created', ...args)"
                    @close="emit('close')"
                />
                <TaskEditModalForm
                    v-else
                    :key="editorKey"
                    :task="task"
                    :taskRaw="taskRaw"
                    :section="section"
                    :flowId="flowId"
                    :namespace="namespace"
                    :editorKey="editorKey"
                    :parentPath="parentPath"
                    :refPath="refPath"
                    :blockSchemaPath="blockSchemaPath"
                    :editedPath="editedPath"
                    :outsideFlow="outsideFlow"
                    @update:task="emit('update:task', $event)"
                    @close="emit('close')"
                    @select-nested="(...args) => emit('select-nested', ...args)"
                />
            </div>

            <div v-if="docsOpen" class="task-edit-modal-docs" v-ks-loading="docsLoading">
                <Suspense>
                    <PluginDocumentation
                        v-if="docsPlugin"
                        :plugin="docsPlugin"
                    />
                </Suspense>
            </div>
        </div>

        <template v-if="!hintDismissed" #footer>
            <div class="task-edit-modal-hint" data-test="task-edit-modal-open-mode-hint">
                <KsText size="small">
                    <i18n-t keypath="block_editor.open_mode_hint" tag="span" scope="global">
                        <template #settings>
                            <router-link data-test="task-edit-modal-settings-label-link" :to="{name: 'preferences'}">{{ $t("settings.label") }}</router-link>
                        </template>
                    </i18n-t>
                </KsText>
                <KsIconButton
                    class="task-edit-modal-hint-dismiss"
                    :aria-label="$t('close')"
                    :tooltip="$t('close')"
                    data-test="task-edit-modal-open-mode-hint-dismiss"
                    @click="dismissHint"
                >
                    <Close />
                </KsIconButton>
            </div>
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {useI18n} from "vue-i18n"
    import {KsDialog, KsIconButton, KsText, vKsLoading} from "@kestra-io/design-system"
    import FileDocumentIcon from "vue-material-design-icons/FileDocument.vue"
    import DockWindow from "vue-material-design-icons/DockWindow.vue"
    import Close from "vue-material-design-icons/Close.vue"
    import TaskEditModalForm from "./TaskEditModalForm.vue"
    import BlockCreateForm from "./BlockCreateForm.vue"
    import FieldNavBreadcrumb from "../components/FieldNavBreadcrumb.vue"
    import PluginDocumentation from "../../plugins/PluginDocumentation.vue"
    import {usePluginsStore, type PluginComponent} from "../../../stores/plugins"
    import type {BlockSection} from "../../../utils/flowableBlockOps"
    import type {Crumb} from "../utils/useFieldNavigation"
    import {storageKeys} from "../../../utils/constants"

    const props = defineProps<{
        task?: Record<string, unknown>
        taskRaw?: string
        section: BlockSection
        flowId: string
        namespace: string
        editorKey: string
        parentPath: string
        refPath?: number
        blockSchemaPath: string
        editedPath?: string
        crumbs: Crumb[]
        creating?: boolean
        outsideFlow?: boolean
    }>()

    const emit = defineEmits<{
        (e: "update:task", value: string): void
        (e: "close"): void
        (e: "open-in-tabs"): void
        (e: "navigate", index: number): void
        (e: "select-nested", parentPath: string, blockSchemaPath: string, refPath: number | undefined, split?: boolean): void
        (e: "created", parentPath: string, blockSchemaPath: string, refPath: number | undefined): void
    }>()

    const {t} = useI18n()
    const pluginsStore = usePluginsStore()

    const hintDismissed = ref(localStorage.getItem(storageKeys.TASK_EDIT_MODE_HINT_DISMISSED) === "true")

    function dismissHint() {
        hintDismissed.value = true
        localStorage.setItem(storageKeys.TASK_EDIT_MODE_HINT_DISMISSED, "true")
    }

    const title = computed(() => {
        // while creating there is nothing at the path yet, so name the list being added to
        if (props.creating) {
            return t("block_editor.adding_to", {section: props.parentPath.split(".").pop() ?? props.parentPath})
        }
        const id = (props.task?.id as string) ?? ""
        const type = (props.task?.type as string) ?? ""
        return type ? `${id} · ${type}` : id
    })

    const docsOpen = ref(false)
    const docsLoading = ref(false)
    const docsPlugin = ref<PluginComponent>()

    async function toggleDocs() {
        docsOpen.value = !docsOpen.value
        const cls = props.task?.type as string | undefined
        if (!docsOpen.value || !cls || docsPlugin.value?.cls === cls) return

        docsLoading.value = true
        try {
            const data = await pluginsStore.load({cls, commit: false})
            docsPlugin.value = {...data, cls}
        } finally {
            docsLoading.value = false
        }
    }
</script>

<style scoped>
    .task-edit-modal-header {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-3);
        width: 100%;
    }

    .task-edit-modal-title {
        flex: 1;
        min-width: 0;
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
    }

    :global(.task-edit-modal-header .task-edit-modal-header-action) {
        flex-shrink: 0;
        margin-left: 0;
    }

    .task-edit-modal-body {
        display: flex;
        flex: 1;
        min-height: 0;
        gap: var(--ks-spacing-4);
    }

    .task-edit-modal-form {
        flex: 1;
        min-width: 0;
        display: flex;
        flex-direction: column;
        min-height: 0;
    }

    .task-edit-modal-breadcrumb {
        flex-shrink: 0;
    }

    .task-edit-modal-docs {
        flex: 0 0 400px;
        min-height: 0;
        overflow-y: auto;
        border-left: 1px solid var(--ks-border-default);
        padding-left: var(--ks-spacing-4);
    }

    .task-edit-modal-hint {
        display: flex;
        align-items: center;
        justify-content: flex-start;
        gap: var(--ks-spacing-2);
        text-align: left;

        a {
            color: var(--ks-text-link);
        }
    }

    .task-edit-modal-hint-dismiss {
        flex-shrink: 0;
    }
</style>

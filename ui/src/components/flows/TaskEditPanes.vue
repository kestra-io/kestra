<template>
    <KsTabs data-test="task-edit-panes-form-tabs" paneScroll :modelValue="activeTab" @update:modelValue="(v) => emit('update:activeTab', v ?? '')">
        <KsTabPane data-test="task-edit-panes-form-tab" v-if="!readOnly" name="form">
            <template #label>
                <span>{{ $t("form") }}</span>
            </template>
            <div class="task-editor-pane">
                <TaskEditor
                    :modelValue="modelValue"
                    :hideRunButton="hideRunButton"
                    @update:model-value="(v) => emit('input', v ?? '')"
                />
            </div>
        </KsTabPane>
        <KsTabPane data-test="task-edit-panes-source-tab" name="source">
            <template #label>
                <span>{{ $t("source") }}</span>
            </template>
            <KsEditor
                data-test="task-edit-panes-editor"
                v-bind="editorBindings"
                :readOnly="readOnly"
                :modelValue="modelValue"
                :schemaType="sectionSchemaType(section)"
                :path="editorPath"
                :options="{fullHeight: false, editor: {padding: {top: 16}}}"
                :navbar="false"
                lang="yaml"
                @save="emit('save')"
                @update:model-value="(v) => emit('input', v ?? '')"
            />
        </KsTabPane>
        <KsTabPane data-test="task-edit-panes-documentation-tab" v-if="pluginMarkdown" name="documentation">
            <template #label>
                <span>{{ $t("documentation.documentation") }}</span>
            </template>
            <div class="documentation">
                <KsMarkdown :content="pluginMarkdown" />
            </div>
        </KsTabPane>
    </KsTabs>
</template>

<script setup lang="ts">
    import {KsMarkdown, KsEditor} from "@kestra-io/design-system"
    import {useEditorBindings} from "../../composables/useEditorBindings"
    import TaskEditor from "../no-code/components/TaskEditor.vue"
    import {sectionSchemaType} from "./sectionSchemaType"

    withDefaults(defineProps<{
        modelValue: string
        section: string
        activeTab: string
        readOnly?: boolean
        pluginMarkdown?: string | null
        hideRunButton?: boolean
        editorPath?: string
    }>(), {
        readOnly: false,
        pluginMarkdown: null,
        hideRunButton: false,
        editorPath: undefined,
    })

    const emit = defineEmits<{
        "input": [value: string]
        "update:activeTab": [value: string]
        "save": []
    }>()

    const editorBindings = useEditorBindings()
</script>

<style scoped>
    .documentation {
        padding: var(--ks-spacing-4);
    }

    .task-editor-pane {
        padding-left: var(--ks-spacing-5);
        padding-right: var(--ks-spacing-5);
    }
</style>

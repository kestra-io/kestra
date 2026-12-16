<template>
    <KsDialog
        data-test="add-trigger-modal-visible-dialog"
        v-model="visible"
        :dirty="isDirty"
        destroyOnClose
        appendToBody
        large
        scrollable
    >
        <template #header>
            <div class="header">
                <div class="title">
                    <h2>{{ $t("add") }} {{ displayName }}</h2>
                    <KsTag v-if="trigger.ee" type="warning" size="small">
                        EE
                    </KsTag>
                </div>
                <code class="type">{{ trigger.type }}</code>
            </div>
        </template>

        <KsTabs data-test="add-trigger-modal-triggers-add-modal-properties-hint-tabs" v-model="activeTab" type="segmented" class="modal-tabs">
            <KsTabPane data-test="add-trigger-modal-triggers-add-modal-tab-form-tab" name="form" :label="$t('triggers_add_modal_tab_form')">
                <div class="form">
                    <KsForm labelPosition="left" labelWidth="122px" :model="formModel">
                        <KsFormItem data-test="add-trigger-modal-namespace-field" :label="$t('namespace')" required>
                            <NamespaceSelect
                                v-model="formModel.namespace"
                                :placeholder="$t('triggers_add_modal_namespace_placeholder')"
                                :clearable="false"
                                :autoDefault="false"
                                @update:model-value="onNamespaceChange"
                            />
                        </KsFormItem>

                        <KsFormItem data-test="add-trigger-modal-flow-field" :label="$t('flow')" required>
                            <KsSelect
                                data-test="add-trigger-modal-flow-id-select"
                                v-model="formModel.flowId"
                                filterable
                                :placeholder="$t('triggers_add_modal_flow_placeholder')"
                                :disabled="!formModel.namespace"
                                :loading="flowsLoading"
                            >
                                <KsOption v-for="f in flowOptions" :key="f.id" :label="f.id" :value="f.id" />
                            </KsSelect>
                        </KsFormItem>

                        <KsFormItem data-test="add-trigger-modal-triggers-add-modal-trigger-id-field" :label="$t('triggers_add_modal_trigger_id')" required>
                            <KsInput
                                data-test="add-trigger-modal-trigger-id-input"
                                v-model="formModel.triggerId"
                                class="id-input"
                                :placeholder="$t('triggers_add_modal_trigger_id_placeholder')"
                            />
                        </KsFormItem>

                        <TaskObject
                            v-if="hasTriggerProperties"
                            :modelValue="triggerPropertiesModel"
                            @update:model-value="onPropertiesUpdate"
                            :properties="triggerProperties"
                            :schema="triggerSchema"
                            :root="trigger.type"
                            merge
                        />

                        <p v-else class="hint">
                            {{ $t("triggers_add_modal_properties_hint") }}
                        </p>
                    </KsForm>
                </div>
            </KsTabPane>

            <KsTabPane data-test="add-trigger-modal-triggers-add-modal-tab-source-tab" name="source" :label="$t('triggers_add_modal_tab_source')">
                <div class="source">
                    <KsIconButton
                        data-test="add-trigger-modal-copy-source"
                        class="copy"
                        :aria-label="copied ? $t('copied') : $t('copy')"
                        @click="copySource"
                    >
                        <CheckIcon v-if="copied" class="success-icon" />
                        <ContentCopy v-else />
                    </KsIconButton>
                    <KsEditor
                        data-test="add-trigger-modal-source-yaml-editor"
                        v-bind="editorBindings"
                        :modelValue="sourceYaml"
                        lang="yaml"
                        :inline="true"
                        :navbar="false"
                        readOnly
                        :options="{
                            fullHeight: false,
                            customHeight: 24,
                            editor: {
                                padding: {top: 6, bottom: 6},
                                guides: {indentation: false},
                            },
                        }"
                    />
                </div>
            </KsTabPane>

            <KsTabPane data-test="add-trigger-modal-triggers-add-modal-tab-documentation-tab" name="documentation" :label="$t('triggers_add_modal_tab_documentation')">
                <div class="docs">
                    <PluginDocumentation
                        v-if="documentationPlugin"
                        :plugin="documentationPlugin"
                        fetchPluginDocumentation
                    />
                    <KsSkeleton v-else :rows="6" animated />
                </div>
            </KsTabPane>
        </KsTabs>

        <template #footer>
            <div class="footer">
                <KsButton data-test="add-trigger-modal-cancel" @click="$emit('cancel')">
                    {{ $t("cancel") }}
                </KsButton>
                <KsButton data-test="add-trigger-modal-add-trigger-to-flow" type="primary" :disabled="!canSubmit" @click="addTriggerToFlow">
                    + {{ $t("triggers_add_modal_add_button") }}
                </KsButton>
            </div>
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import {computed, provide, ref, watch} from "vue"
    import {useRouter} from "vue-router"

    import {KsEditor, copyToClipboard} from "@kestra-io/design-system"
    import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
    import CheckIcon from "vue-material-design-icons/Check.vue"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"

    import {useFlowStore} from "../../../stores/flow"
    import {usePluginsStore, type TriggerPluginDto, type PluginComponent} from "../../../stores/plugins"
    import {useTriggerDraftStore} from "../../../stores/triggerDraft"
    import {useEditorBindings} from "../../../composables/useEditorBindings"

    import NamespaceSelect from "../../namespaces/components/NamespaceSelect.vue"
    import PluginDocumentation from "../../plugins/PluginDocumentation.vue"
    import TaskObject from "../../no-code/components/tasks/TaskObject.vue"
    import {
        BLOCK_SCHEMA_PATH_INJECTION_KEY,
        FULL_SCHEMA_INJECTION_KEY,
        SCHEMA_DEFINITIONS_INJECTION_KEY,
    } from "../../no-code/injectionKeys"
    import type {Schema} from "../../no-code/components/tasks/getTaskComponent"

    const visible = defineModel<boolean>("visible", {required: true})
    const props = defineProps<{trigger: TriggerPluginDto; displayName: string}>()
    defineEmits<{cancel: []}>()

    const COPY_FEEDBACK_MS = 1600
    const TAB_VALUES = ["form", "source", "documentation"] as const
    type TabValue = typeof TAB_VALUES[number];

    const router = useRouter()
    const flowStore = useFlowStore()
    const pluginsStore = usePluginsStore()
    const triggerDraftStore = useTriggerDraftStore()

    const editorBindings = useEditorBindings()

    const activeTab = ref<TabValue>("form")
    const copied = ref(false)
    const flowsLoading = ref(false)

    const flowOptions = ref<{id: string; namespace: string}[]>([])
    const documentationPlugin = ref<PluginComponent | null>(null)
    const triggerPlugin = ref<PluginComponent | null>(null)

    // Provide schema injection context so TaskObject can resolve $ref fields
    // (e.g. inherited labels, workerSelector from parent trigger types).
    // The docs-oriented JSONSchema of the plugin is the raw backend schema the no-code editor reads as Schema.
    const triggerDefinitions = computed(() => (triggerPlugin.value?.schema?.definitions ?? {}) as Record<string, Schema>)
    provide(FULL_SCHEMA_INJECTION_KEY, computed(() => ({
        ...(triggerPlugin.value?.schema ?? {}),
        definitions: triggerDefinitions.value,
        $ref: "",
    })))
    provide(SCHEMA_DEFINITIONS_INJECTION_KEY, triggerDefinitions)
    provide(BLOCK_SCHEMA_PATH_INJECTION_KEY, computed(() => {
        return props.trigger.type ? `#/definitions/${props.trigger.type}` : ""
    }))

    const generateId = () => `mytrigger_${Math.floor(10000 + Math.random() * 90000)}`
    const formModel = ref<{namespace: string | undefined; flowId: string; triggerId: string}>({
        namespace: "",
        flowId: "",
        triggerId: generateId(),
    })
    const triggerPropertiesModel = ref<Record<string, unknown>>({})
    const baseline = ref("")
    /** The no-code switch writes `false` on mount when the schema default is the string "false", so only a real value counts. */
    const isDirty = computed(() => JSON.stringify(formModel.value) !== baseline.value || Object.values(triggerPropertiesModel.value).some(value =>
        value !== undefined && value !== null && value !== "" && value !== false && !(Array.isArray(value) && value.length === 0),
    ))

    // Fields handled by the modal itself, not rendered through the no-code form.
    const RESERVED_FIELDS = new Set(["id", "type", "description"])

    // `triggerPlugin.value.schema` is a JSON Schema wrapper (top-level keys:
    // $schema, properties, required, title…). The actual class fields live at
    // schema.properties.properties, with the required array at schema.properties.required.
    // JSONProperty and the no-code Schema are two hand-written views of the same backend JSON
    // Schema node, so the cast below is the same type-punning TaskObject's own Schema already
    // relies on for every other caller (e.g. ImplementationCard.vue's branch.definition).
    const triggerProperties = computed<Record<string, Schema>>(() => {
        const fields = triggerPlugin.value?.schema?.properties?.properties
        if (!fields) return {}
        return Object.fromEntries(
            Object.entries(fields).filter(([key]) => !RESERVED_FIELDS.has(key)),
        ) as Record<string, Schema>
    })

    const triggerSchema = computed<{required?: string[]}>(() => {
        const wrapper = triggerPlugin.value?.schema?.properties
        const declared: unknown = wrapper ? Reflect.get(wrapper, "required") : undefined
        const required = Array.isArray(declared)
            ? declared.filter((key: unknown): key is string => typeof key === "string" && !RESERVED_FIELDS.has(key))
            : []
        return required.length ? {required} : {}
    })

    const hasTriggerProperties = computed(() => Object.keys(triggerProperties.value).length > 0)

    const canSubmit = computed(() => {
        if (!formModel.value.namespace || !formModel.value.flowId || !formModel.value.triggerId.trim()) {
            return false
        }
        // Validate that schema-required fields (e.g. cron for Schedule) are filled
        if (triggerSchema.value?.required) {
            return triggerSchema.value.required.every((k: string) => {
                const val = triggerPropertiesModel.value[k]
                return val !== undefined && val !== null && val !== ""
            })
        }
        return true
    })

    const getTriggerId = () => formModel.value.triggerId.trim() || "mytrigger"

    const triggerBlock = computed(() => {
        const trigger: Record<string, unknown> = {
            id: getTriggerId(),
            type: props.trigger.type,
            ...triggerPropertiesModel.value,
        }
        return YAML_UTILS.stringify(trigger).trimEnd()
    })

    const sourceYaml = computed(() => {
        // Indent the trigger block as a list item under `triggers:`
        return triggerBlock.value
            .split("\n")
            .map((line, idx) => (idx === 0 ? `  - ${line}` : `    ${line}`))
            .join("\n")
    })

    const loadFlows = async (namespace: string) => {
        if (!namespace) {
            flowOptions.value = []
            return
        }
        flowsLoading.value = true
        try {
            const response = await flowStore.findFlows({"filters[namespace][EQUALS]": namespace, sort: "id:asc"})
            flowOptions.value = (response?.results ?? []).map((f) => ({id: f.id, namespace: f.namespace}))
        } finally {
            flowsLoading.value = false
        }
    }

    const onNamespaceChange = (ns: string | string[] | undefined) => {
        formModel.value.flowId = ""
        loadFlows(typeof ns === "string" ? ns : "")
    }

    const onPropertiesUpdate = (value: Record<string, unknown> | undefined) => {
        triggerPropertiesModel.value = value ?? {}
    }

    const copySource = async () => {
        await copyToClipboard(`triggers:\n${sourceYaml.value}\n`)
        copied.value = true
        setTimeout(() => copied.value = false, COPY_FEEDBACK_MS)
    }

    const loadDocumentation = async () => {
        try {
            const doc = await pluginsStore.load({cls: props.trigger.type, commit: false, all: true})
            documentationPlugin.value = {...doc, cls: props.trigger.type}
            triggerPlugin.value = documentationPlugin.value
        } catch {
            documentationPlugin.value = null
            triggerPlugin.value = null
        }
    }

    const addTriggerToFlow = () => {
        const namespace = formModel.value.namespace
        if (!canSubmit.value || !namespace) return

        triggerDraftStore.setDraft({
            namespace,
            flowId: formModel.value.flowId,
            triggerYaml: triggerBlock.value,
        })

        visible.value = false
        router.push({
            name: "flows/update/edit",
            params: {namespace, id: formModel.value.flowId},
            query: {createTrigger: "true"},
        })
    }

    watch(visible, val => {
        if (val) {
            activeTab.value = "form"
            copied.value = false
            formModel.value = {namespace: "", flowId: "", triggerId: generateId()}
            triggerPropertiesModel.value = {}
            baseline.value = JSON.stringify(formModel.value)
            loadDocumentation()
        }
    }, {immediate: true})
</script>

<style scoped>
    .header {
        .title {
            display: flex;
            align-items: center;
            gap: var(--ks-spacing-2);

            h2 {
                min-width: 0;
                margin: 0;
                overflow: hidden;
                font-size: var(--ks-font-size-lg);
                font-weight: var(--ks-font-weight-bold);
                color: var(--ks-text-primary);
                white-space: nowrap;
                text-overflow: ellipsis;
            }
        }

        .type {
            display: block;
            margin-top: var(--ks-spacing-1);
            overflow: hidden;
            font-size: var(--ks-font-size-xs);
            font-family: var(--ks-font-family-mono);
            color: var(--ks-text-secondary);
            white-space: nowrap;
            text-overflow: ellipsis;
        }
    }

    .modal-tabs {
        --ks-tabs-header-margin: var(--ks-spacing-3) 0 var(--ks-spacing-5);
    }

    .form {
        & .id-input {
            font-size: var(--ks-font-size-xs);
            font-weight: var(--ks-font-weight-regular);
        }

        .hint {
            margin: var(--ks-spacing-4) 0;
            font-size: var(--ks-font-size-2xs);
            color: var(--ks-text-secondary);
        }
    }

    .source {
        position: relative;

        .copy {
            position: absolute;
            top: var(--ks-spacing-2);
            right: var(--ks-spacing-2);
            z-index: 2;
        }
    }

    .success-icon {
        color: var(--ks-text-success);
    }

    .docs .plugin-doc {
        max-width: 100%;
        background: transparent !important;
    }

    .footer {
        display: flex;
        justify-content: flex-end;
    }
</style>

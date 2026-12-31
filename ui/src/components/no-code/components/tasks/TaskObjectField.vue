<template>
    <template v-if="simpleType === 'list' || simpleType === 'plugin-implementation'">
        <component
            ref="taskComponent"
            :is="type"
            v-bind="componentProps"
            :disabled
            :data-test="fieldKey ? `field-${fieldKey}` : undefined"
            class="wrapper task-field-spacing"
        />
        <FieldValidationErrors :errors="fieldErrors" />
    </template>
    <template v-else-if="frameRoot">
        <component
            ref="taskComponent"
            :is="type"
            v-bind="componentProps"
            :bare="true"
            :disabled
            class="wrapper"
        />
        <FieldValidationErrors :errors="fieldErrors" />
    </template>
    <div v-else-if="isNestedObject" class="nested-card" :data-test="`field-${fieldKey}`">
        <div class="nested-card-head">
            <span class="nested-card-label">{{ fieldKey }}</span>
            <ClearButton
                data-test="task-object-field-clear-button"
                v-if="isAnyOf && !isRequired && hasSelectedASchema"
                @click="modelValue = undefined; taskComponent?.resetSelectType?.();"
            />
            <span v-if="!isAnyOf" class="type-pill">{{ simpleType }}</span>
            <KsTooltip
                v-if="hasTooltip && !inlineHelp"
                placement="left-start"
                :showArrow="false"
                :popperStyle="HELP_TOOLTIP_STYLE"
            >
                <template #content>
                    <KsMarkdown class="markdown-tooltip" data-test="field-help-tooltip" :content="helpText" />
                </template>
                <Help data-test="field-help" />
            </KsTooltip>
        </div>
        <div class="nested-card-body">
            <component
                ref="taskComponent"
                :is="type"
                v-bind="componentProps"
                :bare="true"
                :disabled
            />
            <KsMarkdown
                v-if="inlineHelp && inlineHelpText"
                class="field-help"
                :content="inlineHelpText"
            />
            <FieldValidationErrors :errors="fieldErrors" />
        </div>
    </div>
    <KsFormItem
        v-else-if="fieldKey"
        class="field-form-item"
        stacked
        wideLabel
        :required="isRequired"
        for=""
        :data-test="`field-${fieldKey}`"
        :data-required-path="isMissingRequired ? fieldPath : undefined"
    >
        <template #label>
            <div class="inline-wrapper">
                <div class="inline-start">
                    <span v-if="props.fieldKey" class="label">
                        {{ props.fieldKey }}
                    </span>

                    <span
                        v-if="isPolicySupplied"
                        class="policy-supplied-hint"
                        data-test="field-policy-supplied"
                    >
                        {{ $t("no_code.policy_supplied") }}
                    </span>

                    <span
                        v-if="defaultHint !== undefined"
                        class="plugin-default-hint"
                        data-test="field-default-hint"
                        :title="$t(pluginDefault !== undefined ? 'block_editor.plugin_default_tooltip' : 'block_editor.schema_default_tooltip')"
                    >
                        {{ $t("block_editor.plugin_default", {value: defaultHint}) }}
                    </span>

                    <ClearButton
                        data-test="task-object-field-clear-any-of"
                        v-if="isAnyOf && !isRequired && hasSelectedASchema"
                        @click="modelValue = undefined; taskComponent?.resetSelectType?.();"
                    />
                </div>
                <span v-if="!isAnyOf" class="type-pill">{{ simpleType }}</span>
                <KsTooltip
                    v-if="!isAnyOf && hasTooltip && !inlineHelp"
                    placement="left-start"
                    :showArrow="false"
                    :popperStyle="HELP_TOOLTIP_STYLE"
                >
                    <template #content>
                        <KsMarkdown
                            class="markdown-tooltip"
                            data-test="field-help-tooltip"
                            :content="helpText"
                        />
                    </template>
                    <Help data-test="field-help" />
                </KsTooltip>
                <TaskLabelWithBoolean
                    class="inline-boolean"
                    :type="simpleType"
                    :isBoolean="isBoolean"
                    :componentProps="componentProps"
                />
                <component
                    v-if="isNumber"
                    ref="taskComponent"
                    :is="type"
                    v-bind="componentProps"
                    :disabled
                    class="inline-number"
                />
                <KsIconButton
                    data-test="task-object-field-pebble-state"
                    v-if="hasToggle"
                    filled
                    class="inline-code-toggle"
                    :type="pebbleState ? 'primary' : 'default'"
                    :tooltip="$t('no_code.toggle_pebble')"
                    :aria-label="$t('no_code.toggle_pebble')"
                    @click="pebbleState = !pebbleState"
                >
                    <IconCodeTags />
                </KsIconButton>
            </div>
        </template>
        <component
            v-if="!isBoolean && !isNumber"
            ref="taskComponent"
            :is="type"
            v-bind="componentProps"
            :disabled
            class="wrapper task-field-spacing"
        />
        <KsMarkdown
            v-if="inlineHelp && inlineHelpText && !isBoolean && !isNumber"
            class="field-help"
            :content="inlineHelpText"
        />
        <FieldValidationErrors :errors="fieldErrors" />
        <FieldValidationErrors
            v-if="isMissingRequired && !fieldErrors.length"
            :errors="[$t('block_editor.required_missing')]"
            dataTest="field-required-missing"
        />
    </KsFormItem>
</template>

<script setup lang="ts">
    import {computed, inject, ref, useTemplateRef} from "vue"
    import {useBlockComponent} from "./useBlockComponent"
    import {BLOCK_COMPONENT_OVERRIDE_INJECTION_KEY, FIELD_NAV_INJECTION_KEY, FIELD_VALIDATION_ERRORS_INJECTION_KEY, PLUGIN_DEFAULTS_INJECTION_KEY, POLICY_SUPPLIED_PATHS_INJECTION_KEY} from "../../injectionKeys"

    import ClearButton from "./ClearButton.vue"
    import {KsMarkdown} from "@kestra-io/design-system"
    import Help from "vue-material-design-icons/Information.vue"
    import FieldValidationErrors from "../FieldValidationErrors.vue"
    import {errorsOnFieldOrItems} from "../../../../utils/validationErrors"
    import IconCodeTags from "vue-material-design-icons/CodeTags.vue"
    import TaskLabelWithBoolean from "./TaskLabelWithBoolean.vue"
    import type {Schema} from "./getTaskComponent"
    import type {FieldValue} from "../../utils/types"

    const HELP_TOOLTIP_STYLE = {maxWidth: "300px", background: "var(--ks-bg-overlay)"}

    const modelValue = defineModel<FieldValue>()

    const props = withDefaults(defineProps<{
        schema: Schema;
        root?: string;
        fieldKey: string;
        task?: Record<string, unknown>;
        required?: string[];
        disabled?: boolean;
        siblingKeys?: string[];
        rootOverride?: string;
        frameRoot?: boolean;
    }>(), {task: undefined, frameRoot: false})

    const taskComponent = useTemplateRef<{resetSelectType?: () => void}>("taskComponent")

    const isUnset = computed(() => {
        const value = modelValue.value
        return value === undefined || value === null || value === "" || (Array.isArray(value) && value.length === 0)
    })

    const fieldPath = computed(() =>
        props.rootOverride ?? (props.root ? `${props.root}.${props.fieldKey}` : props.fieldKey),
    )

    const policySuppliedPaths = inject(POLICY_SUPPLIED_PATHS_INJECTION_KEY, undefined)
    const isPolicySupplied = computed(() =>
        !props.disabled
        && (props.required?.includes(props.fieldKey) ?? false)
        && isUnset.value
        && (policySuppliedPaths?.value.has(fieldPath.value) ?? false),
    )

    const isRequired = computed(() => {
        return !props.disabled && props.required?.includes(props.fieldKey) && !isPolicySupplied.value
    })

    const isMissingRequired = computed(() => isRequired.value && isUnset.value)

    const hasSelectedASchema = ref(false)

    const pebbleState = ref(false)

    const validationErrors = inject(FIELD_VALIDATION_ERRORS_INJECTION_KEY, undefined)
    const fieldErrors = computed<string[]>(() => validationErrors ? errorsOnFieldOrItems(validationErrors.value, fieldPath.value) : [])

    const componentProps = computed(() => {
        return {
            modelValue: modelValue.value,
            "onUpdate:modelValue": (value: FieldValue) => {
                modelValue.value = value
            },
            "onUpdate:selectedSchema": (value: string | undefined) => {
                hasSelectedASchema.value = value !== undefined
            },
            pebble: pebbleState.value,
            "onUpdate:pebble": (value: boolean) => {
                pebbleState.value = value
            },
            task: props.task,
            root: fieldPath.value,
            schema: props.schema,
            required: isRequired.value,
        }
    })

    const hasTooltip = computed(() => {
        return props.schema?.title || props.schema?.description || props.schema?.markdownDescription
    })

    const helpText = computed(() => {
        const schema = props.schema
        if (!schema) return ""

        const description = schema.description || schema.markdownDescription
        return (
            (schema.title ? "**" + schema.title + "**" : "") +
            (schema.title && description ? "\n" : "") +
            (description ? description : "")
        )
    })

    const isAnyOf = computed(() => {
        return Boolean(props.schema?.anyOf)
    })

    const isBoolean = computed(() => {
        if (simpleType.value === "boolean") return true
        const anyOf = props.schema?.anyOf
        if (!Array.isArray(anyOf) || anyOf.length !== 2) return false
        return anyOf.some(s => s.type === "boolean") && anyOf.some(s => s.type === "string" && !s.format)
    })

    const simpleType = computed(() => {
        return type.value.ksTaskName
    })

    const isNumber = computed(() => simpleType.value === "number")

    const hasToggle = computed(() =>
        ["duration", "date-time"].includes(props.schema?.format ?? ""),
    )

    const {getBlockComponent} = useBlockComponent()
    const blockComponentOverride = inject(BLOCK_COMPONENT_OVERRIDE_INJECTION_KEY, undefined)

    const type = computed(() => {
        return blockComponentOverride?.(props.fieldKey, props.task)
            ?? getBlockComponent.value(props.schema ?? {}, props.fieldKey, props.siblingKeys)
    })


    const pluginDefaults = inject(PLUGIN_DEFAULTS_INJECTION_KEY, undefined)
    const pluginDefault = computed(() => {
        const value = pluginDefaults?.value?.[props.fieldKey]
        return value === undefined || value === null || typeof value === "object" ? undefined : String(value)
    })

    const schemaDefault = computed(() => {
        const value = props.schema?.default
        return value === undefined || value === null || typeof value === "object" ? undefined : String(value)
    })

    // The flow's pluginDefaults override the schema default at runtime, so they win the hint too.
    const defaultHint = computed(() => pluginDefault.value ?? schemaDefault.value)

    const fieldNav = inject(FIELD_NAV_INJECTION_KEY, undefined)

    const inlineHelp = computed(() => Boolean(fieldNav))
    const inlineHelpText = computed(() => props.schema?.description || props.schema?.markdownDescription || props.schema?.title || "")

    const isObjectAnyOf = computed(() => {
        const anyOf = props.schema?.anyOf
        if (!Array.isArray(anyOf) || anyOf.length === 0) return false
        return anyOf.every((s) => s.$ref || s.allOf || s.type === "object")
    })

    const isNestedObject = computed(() =>
        Boolean(props.fieldKey)
        && (simpleType.value === "complex" || simpleType.value === "object"
            || (simpleType.value === "any-of" && isObjectAnyOf.value)),
    )
</script>

<style scoped>
.task-field-spacing {
    margin-top: var(--ks-spacing-1);
    margin-bottom: var(--ks-spacing-2);
}

.field-form-item {
    width: 100%;
}

.field-help {
    margin-top: var(--ks-spacing-1);
    font-size: var(--ks-font-size-sm);
    color: var(--ks-text-muted);
    line-height: 1.45;
    text-wrap: pretty;
}

.inline-wrapper {
    width: 100%;
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
    min-width: 0;

    .inline-start {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        min-width: 0;
        flex: 0 1 auto;
    }

    .label {
        color: var(--ks-text-primary);
        min-width: 0;
        flex: 0 1 auto;
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
        font-size: var(--ks-font-size-sm);
        font-weight: 600;
    }

    .plugin-default-hint,
    .policy-supplied-hint {
        flex-shrink: 0;
        font-size: var(--ks-font-size-xs);
        font-family: var(--ks-font-family-mono);
        color: var(--ks-text-muted);
    }

    .information-icon {
        color: var(--ks-text-secondary);
        cursor: pointer;
    }
}

.inline-boolean {
    margin-left: auto;
    flex-shrink: 0;
}

.inline-number {
    margin-left: auto;
    flex-shrink: 0;
    width: 8rem;
}

.inline-code-toggle {
    margin-left: auto;
    flex-shrink: 0;
}

.type-pill {
    flex-shrink: 0;
    font-size: var(--ks-font-size-xs);
    line-height: 1.5;
    padding: 0 var(--ks-spacing-2);
    border-radius: var(--ks-radius-base);
    background: var(--ks-bg-tag-inactive);
    border: 1px solid var(--ks-border-subtle);
    color: var(--ks-text-secondary);
    text-transform: capitalize;
}

.nested-card {
    border: 1px solid var(--ks-border-subtle);
    border-radius: var(--ks-radius-base);
    background: var(--ks-bg-surface);
    overflow: hidden;
    margin: var(--ks-spacing-1) 0 var(--ks-spacing-2);
}

.nested-card-head {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
    padding: var(--ks-spacing-2) var(--ks-spacing-3);
    background: var(--ks-bg-elevated);
    border-bottom: 1px solid var(--ks-border-subtle);
}

.nested-card-label {
    font-size: var(--ks-font-size-sm);
    font-weight: 600;
    color: var(--ks-text-primary);
}

.nested-card-body {
    padding: var(--ks-spacing-4) var(--ks-spacing-4) var(--ks-spacing-2);
}
</style>

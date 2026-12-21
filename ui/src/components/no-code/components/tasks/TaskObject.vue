<template>
    <KsForm labelPosition="top" class="task-object-form">
        <template v-if="sortedProperties">
            <template v-for="[fieldKey, fieldSchema] in protectedMainProperties" :key="fieldKey">
                <Wrapper :merge>
                    <template #tasks>
                        <TaskObjectField v-bind="fieldProps(fieldKey, fieldSchema)" />
                    </template>
                </Wrapper>
            </template>

            <Wrapper v-for="[unknownKey, unknownValue] in unknownProperties" :key="`unknown-${unknownKey}`">
                <template #tasks>
                    <TaskUnknownField
                        :fieldKey="unknownKey"
                        :value="unknownValue"
                        :errors="errorsAt(unknownKey)"
                        @remove="onObjectInput(unknownKey, undefined)"
                    />
                </template>
            </Wrapper>

            <div v-if="mainProperties.length && hasGroupedProperties" class="form-groups">
                <div
                    v-for="section in groupSections"
                    :key="section.key"
                    class="group"
                    :class="{'is-open': activeNames.includes(section.key)}"
                    data-collapsible-group
                    :data-group-open="activeNames.includes(section.key)"
                    :data-required-path="requiredGroupPath(section.key)"
                >
                    <button
                        data-test="task-object-toggle-group"
                        :data-value="section.key"
                        type="button"
                        class="group-head"
                        data-group-toggle
                        :aria-expanded="activeNames.includes(section.key)"
                        @click="toggleGroup(section.key)"
                    >
                        <ChevronDown class="gh-caret" />
                        <span class="gh-title" :class="{'is-required': isRequiredGroup(section.key)}">{{ groupTitle(section.key) }}</span>
                        <span class="gh-count">{{ section.properties.length }}</span>
                    </button>
                    <div v-show="activeNames.includes(section.key)" class="group-body">
                        <FieldValidationErrors
                            v-if="unsetGroups.has(section.key)"
                            :errors="[$t('block_editor.required_group_missing')]"
                            dataTest="group-required-missing"
                        />
                        <Wrapper v-for="[fieldKey, fieldSchema] in section.properties" :key="fieldKey">
                            <template #tasks>
                                <TaskObjectField v-bind="fieldProps(fieldKey, fieldSchema)" />
                            </template>
                        </Wrapper>
                    </div>
                </div>

                <div
                    v-if="deprecatedProperties?.length"
                    class="group group-deprecated"
                    :class="{'is-open': activeNames.includes('deprecated')}"
                    data-collapsible-group
                    :data-group-open="activeNames.includes('deprecated')"
                >
                    <button
                        data-test="task-object-chevron-down"
                        type="button"
                        class="group-head"
                        data-group-toggle
                        :aria-expanded="activeNames.includes('deprecated')"
                        @click="toggleGroup('deprecated')"
                    >
                        <ChevronDown class="gh-caret" />
                        <span class="gh-title">{{ groupTitle('deprecated') }}</span>
                        <span class="gh-count">{{ deprecatedProperties.length }}</span>
                    </button>
                    <div v-show="activeNames.includes('deprecated')" class="group-body">
                        <Wrapper v-for="[fieldKey, fieldSchema] in deprecatedProperties" :key="fieldKey">
                            <template #tasks>
                                <TaskObjectField v-bind="fieldProps(fieldKey, fieldSchema)" />
                            </template>
                        </Wrapper>
                    </div>
                </div>
            </div>
        </template>

        <template v-else-if="typeof modelValue === 'object' && modelValue !== null && !Array.isArray(modelValue)">
            <TaskDict
                :modelValue
                @update:model-value="
                    (value) => $emit('update:modelValue', value)
                "
                :root
                :schema="schema ?? {}"
            />
        </template>
    </KsForm>
</template>

<script setup lang="ts">
    import {computed, inject, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import TaskDict from "./TaskDict.vue"
    import Wrapper from "./Wrapper.vue"
    import TaskObjectField from "./TaskObjectField.vue"
    import TaskUnknownField from "./TaskUnknownField.vue"
    import FieldValidationErrors from "../FieldValidationErrors.vue"
    import {schemaGroup, unsetRequiredGroups} from "../../utils/requiredGroups"
    import {unknownPropertiesOf} from "./unknownProperties"
    import {collapseEmptyValues} from "./MixinTask"
    import {BLOCK_COMPONENT_OVERRIDE_INJECTION_KEY, DATA_TYPES_MAP_INJECTION_KEY, FIELD_VALIDATION_ERRORS_INJECTION_KEY} from "../../injectionKeys"
    import {hasErrorUnder} from "../../../../utils/validationErrors"
    import type {Schema} from "./getTaskComponent"
    import type {FieldValue} from "../../utils/types"

    defineOptions({
        inheritAttrs: false,
    })

    const {t, te} = useI18n()

    type Model = Record<string, unknown> | undefined;

    const props = defineProps<{
        merge?: boolean;
        properties?: Record<string, Schema>;
        metadataInputs?: boolean;
        modelValue?: Model | null;
        required?: boolean;
        schema?: Schema;
        root?: string;
        filterType?: boolean;
    }>()

    const emit = defineEmits<{
        (e: "update:modelValue", value: Model): void;
    }>()

    function groupTitle(key: string): string {
        const i18nKey = `no_code.sections.${key}`
        if (te(i18nKey)) return t(i18nKey)
        return key.replace(/[_-]/g, " ").replace(/\b\w/g, c => c.toUpperCase())
    }

    const GROUP_ORDER = ["connection", "source", "processing", "execution", "destination", "reliability", "advanced"]
    const GROUPS_EXPANDED_BY_DEFAULT = new Set(["connection", "source", "destination"])

    const activeNames = ref<string[]>([...GROUPS_EXPANDED_BY_DEFAULT, "optional", "advanced", ...(props.schema?.$requiredGroups ?? [])])

    function toggleGroup(key: string) {
        const index = activeNames.value.indexOf(key)
        if (index >= 0) {
            activeNames.value.splice(index, 1)
        } else {
            activeNames.value.push(key)
        }
    }

    const FIRST_FIELDS = ["id", "forced", "on", "field", "type"]

    type Entry = [string, Schema];

    function sortProperties(properties: Entry[], required?: string[]): Entry[] {
        if (!properties?.length) return []
        return properties.slice().sort((a, b) => {
            if (FIRST_FIELDS.includes(a[0]) && !FIRST_FIELDS.includes(b[0])) return -1
            if (FIRST_FIELDS.includes(b[0]) && !FIRST_FIELDS.includes(a[0])) return 1

            const aIndex = FIRST_FIELDS.indexOf(a[0])
            const bIndex = FIRST_FIELDS.indexOf(b[0])
            if(aIndex !== -1 && bIndex !== -1){
                return aIndex - bIndex
            }

            const aRequired = (required || []).includes(a[0])
            const bRequired = (required || []).includes(b[0])

            if (aRequired && !bRequired) return -1
            if (!aRequired && bRequired) return 1

            const aDefault = "default" in a[1]
            const bDefault = "default" in b[1]

            if (aDefault && !bDefault) return 1
            if (!aDefault && bDefault) return -1

            return a[0].localeCompare(b[0])
        })
    }

    function isDeprecated(value: Schema): boolean {
        if(value?.allOf){
            return value.allOf.some(isDeprecated)
        }
        return Boolean(value?.$deprecated)
    }

    function isPartOfGroup(value: Schema, groups: string[]): boolean {
        if (value?.$group) return groups.includes(value.$group)
        if (value?.allOf) {
            return value.allOf.some((item) => isPartOfGroup(item, groups))
        }
        if (value?.anyOf) {
            return value.anyOf.some((item) => isPartOfGroup(item, groups))
        }
        return false
    }

    function getIndex(value: Schema): number {
        if (value?.allOf) {
            for (const item of value.allOf) {
                const i = getIndex(item)
                if (i !== -1) return i
            }
        }
        return value?.$index ?? -1
    }

    function sortByIndex(properties: Entry[]): Entry[] {
        return properties.slice().sort((a, b) => {
            const ai = getIndex(a[1])
            const bi = getIndex(b[1])
            if (ai !== -1 && bi !== -1) return ai - bi
            if (ai !== -1) return -1
            if (bi !== -1) return 1
            return 0
        })
    }

    const blockComponentOverride = inject(BLOCK_COMPONENT_OVERRIDE_INJECTION_KEY, undefined)

    const filteredProperties = computed<Entry[]>(() => {
        const propertiesProc = (props.properties ?? props.schema?.properties)
        return propertiesProc
            ? Object.entries(propertiesProc).filter(([key, value]) => {
                return value && !(props.filterType && key === "type") && !Array.isArray(value) && blockComponentOverride?.(key, props.modelValue) !== null
            })
            : []
    })

    const sortedProperties = computed<Entry[]>(() => sortProperties(filteredProperties.value, props.schema?.required))

    const isRequired = (key: string) => Boolean(props.schema?.required?.includes(key))

    const isRequiredGroup = (group: string) => Boolean(props.schema?.$requiredGroups?.includes(group))

    const isInRequiredGroup = (value: Schema) => {
        const group = schemaGroup(value)
        return group !== null && isRequiredGroup(group)
    }

    const unsetGroups = computed(() => props.modelValue == null
        ? new Map<string, string[]>()
        : unsetRequiredGroups(props.modelValue, {
            properties: props.properties ?? props.schema?.properties,
            $requiredGroups: props.schema?.$requiredGroups,
        }))

    function requiredGroupPath(group: string): string | undefined {
        const firstKey = unsetGroups.value.get(group)?.[0]
        if (!firstKey) return undefined
        return props.root ? `${props.root}.${firstKey}` : firstKey
    }

    const dataTypesMap = inject(DATA_TYPES_MAP_INJECTION_KEY, ref<Record<string, string[] | undefined>>({}))

    const mainProperties = computed<Entry[]>(() => {
        const properties = props.merge
            ? sortedProperties.value.filter(([, v]) => !isInRequiredGroup(v))
            : sortedProperties.value.filter(([p, v]) => v && (isRequired(p) || isPartOfGroup(v, ["main"])) && !isDeprecated(v))
        const dataTypes = dataTypesMap.value[props.root ?? ""]
        if (dataTypes) {
            properties.unshift(["type", {
                type: "string",
                enum: dataTypes,
                $required: true,
            }])
        }
        return properties
    })

    const protectedMainProperties = computed<Entry[]>(() => {
        return mainProperties.value.length ? mainProperties.value : sortedProperties.value
    })

    type GroupEntry = { key: string; properties: Entry[] };

    const groupSections = computed<GroupEntry[]>(() => {
        const buckets = new Map<string | null, Entry[]>()

        for (const entry of sortedProperties.value) {
            const [p, v] = entry
            if (!v || isRequired(p) || isPartOfGroup(v, ["main"]) || isDeprecated(v)) continue
            if (props.merge && !isInRequiredGroup(v)) continue

            const group = schemaGroup(v)
            if (group === "main") continue

            if (!buckets.has(group)) buckets.set(group, [])
            buckets.get(group)!.push(entry)
        }

        const sorted = (g: string | null) => sortByIndex(buckets.get(g)!)
        const required = [...buckets.keys()]
            .filter((g): g is string => g !== null && isRequiredGroup(g))
            .map(g => ({key: g, properties: sorted(g)}))
        const known = GROUP_ORDER.filter(g => buckets.has(g) && !isRequiredGroup(g)).map(g => ({key: g, properties: sorted(g)}))
        const unknown = [...buckets.keys()]
            .filter((g): g is string => g !== null && !GROUP_ORDER.includes(g) && !isRequiredGroup(g))
            .sort()
            .map(g => ({key: g, properties: sorted(g)}))
        const ungrouped = buckets.has(null) ? [{key: "optional", properties: sorted(null)}] : []

        return [...required, ...known, ...unknown, ...ungrouped]
    })

    const deprecatedProperties = computed<Entry[]>(() => {
        const obj: Record<string, unknown> = (typeof props.modelValue === "object" && props.modelValue !== null) ? props.modelValue : {}
        return props.merge ? [] : sortedProperties.value.filter(([k, v]) => v && isDeprecated(v) && obj[k] !== undefined)
    })

    const hasGroupedProperties = computed<boolean>(() => {
        return groupSections.value.length > 0 || deprecatedProperties.value.length > 0
    })

    const validationErrors = inject(FIELD_VALIDATION_ERRORS_INJECTION_KEY, undefined)

    const errorsAt = (key: string): string[] =>
        validationErrors?.value.get(props.root ? `${props.root}.${key}` : key) ?? []

    const unknownProperties = computed<[string, unknown][]>(() => unknownPropertiesOf(
        props.modelValue,
        props.properties ?? props.schema?.properties,
        Boolean(props.schema?.additionalProperties),
    ))

    const erroredGroups = computed<string[]>(() => {
        const errors = validationErrors?.value
        if (!errors?.size) return []
        const holdsAnError = (properties: Entry[]) => properties.some(([key]) =>
            hasErrorUnder(errors, props.root ? `${props.root}.${key}` : key))
        return [
            ...groupSections.value.filter(section => holdsAnError(section.properties)).map(section => section.key),
            ...(holdsAnError(deprecatedProperties.value) ? ["deprecated"] : []),
        ]
    })

    let openedForErrors: string[] = []

    watch(() => erroredGroups.value.join("|"), () => {
        for (const group of erroredGroups.value) {
            if (!openedForErrors.includes(group) && !activeNames.value.includes(group)) {
                activeNames.value.push(group)
            }
        }
        openedForErrors = erroredGroups.value
    }, {immediate: true})

    function onInput(value: Model) {
        emit("update:modelValue", collapseEmptyValues(value))
    }

    function onObjectInput(propertyName: string, value: unknown) {
        const currentValue: Record<string, unknown> = typeof props.modelValue === "object" && props.modelValue !== null ? {...props.modelValue} : {}
        currentValue[propertyName] = value
        onInput(currentValue)
    }

    function fieldProps(key: string, schema: Schema) {
        // A single property read off the generic task/trigger record is always a schema-driven
        // leaf or branch value, never anything an index signature couldn't already describe.
        const mv = (typeof props.modelValue === "object" && props.modelValue !== null) ? props.modelValue[key] as FieldValue | undefined : undefined
        return {
            modelValue: mv,
            "onUpdate:modelValue": (value: unknown) => onObjectInput(key, value),
            root: props.root,
            fieldKey: key,
            task: props.modelValue ?? undefined,
            schema: schema,
            required: props.modelValue == null ? undefined : props.schema?.required,
            siblingKeys: Object.keys(props.properties ?? props.schema?.properties ?? {}),
        } as const
    }
</script>

<!-- eslint-disable-next-line vue/enforce-style-attribute -->
<style>
    .kel-popper.ks-tooltip.singleton-tooltip.is-light,
    .kel-popper.ks-tooltip.singleton-tooltip.is-dark {
        max-width: 300px !important;
        background: var(--ks-bg-overlay);
    }
</style>

<style scoped src="../../styles/code.css" />
<style scoped>
.task-object-form {
    width: 100%;
}

.kel-form-item {
    width: 100%;
    margin-bottom: 0;
}

.inline-wrapper {
    width: 100%;
    display: flex;
    align-items: center;
    gap: 0.5rem;
    min-width: 0;

    .inline-start {
        display: flex;
        align-items: center;
        gap: 0.5rem;
        min-width: 0;
        flex: 1 1 auto;
    }

    .label {
        color: var(--ks-text-primary);
        min-width: 0;
        flex: 1;
        overflow: hidden;
        text-overflow: ellipsis;
        font-weight: 600;
    }

    .type-tag {
        background-color: var(--ks-bg-tag-active);
        color: var(--ks-text-primary);
        font-size: var(--ks-font-size-xs);
        line-height: var(--ks-font-size-lg);
        padding: 0 var(--ks-spacing-2);
        border-radius: var(--ks-radius-base);
        text-transform: capitalize;
    }

    .information-icon {
        color: var(--ks-text-secondary);
        cursor: pointer;
    }
}

.form-groups {
    display: flex;
    flex-direction: column;
    gap: var(--ks-spacing-2);
    margin-top: var(--ks-spacing-3);
}

.group {
    border: 1px solid var(--ks-border-default);
    border-radius: var(--ks-radius-base);
    background: var(--ks-bg-surface);
    overflow: hidden;
}

.group-head {
    width: 100%;
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
    cursor: pointer;
    appearance: none;
    background: none;
    border: none;
    font-family: inherit;
    padding: var(--ks-spacing-3) var(--ks-spacing-4);
    text-align: left;
    transition: background-color 0.12s ease;
}

.group-head:hover {
    background: var(--ks-bg-hover);
}

.gh-caret {
    display: inline-flex;
    color: var(--ks-icon-muted);
    transition: transform 0.15s;
    transform: rotate(-90deg);
}

.gh-title.is-required::before {
    content: "*";
    margin-inline-end: var(--ks-spacing-1);
    color: var(--ks-text-error);
}

.group.is-open .gh-caret {
    transform: rotate(0deg);
}

.group.is-open .group-head {
    border-bottom: 1px solid var(--ks-border-subtle);
}

.gh-title {
    flex: 1;
    font-size: var(--ks-font-size-sm);
    font-weight: 600;
    color: var(--ks-text-primary);
}

.gh-count {
    min-width: 18px;
    padding: 0 var(--ks-spacing-2);
    font-size: var(--ks-font-size-2xs);
    font-weight: 600;
    text-align: center;
    color: var(--ks-text-muted);
    background: var(--ks-bg-tag-inactive);
    border-radius: var(--ks-radius-xl);
    font-variant-numeric: tabular-nums;
}

.group-body {
    padding: var(--ks-spacing-4) var(--ks-spacing-4) var(--ks-spacing-2);
}

.group-deprecated .gh-title {
    color: var(--ks-text-muted);
}
</style>

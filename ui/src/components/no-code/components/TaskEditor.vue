<template>
    <div v-if="!hideRunButton && playgroundStore.available && isTask && taskModel?.id && !navStack.length" class="flow-playground">
        <PlaygroundRunTaskButton :taskId="taskModel?.id" />
    </div>

    <FieldNavBreadcrumb
        v-if="navStack.length"
        :frames="navStack"
        :rootLabel="rootLabel"
        @navigate="onCrumb"
        @back="fieldNav.pop"
    />

    <KsAlert v-if="hasFailedDefinitions" type="error" :title="$t('block_editor.definition_load_error')" :closable="false" data-test="task-editor-definition-error">
        <template #action>
            <KsButton size="small" data-test="task-editor-definition-retry" @click="retryDefinitions">
                {{ $t("retry") }}
            </KsButton>
        </template>
    </KsAlert>
    <KsSkeleton v-if="isAwaitingSchema" :rows="5" animated data-test="task-editor-schema-skeleton" />
    <KsForm v-else-if="isTaskDefinitionBasedOnType && !navStack.length" labelPosition="top">
        <KsFormItem data-test="task-editor-type-field" stacked>
            <template #label>
                <div class="type-div">
                    <span class="asterisk">*</span>
                    <code>{{ $t("type") }}</code>
                </div>
            </template>
            <PluginSelect
                v-model="selectedTaskType"
                :blockSchemaPath
                @update:model-value="onTaskTypeSelect"
            />
            <FieldValidationErrors :errors="typeErrors" />
        </KsFormItem>
    </KsForm>
    <KsSkeleton v-if="!isAwaitingSchema && isAwaitingDefinition && !hasFailedDefinitions" :rows="5" animated data-test="task-editor-definition-skeleton" />
    <div data-test="task-editor-click" v-if="!isAwaitingSchema && !isAwaitingDefinition" @click="() => onTaskEditorClick(taskModel)">
        <TaskObject
            v-ks-loading="isLoading || isPluginSchemaLoading"
            v-if="!navStack.length && (selectedTaskType || !isTaskDefinitionBasedOnType) && schema"
            :modelValue="taskModel"
            @update:model-value="onTaskInput"
            :schema
            :properties
            :filterType="isTaskDefinitionBasedOnType"
        />
        <TaskObjectField
            v-else-if="navCurrent"
            :key="navCurrent.path"
            :schema="navCurrent.schema"
            :rootOverride="navCurrent.path"
            :fieldKey="navCurrent.label"
            :task="taskModel"
            :frameRoot="true"
            v-model="frameValue"
        />
    </div>
</template>

<script setup lang="ts">
    import {computed, inject, onActivated, onBeforeUnmount, provide, ref, toRaw, watch} from "vue"
    import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
    import TaskObject from "./tasks/TaskObject.vue"
    import TaskObjectField from "./tasks/TaskObjectField.vue"
    import PluginSelect from "../../plugins/PluginSelect.vue"
    import FieldNavBreadcrumb from "./FieldNavBreadcrumb.vue"
    import FieldValidationErrors from "./FieldValidationErrors.vue"
    import {useFieldNavigation} from "../utils/useFieldNavigation"
    import {countUnsetRequiredFields, findRequiredFieldFrames} from "../utils/requiredFields"
    import {NoCodeElement, Schemas, type FieldValue} from "../utils/types"
    import {Schema} from "./tasks/getTaskComponent"
    import {getPath, setPath, cloneDeep, isDeepEqual} from "@kestra-io/design-system"
    import {
        BLOCK_COMPONENT_OVERRIDE_INJECTION_KEY,
        FIELDNAME_INJECTION_KEY, FIELD_VALIDATION_ERRORS_INJECTION_KEY,
        PARENT_PATH_INJECTION_KEY,
        BLOCK_SCHEMA_PATH_INJECTION_KEY,
        FULL_SCHEMA_INJECTION_KEY,
        SCHEMA_DEFINITIONS_INJECTION_KEY,
        SCHEMA_LOADER_INJECTION_KEY,
        DATA_TYPES_MAP_INJECTION_KEY,
        ON_TASK_EDITOR_CLICK_INJECTION_KEY,
        FIELD_NAV_INJECTION_KEY,
        FULL_SOURCE_INJECTION_KEY,
        PLUGIN_DEFAULTS_INJECTION_KEY,
        UNSET_REQUIRED_FIELDS_INJECTION_KEY,
        NAVIGATE_TO_REQUIRED_FIELD_INJECTION_KEY,
    } from "../injectionKeys"
    import {removeNullAndUndefined} from "../utils/cleanUp"
    import {removeRefPrefix, usePluginsStore} from "../../../stores/plugins"
    import {usePlaygroundStore} from "../../../stores/playground"
    import {getValueAtJsonPath, resolve$ref} from "../../../utils/utils"
    import {chartDataType} from "../utils/chartDataType"
    import PlaygroundRunTaskButton from "../../inputs/PlaygroundRunTaskButton.vue"
    import {useMiscStore} from "override/stores/misc"

    defineOptions({
        name: "TaskEditor",
        inheritAttrs: false,
    })

    const modelValue = defineModel<string>()

    defineProps<{
        hideRunButton?: boolean
    }>()

    const pluginsStore = usePluginsStore()
    const playgroundStore = usePlaygroundStore()

    type PartialNoCodeElement = Partial<NoCodeElement>;

    const taskModel = ref<PartialNoCodeElement | undefined>({})
    const selectedTaskType = ref<string>()
    const isLoading = ref(false)

    const fieldNav = useFieldNavigation()
    provide(FIELD_NAV_INJECTION_KEY, fieldNav)
    const {stack: navStack, current: navCurrent} = fieldNav

    const fullSource = inject(FULL_SOURCE_INJECTION_KEY, ref(""))
    const pluginDefaultsForType = computed<Record<string, unknown>>(() => {
        const type = selectedTaskType.value || taskModel.value?.type
        if (!type) return {}
        let parsed: {pluginDefaults?: Array<{type?: string; values?: Record<string, unknown>}>} | undefined
        try {
            parsed = YAML_UTILS.parse(fullSource.value)
        } catch {
            return {}
        }
        const defaults = parsed?.pluginDefaults
        if (!Array.isArray(defaults)) return {}
        const merged: Record<string, unknown> = {}
        for (const entry of defaults) {
            if (entry?.type && (type === entry.type || type.startsWith(`${entry.type}.`)) && entry.values) {
                Object.assign(merged, entry.values)
            }
        }
        return merged
    })
    provide(PLUGIN_DEFAULTS_INJECTION_KEY, pluginDefaultsForType)

    const validationErrors = inject(FIELD_VALIDATION_ERRORS_INJECTION_KEY, undefined)
    const typeErrors = computed<string[]>(() => navStack.value.length ? [] : validationErrors?.value.get("type") ?? [])

    const rootLabel = computed(() =>
        taskModel.value?.id
        || selectedTaskType.value?.split(".").pop()
        || "task",
    )

    const frameValue = computed({
        get: () => (navCurrent.value ? getPath<FieldValue>(taskModel.value, navCurrent.value.path) : undefined),
        set: (value) => {
            if (!navCurrent.value) return
            const next = cloneDeep(toRaw(taskModel.value) ?? {})
            setPath(next as Record<string, unknown>, navCurrent.value.path, value)
            onTaskInput(next)
        },
    })

    function onCrumb(index: number) {
        if (index < 0) fieldNav.reset()
        else fieldNav.popTo(index)
    }

    watch(selectedTaskType, () => fieldNav.reset())

    const parentPath = inject(PARENT_PATH_INJECTION_KEY, "")
    const fieldName = inject(FIELDNAME_INJECTION_KEY, undefined)

    const blockSchemaPath = inject(BLOCK_SCHEMA_PATH_INJECTION_KEY, ref(""))

    const isTask = computed(() => ["task", "tasks"].includes(parentPath.split(".").pop() ?? ""))

    const isPlugin = computed(() => {
        return parentPath !== "inputs"
    })

    const schemaAtBlockPath = computed<Schema | undefined>(() => getValueAtJsonPath(fullSchema.value, blockSchemaPath.value))
    const isTaskDefinitionBasedOnType = computed(() => {
        const firstAnyOf = Array.isArray(schemaAtBlockPath.value?.anyOf) ? schemaAtBlockPath.value?.anyOf[0] : undefined
        if (!firstAnyOf) return false
        if(firstAnyOf.properties){
            return firstAnyOf?.properties?.type !== undefined
        }
        if(Array.isArray(firstAnyOf.allOf)){
            return firstAnyOf.allOf.some((item) => {
                const resolved = resolve$ref(fullSchema.value, item) as Schema | undefined
                return resolved?.properties?.type !== undefined
            })
        }
        return true
    })

    provide(BLOCK_SCHEMA_PATH_INJECTION_KEY, computed(() => selectedTaskType.value ? `#/definitions/${resolvedType.value}` : blockSchemaPath.value))

    watch(modelValue, (v) => {
        if (!v) {
            taskModel.value = {}
            selectedTaskType.value = undefined
        } else {
            setup()
        }
    }, {immediate: true})

    const fullSchema = inject(FULL_SCHEMA_INJECTION_KEY, ref<{
        definitions: Record<string, unknown>,
        $ref: string,
    }>({
        definitions: {},
        $ref: "",
    }))

    const properties = computed(() => {
        if(!resolvedProperties.value){
            return undefined
        }

        const updatedProperties = {...resolvedProperties.value}

        if (isTaskDefinitionBasedOnType.value) {
            delete updatedProperties["type"]
        }

        if(!updatedProperties?.id && (parentPath.endsWith("task")
            || parentPath.endsWith("tasks")
            || parentPath.endsWith("triggers"))){
            updatedProperties["id"] = {
                type: "string",
                $required: true,
            }
        }

        return updatedProperties
    })

    function setup() {
        taskModel.value = YAML_UTILS.parse<PartialNoCodeElement>(modelValue.value) ?? {}
        selectedTaskType.value = taskModel.value?.type
    }

    onActivated(() => {
        if(selectedTaskType.value && parentPath !== "inputs"){
            pluginsStore.updateDocumentation({cls: selectedTaskType.value, ...taskModel.value})
        }
    })

    const fieldDefinition = computed<Schema | undefined>(() => getValueAtJsonPath(fullSchema.value, blockSchemaPath.value))

    const typeMap = computed<Record<string, string[]>>(() => {
        if (fieldDefinition.value?.anyOf) {
            const f = fieldDefinition.value.anyOf.reduce((acc: Record<string, string[]>, item: { $ref?: string }) => {
                if (item.$ref) {
                    const resolvedItem = getValueAtJsonPath<Schema | undefined>(fullSchema.value, item.$ref)
                    if (resolvedItem?.allOf) {
                        let type = "", refValue
                        for (const subItem of resolvedItem.allOf) {
                            if (subItem.properties?.type?.const) {
                                type = subItem.properties.type.const
                            }
                            if (subItem.$ref) {
                                refValue = removeRefPrefix(subItem.$ref)
                            }
                        }
                        if (type && refValue) {
                            acc[type] = acc[type] || []
                            acc[type].push(refValue)
                        }
                    }

                    const typeField = resolvedItem?.properties?.type
                    if(!typeField){
                        return acc
                    }

                    if(typeField.enum){
                        for(const typeAsEnum of typeField.enum){
                            const key = String(typeAsEnum)
                            acc[key] = acc[key] || []
                            acc[key].push(removeRefPrefix(item.$ref))
                        }
                    }

                    const typeAsConst = typeField?.const

                    if (typeAsConst) {
                        acc[typeAsConst] = acc[typeAsConst] || []
                        acc[typeAsConst].push(removeRefPrefix(item.$ref))
                    }
                }
                return acc

            }, {})

            return f
        }

        return {}
    })

    const definitions = inject(SCHEMA_DEFINITIONS_INJECTION_KEY, ref<Record<string, Schema>>({}))

    const resolvedTypes = computed<string[]>(() => {
        return typeMap.value[selectedTaskType.value ?? ""] || []
    })

    const resolvedSchemas = computed(() => {
        return resolvedTypes.value.map((type) => definitions.value?.[type])
    })

    // The placeholder schema only knows the core models, so a block it cannot resolve waits for the full schema.
    const schemaLoader = inject(SCHEMA_LOADER_INJECTION_KEY, undefined)
    schemaLoader?.load()
    const isAwaitingSchema = computed(() => Boolean(schemaLoader?.isLoading.value) && (
        schemaAtBlockPath.value === undefined
        || (isTaskDefinitionBasedOnType.value && Boolean(selectedTaskType.value) && resolvedTypes.value.length === 0)
    ))

    // A stub only holds `type`: it is a definition still to be loaded, not a type without properties.
    const isAwaitingDefinition = computed(() => parentStubType.value !== undefined || (isTaskDefinitionBasedOnType.value
        && resolvedTypes.value.some((type) => definitions.value?.[type]?.$stub)))

    // A nested block path goes through the definition of its parent, or through a helper named `<name>@<parent>`.
    const parentStubType = computed(() => {
        const name = blockSchemaPath.value.match(/^#\/definitions\/([^/]+)\/./)?.[1].split("@").pop()
        const parent = name ? definitions.value?.[name] : undefined
        const type = parent?.properties?.type
        return parent?.$stub ? String(type?.const ?? type?.enum?.[0]) : undefined
    })

    // Nested types too, for the implementations and required fields read from their definitions.
    const stubTypesInUse = computed(() => {
        const used = new Set<string>(selectedTaskType.value ? [selectedTaskType.value] : [])
        if (parentStubType.value) used.add(parentStubType.value)
        collectTypes(taskModel.value, used)
        return [...used].filter((type) => pluginsStore.flowStubTypes.has(type))
    })

    function collectTypes(value: unknown, types: Set<string>) {
        if (typeof value !== "object" || value === null) return
        for (const [key, child] of Object.entries(value)) {
            if (key === "type" && typeof child === "string") types.add(child)
            else collectTypes(child, types)
        }
    }

    const failedTypes = ref(new Set<string>())
    const hasFailedDefinitions = computed(() => stubTypesInUse.value.some((type) => failedTypes.value.has(type)))

    function loadDefinitions(types: string[]) {
        for (const type of types.filter((type) => !failedTypes.value.has(type))) {
            pluginsStore.loadFlowDefinitions(type).catch(() => failedTypes.value.add(type))
        }
    }

    function retryDefinitions() {
        failedTypes.value.clear()
        loadDefinitions(stubTypesInUse.value)
    }

    watch(stubTypesInUse, loadDefinitions, {immediate: true})

    const dataTypes = computed(() => {
        const types = new Set<string>()
        for(const s of resolvedSchemas.value){
            const typeConst = chartDataType(s, fullSchema.value)
            if(typeConst){
                types.add(typeConst)
            }
        }
        return Array.from(types)
    })

    const versionedSchema = ref<Schemas|undefined>()
    const isPluginSchemaLoading = ref(false)

    watch([selectedTaskType, resolvedTypes], async ([val, types]) => {
        if(types.length > 1 && val && dataTypes.value.length <= 1){
            isPluginSchemaLoading.value = true
            try{
                const {schema} = await pluginsStore.load({
                    cls: val,
                    version: taskModel.value?.version,
                })
                versionedSchema.value = schema?.properties as Schemas | undefined
            } catch {
                versionedSchema.value = undefined
            } finally {
                isPluginSchemaLoading.value = false
            }
        } else {
            versionedSchema.value = undefined
        }
    }, {immediate: true})

    const resolvedType = computed<string>(() => {
        if(resolvedTypes.value.length > 1 && selectedTaskType.value){
            const dataType = taskModel.value?.data?.type
            if(dataType){
                for(const typeLocal of resolvedTypes.value){
                    if(chartDataType(definitions.value?.[typeLocal], fullSchema.value) === dataType){
                        return typeLocal
                    }
                }
            }
        }

        return resolvedTypes.value
            ? (resolvedTypes.value.length === 1
                ? resolvedTypes.value[0]
                : selectedTaskType.value ?? "")
            : ""
    })

    const REQUIRED_FIELDS = ["id", "data"]

    const schema = computed(() => {
        const localSchema = resolvedLocalSchema.value as Schema | undefined
        if(isTaskDefinitionBasedOnType.value && localSchema){
            localSchema.required = localSchema.required ?? []
            for(const field of REQUIRED_FIELDS){
                if(!localSchema.required.includes(field) && resolvedProperties.value?.[field]){
                    localSchema.required.push(field)
                }
            }
        }
        return localSchema
    })

    const resolvedLocalSchema = computed<Schema | Schemas | undefined>(() => {
        return versionedSchema.value ?? (isTaskDefinitionBasedOnType.value
            ? definitions.value?.[resolvedType.value] ?? {}
            : schemaAtBlockPath.value)
    })

    const resolvedProperties = computed<Schemas["properties"] | undefined>(() => {
        if ((resolvedLocalSchema.value as Schema | undefined)?.properties) {
            return (resolvedLocalSchema.value as Schema).properties
        }

        if(resolvedTypes.value.length > 1){
            const schemas = resolvedSchemas.value

            const firstSchemaProps = schemas[0]?.properties
            if (!firstSchemaProps || schemas.some((s) => !s?.properties)) {
                return undefined
            }

            const commonProps = Object.keys(firstSchemaProps).filter((key) => {
                return schemas.every((s) => s?.properties?.[key] !== undefined)
            }).reduce((acc, key) => {
                if (schemas.every((s) => {
                    return isDeepEqual(firstSchemaProps[key], s?.properties?.[key])
                })) {
                    acc[key] = firstSchemaProps[key]
                }
                return acc
            }, {} as Record<string, Schema>)

            if(dataTypes.value.length > 1){
                commonProps["data"] = {
                    type: "object",
                    $ref: "#/definitions/",
                }
            }

            return commonProps
        }

        return undefined
    })

    const dataTypesMap = computed(() => dataTypes.value.length > 1 ? {
        data: dataTypes.value,
    } : {})

    provide(DATA_TYPES_MAP_INJECTION_KEY, dataTypesMap)

    const miscStore = useMiscStore()
    const hash = computed(() => miscStore.configs?.pluginsHash ?? 0)

    watch([selectedTaskType, fullSchema], ([task]) => {
        if (task) {
            if(isPlugin.value){
                pluginsStore.updateDocumentation({cls: task, version: taskModel.value?.version, hash: hash.value})
            }
        }
    }, {immediate: true})

    const blockComponentOverride = inject(BLOCK_COMPONENT_OVERRIDE_INJECTION_KEY, undefined)

    function onTaskInput(val: PartialNoCodeElement | undefined) {
        taskModel.value = val
        if(fieldName){
            val = {
                [fieldName]: val,
            }
        }

        // A field an edition renders with its own component owns its value, empty cells included.
        const keepAsIs = (key: string, parent: Record<string, unknown>) => Boolean(blockComponentOverride?.(key, parent))
        modelValue.value = YAML_UTILS.stringify(removeNullAndUndefined(toRaw(val), keepAsIs))
    }

    function onTaskTypeSelect() {
        // The properties of the old type cannot carry over, but the id is not one of them: dropping
        // it leaves a task the backend cannot even name in a validation error.
        const value: PartialNoCodeElement = {
            ...(taskModel.value?.id ? {id: taskModel.value.id} : {}),
            type: selectedTaskType.value ?? "",
        }

        onTaskInput(value)
    }

    const onTaskEditorClick = inject(ON_TASK_EDITOR_CLICK_INJECTION_KEY, (elt?: PartialNoCodeElement) => {
        if(isPlugin.value && elt?.type){
            pluginsStore.updateDocumentation({cls: elt.type, version: elt.version, hash: hash.value})
        }else{
            pluginsStore.updateDocumentation()
        }
    })

    const requiredFieldsSchema = computed(() => ({
        ...schema.value,
        properties: (schema.value as Schema | undefined)?.properties ?? properties.value,
    }))

    const unsetRequiredFields = computed(() =>
        countUnsetRequiredFields(taskModel.value, requiredFieldsSchema.value, definitions.value),
    )

    const unsetRequiredFieldsState = inject(UNSET_REQUIRED_FIELDS_INJECTION_KEY, undefined)
    watch(unsetRequiredFields, (value) => {
        if (unsetRequiredFieldsState) unsetRequiredFieldsState.value = value
    }, {immediate: true})

    function navigateToRequiredField(path: string): boolean {
        const frames = findRequiredFieldFrames(taskModel.value, requiredFieldsSchema.value, definitions.value, path)
        if (!frames) return false

        fieldNav.reset()
        for (const frame of frames) fieldNav.push(frame)
        return true
    }

    const navigateToRequiredFieldState = inject(NAVIGATE_TO_REQUIRED_FIELD_INJECTION_KEY, undefined)
    if (navigateToRequiredFieldState) navigateToRequiredFieldState.value = navigateToRequiredField

    onBeforeUnmount(() => {
        if (unsetRequiredFieldsState) unsetRequiredFieldsState.value = []
        if (navigateToRequiredFieldState) navigateToRequiredFieldState.value = undefined
    })
</script>

<style scoped>
    .type-div {
        display: flex;
        text-transform: lowercase;
        align-items: center;
        gap: 0.25rem;
        font-weight: 600;
        .asterisk {
            color: var(--ks-status-error);
        }
        code {
            color: var(--ks-text-primary);
        }
    }

    .flow-playground{
        display: flex;
        justify-content: end;
    }
</style>

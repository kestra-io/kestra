<template>
    <TaskEnum
        v-if="enumSchema"
        :schema="enumSchema"
        :modelValue="model"
        :required="required"
        :root="root"
        :allowCreate="enumAllowsCustomValues"
        @update:model-value="onInput"
    />
    <TaskString
        v-else-if="constraintOnlySchema"
        :schema="constraintOnlySchema"
        :modelValue="stringModel"
        @update:model-value="onInput"
    />
    <TaskString
        v-else-if="durationSchema"
        :schema="durationSchema"
        :modelValue="stringModel"
        @update:model-value="onInput"
    />
    <TaskString
        v-else-if="booleanStringSchema"
        :schema="booleanStringSchema"
        :modelValue="stringModel"
        @update:model-value="onInput"
    />
    <TaskString
        v-else-if="singleStringSchema"
        :schema="singleStringSchema"
        :modelValue="stringModel"
        @update:model-value="onInput"
    />
    <template v-else>
        <KsFormItem data-test="task-any-of-anyof-switch-field" stacked class="anyof-switch">
            <KsSegmented
                data-test="task-any-of-selected-schema-segmented"
                v-model="selectedSchema"
                :options="schemaOptions"
                size="small"
                @change="(value) => onSelectType(String(value))"
            />
        </KsFormItem>
        <KsForm labelPosition="top" class="anyof-form" v-if="selectedSchema">
            <component
                :is="currentSchemaType"
                v-if="currentSchema"
                :modelValue="modelValue"
                :schema="currentSchema"
                :root="root"
                :properties="Object.fromEntries(filteredProperties)"
                @update:model-value="onAnyOfInput"
                merge
            />
        </KsForm>
    </template>
</template>

<script setup lang="ts">
    import {ref, computed, watch, onMounted, nextTick, inject} from "vue"
    import {useI18n} from "vue-i18n"
    import {Schema} from "./getTaskComponent"
    import {isPlainObject} from "@kestra-io/design-system"
    import {className} from "../../../plugins/schema/utils/schemaUtils"
    import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
    import {SCHEMA_DEFINITIONS_INJECTION_KEY} from "../../injectionKeys"
    import {useBlockComponent} from "./useBlockComponent"
    import TaskString from "./TaskString.vue"
    import TaskEnum from "./TaskEnum.vue"

    const props = defineProps<{
        schema: Schema,
        required?: boolean,
        root?: string
    }>()

    defineOptions({inheritAttrs: false})

    type ModelValue =
        | string
        | number
        | boolean
        | unknown[]
        | Record<string, unknown>
        | undefined

    const model = defineModel<ModelValue>()
    const stringModel = computed(() =>
        typeof model.value === "string" || typeof model.value === "boolean"
            ? model.value
            : undefined,
    )
    const emit = defineEmits(["update:selectedSchema"])
    const {t} = useI18n()

    const selectedSchema = ref<string>()
    const delayedSelectedSchema = ref<string>()
    const finishedMounting = ref(false)

    function consolidateAllOfSchemas(schema: Schema, definitions: Record<string, Schema>) {
        if (schema?.allOf?.length) {
            return {
                ...schema,
                ...schema.allOf.reduce<Schema>((acc, item) => {
                    if(!acc.required){
                        return acc
                    }
                    if (item.$ref) {
                        const refSchema = definitions[item.$ref.split("/").pop() ?? "---"]
                        if (refSchema) {
                            return {
                                ...acc,
                                required: [
                                    ...acc.required,
                                    ...(refSchema.required ?? []),
                                ],
                                properties: {
                                    ...acc.properties,
                                    ...refSchema.properties,
                                },
                            }
                        }
                    } else {
                        return {
                            ...acc,
                            required: [
                                ...acc.required,
                                ...(item.required ?? []),
                            ],
                            properties: {
                                ...acc.properties,
                                ...item.properties,
                            },
                        }
                    }
                    return acc
                }, {
                    type: "object",
                    properties: {},
                    required: [],
                    $language: "",
                }),

            }
        }
        return schema
    }

    const schemas = computed(() => {
        if (!props.schema?.anyOf || !Array.isArray(props.schema.anyOf)) return []
        const mapped = props.schema.anyOf.map((schema: Schema) => {
            if (schema.allOf && Array.isArray(schema.allOf)) {
                if (schema.allOf.length === 2 && schema.allOf[0].$ref && !schema.allOf[1].$ref) {
                    return {
                        ...schema.allOf[1],
                        $ref: schema.allOf[0].$ref,
                    }
                }
            }
            return schema
        })
        const seen = new Set<string>()
        return mapped.filter((schema: Schema) => {
            const key = JSON.stringify(schema)
            if (seen.has(key)) return false
            seen.add(key)
            return true
        })
    })

    // Branches that only constrain the value (`enum`, `pattern`, ...) without naming a type of their own, as the
    // backend emits for `@TimezoneId` fields: `anyOf: [{enum: [...zone ids]}, {pattern: ...offset...}]`. There is
    // nothing to choose between, so the property renders as a single field of its own type instead of a switch.
    const constraintOnlySchemas = computed(() => {
        const list = schemas.value
        return list.length > 0 && list.every((item: Schema) =>
            item.type === undefined && item.$ref === undefined
            && !item.properties && !item.items && !item.allOf && !item.anyOf && !item.oneOf,
        )
    })

    const enumSchema = computed<Record<string, unknown> | null>(() => {
        if (!constraintOnlySchemas.value) return null
        const values = [...new Set(schemas.value.flatMap((item: Schema) => item.enum ?? []))]
        return values.length ? {...props.schema, anyOf: undefined, enum: values} : null
    })

    // A branch without an `enum` (e.g. the offset `pattern`) accepts values outside the list.
    const enumAllowsCustomValues = computed(() => schemas.value.some((item: Schema) => item.enum === undefined))

    const constraintOnlySchema = computed<Schema | null>(() =>
        constraintOnlySchemas.value ? {...props.schema, anyOf: undefined} : null,
    )

    const singleStringSchema = computed<Schema | null>(() => {
        const list = schemas.value
        return list.length === 1 && list[0].type === "string" && !list[0].properties ? list[0] : null
    })

    const durationSchema = computed<Schema | null>(() => {
        const list = schemas.value
        if (list.length !== 2) return null
        const duration = list.find((item: Schema) => item.type === "string" && item.format === "duration")
        const string = list.find((item: Schema) => item.type === "string" && !item.format)
        return duration && string ? duration : null
    })

    const booleanStringSchema = computed<Schema | null>(() => {
        const list = schemas.value
        if (list.length !== 2) return null
        const bool = list.find((item: Schema) => item.type === "boolean")
        const string = list.find((item: Schema) => item.type === "string" && !item.format)
        return bool && string ? {type: "boolean", $language: props.schema.$language} as Schema : null
    })

    const allSchemaSameType = computed(() => {
        if (schemas.value.length < 2) return false
        const firstType = schemas.value[0].type
        if(firstType === undefined){
            return false
        }
        return schemas.value.every((schema: Schema) => schema.type === firstType)
    })

    function makeKey(schema: Schema) {
        if(typeof schema.type === "object"){
            return schema.type.const
        }
        if(allSchemaSameType.value && schema.items){
            return `${schema.type}.${schema.items.type}${schema.items.format ? `.${schema.items.format}` : ""}`
        }
        return schema.format ?? schema.type
    }

    const schemaByType = computed(() => {
        return schemas.value.reduce((acc: Record<string, Schema>, schema: Schema) => {
            acc[makeKey(schema) ?? ""] = schema
            return acc
        }, {})
    })

    const constantType = computed(() => currentSchema.value?.properties?.type?.const)

    const filteredProperties = computed(() =>
        currentSchema.value?.properties
            ? Object.entries(currentSchema.value.properties).filter(([key, schema]: [string, Schema]) => !(key === "type" && schema?.const))
            : [],
    )

    const definitions = inject(SCHEMA_DEFINITIONS_INJECTION_KEY, computed<Record<string, Schema>>(() => ({})))

    const currentSchema = computed(() => {
        if(!delayedSelectedSchema.value) return undefined
        const rawSchema = definitions.value[delayedSelectedSchema.value] ?? schemaByType.value[delayedSelectedSchema.value]
        return consolidateAllOfSchemas(rawSchema, definitions.value)
    })

    const {getBlockComponent} = useBlockComponent()

    const currentSchemaType = computed(() =>
        currentSchema.value ? getBlockComponent.value(currentSchema.value) : undefined,
    )

    const schemaOptions = computed<{label: string, value: string, id: string}[]>(() => {
        if(allSchemaSameType.value){
            return schemas.value.map((schema) => {
                const itemsType = schema.type === "array" ? schema.items?.format ?? schema.items?.type : schema.format ?? schema.type
                const itemsTypeString = typeof itemsType === "object" ? itemsType.const : itemsType

                return {
                    label: itemsTypeString ? itemsTypeString.charAt(0).toUpperCase() + itemsTypeString.slice(1) : "Unknown",
                    value: makeKey(schema) ?? "",
                    id: itemsTypeString ?? "",
                }
            })
        }

        if (!schemas.value?.length || !definitions.value) return []
        const schemaRefsArray = (schemas.value as {$ref?: string, type: string}[])
            .map((schema) => schema.$ref?.split("/").pop() ?? schema.type)
            .filter((schemaRef) => schemaRef !== undefined)
            .map((schemaRef) => typeof definitions.value[schemaRef]?.type === "object" ? definitions.value[schemaRef]?.type?.const : schemaRef)
            .map((schemaRef: string) => schemaRef.split("."))

        let mismatch = false
        const commonPart = schemaRefsArray[0]
            ?.filter((schemaRef: string, index: number) => {
                if (!mismatch && schemaRefsArray.every((item: string[]) => item[index] === schemaRef)) {
                    return true
                } else {
                    mismatch = true
                    return false
                }
            })
            .map((schemaRef: string) => `${schemaRef}.`)
            .join("")

        return schemas.value.map((schema: Schema) => {
            const schemaRef = schema.$ref
                ? schema.$ref.split("/").pop()
                : schema.type

            if (!schemaRef) {
                return {
                    label: t("no_code.unknown_schema"),
                    value: "",
                    id: "",
                }
            }

            const cleanSchemaRef = typeof schemaRef === "string" ? schemaRef.replace(/-\d+$/, "") : schemaRef.const
            const lastPartOfValue = commonPart ? cleanSchemaRef.slice(commonPart.length) : className(cleanSchemaRef)

            return {
                label: lastPartOfValue?.charAt(0).toUpperCase() + lastPartOfValue?.slice(1),
                value: typeof schemaRef === "string" ? schemaRef : schemaRef.const,
                id: cleanSchemaRef,
            }
        }).filter((schema) => schema.value !== undefined)
    })

    watch(() => constantType.value, (val) => {
        if (!finishedMounting.value) return
        if (!val) {
            onInput(undefined)
            return
        }
        if (isPlainObject(model.value)) {
            for (const key in model.value) {
                if (key !== "type" && !filteredProperties.value?.some(([k]) => k === key)) {
                    delete model.value[key]
                }
            }
        }
        onAnyOfInput(
            isPlainObject(model.value) ? {...model.value} : {type: val},
        )
    })

    watch(selectedSchema, (val) => {
        emit("update:selectedSchema", val)
        nextTick(() => {
            delayedSelectedSchema.value = val
        })
    })

    onMounted(() => {
        if (durationSchema.value || constraintOnlySchemas.value) return
        let schema = schemaOptions.value?.find((item) =>
            item.value === (
                isPlainObject(model.value) ? model.value.type : undefined
            ) ||
            (typeof model.value === "string" && item.value === "string") ||
            (typeof model.value === "number" && item.value === "integer") ||
            (Array.isArray(model.value) && item.value === "array") ||
            (typeof model.value === "object" && item.value === "object") ||
            (Array.isArray(model.value) && typeof model.value[0] === "number" && item.value === "array.number") ||
            (Array.isArray(model.value) && typeof model.value[0] === "string" && !isNaN(Date.parse(item.value)) && item.value === "array.string.date-time") ||
            (Array.isArray(model.value) && typeof model.value[0] === "string" && item.value === "array.string"),
        )
        if (!schema && isPlainObject(model.value) && model.value.type) {
            const type = model.value.type
            schema = schemaOptions.value?.find((item) => {
                const raw = definitions.value[item.value] ?? schemaByType.value[item.value]
                return consolidateAllOfSchemas(raw, definitions.value)?.properties?.type?.const === type
            })
        }
        if (!schema && isPlainObject(model.value) && !model.value.type) {
            const objects = schemaOptions.value.filter((item) => consolidateAllOfSchemas(definitions.value[item.value], definitions.value)?.type === "object")
            schema = objects.length === 1 ? objects[0] : undefined
        }
        selectedSchema.value = schema?.value
        if (!selectedSchema.value && schemas.value.length > 0 && props.required) {
            selectedSchema.value = typeof schemas.value[0].type === "object" ? schemas.value[0].type.const : schemas.value[0].type
        }
        if (schema) {
            onSelectType(schema.value)
        }
        nextTick(() => {
            finishedMounting.value = true
        })
    })

    function onSelectType(value: string) {
        if (typeof model.value === "string" && (value === "object" || value === "array")) {
            let parsedValue: unknown = {}
            try {
                parsedValue = YAML_UTILS.parse(model.value) ?? {}
                if (value === "array" && !Array.isArray(parsedValue)) {
                    parsedValue = [parsedValue]
                }
            } catch {
            }
        }
        if (value === "string") {
            if (Array.isArray(model.value) && model.value.length === 1) {
                model.value = model.value[0] as string
            } else if (typeof model.value !== "string") {
                model.value = YAML_UTILS.stringify(model.value)
            }
        }
        selectedSchema.value = value
        if (currentSchema.value?.properties && model.value === undefined) {
            const defaultValues: Record<string, unknown> = {}
            for (let prop in currentSchema.value.properties) {
                if (
                    currentSchema.value.properties[prop].$required &&
                    currentSchema.value.properties[prop].default
                ) {
                    defaultValues[prop] = currentSchema.value.properties[prop].default
                }
            }
            onInput(defaultValues)
        }
        delayedSelectedSchema.value = value
    }

    function onAnyOfInput(value: unknown) {
        if (
            constantType.value?.length &&
            typeof value === "object" &&
            value !== null &&
            !Array.isArray(value)
        ) {
            value = {
                ...value,
                type: constantType.value,
            }
        }
        onInput(value)
    }

    function isModelValue(value: unknown): value is ModelValue {
        return value === undefined
            || typeof value === "string"
            || typeof value === "number"
            || typeof value === "boolean"
            || Array.isArray(value)
            || isPlainObject(value)
    }

    function onInput(value: unknown) {
        model.value = isModelValue(value) ? value : undefined
    }

    function resetSelectType() {
        selectedSchema.value = undefined
        nextTick(() => {
            onInput(undefined)
        })
    }

    defineExpose({
        resetSelectType,
    })
</script>

<style scoped>
.anyof-form {
    width: 100%;
}

.anyof-switch {
    margin-bottom: var(--ks-spacing-2);
}
</style>

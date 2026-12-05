<template>
    <div class="task-nested" :class="{'task-nested--bare': bare}">
        <TaskObject
            v-bind="$attrs"
            :properties="computedProperties"
            :schema="computedSchema"
            merge
        />
    </div>
</template>

<script lang="ts" setup>
    import {computed, inject, ref} from "vue"
    import TaskObject from "./TaskObject.vue"
    import {resolve$ref} from "../../../../utils/utils"
    import type {Schema} from "./getTaskComponent"
    import {FULL_SCHEMA_INJECTION_KEY} from "../../injectionKeys"

    defineOptions({inheritAttrs: false})

    const props = withDefaults(defineProps<{
        schema: Schema,
        properties?: Record<string, Schema>,
        bare?: boolean,
    }>(), {
        properties: undefined,
        bare: false,
    })

    const fullSchema = inject(FULL_SCHEMA_INJECTION_KEY, ref({}))

    const resolvedAllOfSchemas = computed<Schema[]>(() => {
        if (!props.schema?.allOf && !props.schema?.$ref) return []
        const schemas: Schema[] = props.schema.allOf ?? [props.schema]
        return schemas.map((item) => resolve$ref(fullSchema.value, item))
    })

    const computedProperties = computed(() => {
        if (!resolvedAllOfSchemas.value.length) {
            return props.schema?.properties || {}
        }
        return resolvedAllOfSchemas.value.reduce<Record<string, Schema>>((acc, item) => ({
            ...acc,
            ...item?.properties,
        }), {})
    })

    const computedRequired = computed(() => [
        ...new Set(resolvedAllOfSchemas.value.flatMap((item) => item?.required ?? [])),
    ])

    const computedRequiredGroups = computed(() => [
        ...new Set(resolvedAllOfSchemas.value.flatMap((item) => item?.$requiredGroups ?? [])),
    ])

    const computedSchema = computed<Schema>(() => ({
        ...props.schema,
        ...(computedRequired.value.length ? {required: computedRequired.value} : {}),
        ...(computedRequiredGroups.value.length ? {$requiredGroups: computedRequiredGroups.value} : {}),
    }))
</script>

<style scoped>
.task-nested {
    border-left: 2px solid var(--ks-border-subtle);
    padding-left: var(--ks-spacing-4);
}

.task-nested--bare {
    border-left: none;
    padding-left: 0;
}
</style>

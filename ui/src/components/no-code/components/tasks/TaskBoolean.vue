<template>
    <KsSwitch
        data-test="task-boolean-current-value-switch"
        :modelValue="currentValue"
        :aria-label="fieldName"
        @update:model-value="onInput"
    />
</template>

<script setup lang="ts">
    import {computed} from "vue"

    const props = withDefaults(defineProps<{
        modelValue?: unknown
        root?: string
        schema?: {default?: boolean | string}
    }>(), {
        modelValue: undefined,
        root: undefined,
        schema: undefined,
    })

    const emit = defineEmits<{(e: "update:modelValue", value: boolean): void}>()

    const fieldName = computed(() => props.root?.split(".").pop()?.replace(/\[\d+\]$/, "") || undefined)

    // A default declared with @Schema(defaultValue) reaches the schema as text; the switch writes false for any value that is not a boolean.
    const schemaDefault = computed(() => {
        const value = props.schema?.default
        return typeof value === "string" ? value === "true" : value
    })

    const currentValue = computed(() => {
        if (props.modelValue === undefined) return schemaDefault.value
        return typeof props.modelValue === "boolean" ? props.modelValue : undefined
    })

    const onInput = (value: string | number | boolean | undefined) => emit("update:modelValue", Boolean(value))
</script>

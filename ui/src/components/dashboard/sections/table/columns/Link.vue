<template>
    <KsEntityLink
        v-if="props.flow && linkData.FLOW_ID && linkData.NAMESPACE"
        entity="flow"
        :value="label"
        :to="{name: 'flows/update', params: {namespace: linkData.NAMESPACE, id: linkData.FLOW_ID}}"
        noIcon
    />

    <RouterLink v-else-if="props.execution && label" :to="executionRoute">
        <code class="link colored">
            {{ label.slice(0, 8) }}
        </code>
    </RouterLink>

    <code v-else class="link">{{ label }}</code>
</template>

<script setup lang="ts">
    import {PropType, computed} from "vue"

    const props = defineProps({
        execution: {type: Boolean, default: false},
        flow: {type: Boolean, default: false},
        row: {type: Object as PropType<Record<string, any>>, required: true},
        field: {type: String, required: true},
        columns: {type: Object as PropType<Record<string, any>>, required: true},
    })

    const label = computed(() => props.row[props.field])

    const linkData = computed(() => {
        const result: Partial<Record<"FLOW_ID" | "NAMESPACE", any>> = {}

        for (const key in props.columns) {
            const config = props.columns[key]
            const fieldValue = props.row[key]

            if ((config?.field === "FLOW_ID" || config?.field === "NAMESPACE") && !config.agg) {
                result[config.field as "FLOW_ID" | "NAMESPACE"] = fieldValue
            }
        }

        return result
    })

    const executionRoute = computed(() => linkData.value.FLOW_ID && linkData.value.NAMESPACE
        ? {name: "executions/update", params: {namespace: linkData.value.NAMESPACE, flowId: linkData.value.FLOW_ID, id: label.value}}
        : {name: "executions/redirect", params: {id: label.value}})
</script>

<style scoped>
.link {
    color: var(--ks-text-primary);
    font-size: var(--ks-font-size-sm);
}
.link.colored {
    color: var(--ks-text-link);
}
</style>

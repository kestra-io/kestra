<template>
    <KsEntityLink
        data-test="link-flows-update-entity-link"
        v-if="props.flow && linkData.FLOW_ID && flowNamespace"
        entity="flow"
        :value="label"
        :to="{name: 'flows/update', params: {namespace: flowNamespace, id: linkData.FLOW_ID}}"
        noIcon
    />

    <RouterLink data-test="link-executions-update-link" v-else-if="executionLink && label" :to="{name: 'executions/update', params: {...executionLink, id: label}}">
        <KsId :value="label" />
    </RouterLink>

    <code v-else class="link">{{ label }}</code>
</template>

<script setup lang="ts">
    import {PropType, computed} from "vue"
    import {KsId} from "@kestra-io/design-system"
    import type {Column} from "../../../types.ts"

    const props = defineProps({
        flow: {type: Boolean, default: false},
        row: {type: Object as PropType<Record<string, unknown>>, required: true},
        field: {type: String, required: true},
        columns: {type: Object as PropType<Record<string, Column>>, required: true},
    })

    const label = computed(() => String(props.row[props.field] ?? ""))

    const linkData = computed(() => {
        const result: Partial<Record<"FLOW_ID" | "NAMESPACE", string>> = {}

        for (const key in props.columns) {
            const config = props.columns[key]
            const fieldValue = props.row[key]

            if ((config?.field === "FLOW_ID" || config?.field === "NAMESPACE") && !config.agg && fieldValue != null) {
                result[config.field] = String(fieldValue)
            }
        }

        return result
    })

    const executionLink = computed(() => {
        const link = props.row._execution
        return link && typeof link === "object" && "namespace" in link && "flowId" in link
            ? {namespace: String(link.namespace), flowId: String(link.flowId)}
            : undefined
    })

    const flowNamespace = computed(() => linkData.value.NAMESPACE ?? executionLink.value?.namespace)
</script>

<style scoped>
.link {
    color: var(--ks-text-primary);
    font-size: var(--ks-font-size-sm);
}
</style>

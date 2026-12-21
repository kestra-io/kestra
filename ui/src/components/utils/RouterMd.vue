<template>
    <span>
        <router-link data-test="router-md-executions-update-link" :to="{name: 'executions/update', params: {id: props.execution, namespace: props.namespace, flowId: props.flowId}}">
            {{ props.execution }}
        </router-link>
        {{ $t('for flow') }}
        <router-link data-test="router-md-flows-update-link" :to="{name: 'flows/update', params: {namespace: props.namespace, id: props.flowId}}">
            {{ props.namespace }}.{{ props.flowId }}
        </router-link>
    </span>
</template>

<script setup lang="ts">
    const props = defineProps<{
        execution: string;
        flowId: string;
        namespace: string;
    }>()
</script>

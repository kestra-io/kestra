<template>
    <RouterLink data-test="link-router-link" v-if="to" :to>
        <code class="link">{{ props.node.flow }}</code>
    </RouterLink>

    <code v-else class="link">{{ props.node.flow }}</code>
</template>

<script setup lang="ts">
    import {computed} from "vue"

    import {ASSET} from "../utils/types"
    import type {Types, Node} from "../utils/types"

    const props = defineProps<{
        node: Node;
        subtype: Types;
    }>()

    const to = computed(() => {
        const base = {namespace: props.node.namespace}

        if (props.subtype === ASSET) {
            return {
                name: "assets/update",
                params: {...base, assetId: props.node.flow},
            }
        } else if ("id" in props.node.metadata && props.node.metadata.id) {
            return {
                name: "executions/update",
                params: {...base, flowId: props.node.flow, id: props.node.metadata.id},
            }
        } else {
            return {
                name: "flows/update",
                params: {...base, id: props.node.flow},
            }
        }
    })
</script>

<style scoped>
code.link {
    display: block;
    max-width: 100%;
    font-size: var(--ks-font-size-sm);
    color: var(--ks-text-link);
}
</style>

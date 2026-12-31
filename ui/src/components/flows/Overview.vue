<template>
    <KsSplitter v-if="split" class="split" data-test="overview-split" @resizeEnd="onResizeEnd">
        <KsSplitterPanel :size="definitionSize" min="20%" max="60%">
            <PublishedDefinition side />
        </KsSplitterPanel>
        <KsSplitterPanel>
            <Dashboard v-if="hasExecutions" :header="false" isFlow />
            <NoExecutions v-else-if="hasNoExecutions" />
        </KsSplitterPanel>
    </KsSplitter>
    <template v-else>
        <PublishedDefinition v-if="hasDefinition" />
        <Dashboard v-if="hasExecutions" :header="false" isFlow />
        <NoExecutions v-else-if="hasNoExecutions" />
    </template>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useLocalStorage, useMediaQuery} from "@vueuse/core"
    import {useExecutionsStore} from "../../stores/executions"

    defineOptions({inheritAttrs: false})

    import Dashboard from "../dashboard/Dashboard.vue"
    import NoExecutions from "../flows/NoExecutions.vue"
    import PublishedDefinition from "./PublishedDefinition.vue"
    import {useFlowStore} from "../../stores/flow"
    import {storageKeys} from "../../utils/constants"

    const flowStore = useFlowStore()
    const flow = computed(() => flowStore.flow)
    const executionsStore = useExecutionsStore()

    const hasDefinition = computed(() => Boolean(flow.value) && !flowStore.isDraftOnly)
    const isWide = useMediaQuery("(min-width: 1600px)")
    const split = computed(() => isWide.value && hasDefinition.value)

    const definitionSize = useLocalStorage(storageKeys.FLOW_OVERVIEW_DEFINITION_SIZE, "30%")
    const onResizeEnd = (_index: number, sizes: number[]) => {
        definitionSize.value = `${Math.round(sizes[0] / (sizes[0] + sizes[1]) * 100)}%`
    }

    const total = ref(0)
    const loaded = ref(false)

    defineEmits(["expand-subflow"])

    const hasExecutions = computed(() => loaded.value && Boolean(flow.value) && total.value > 0)
    const hasNoExecutions = computed(() => loaded.value && Boolean(flow.value) && !total.value)

    const flowKey = computed(() => flow.value?.id ? `${flow.value.namespace}/${flow.value.id}` : undefined)

    watch(flowKey, (key) => {
        if (!key || !flow.value) return
        loaded.value = false
        executionsStore
            .findExecutions({"filters[namespace][EQUALS]": flow.value.namespace, "filters[flowId][EQUALS]": flow.value.id})
            .then((r) => {
                if (key !== flowKey.value) return
                total.value = r.total ?? 0
                loaded.value = true
            })
    }, {immediate: true})
</script>

<style scoped>
    .split {
        height: calc(100dvh - 9.5rem);
    }
</style>

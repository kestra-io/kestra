<template>
    <div class="overview" :class="{split}">
        <PublishedDefinition v-if="hasDefinition" class="definition" :side="split" />
        <div class="activity">
            <Dashboard
                v-if="loaded && total && flow"
                :header="false"
                isFlow
            />
            <NoExecutions v-else-if="loaded && flow && !total" />
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useMediaQuery} from "@vueuse/core"
    import {useExecutionsStore} from "../../stores/executions"

    defineOptions({inheritAttrs: false})

    import Dashboard from "../dashboard/Dashboard.vue"
    import NoExecutions from "../flows/NoExecutions.vue"
    import PublishedDefinition from "./PublishedDefinition.vue"
    import {useFlowStore} from "../../stores/flow"

    const flowStore = useFlowStore()
    const flow = computed(() => flowStore.flow)
    const executionsStore = useExecutionsStore()

    const hasDefinition = computed(() => Boolean(flow.value) && !flowStore.isDraftOnly)
    const isWide = useMediaQuery("(min-width: 1600px)")
    const split = computed(() => isWide.value && hasDefinition.value)

    const total = ref(0)
    const loaded = ref(false)

    defineEmits(["expand-subflow"])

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
    .activity {
        min-width: 0;
    }

    .overview.split {
        display: grid;
        grid-template-columns: minmax(0, 1fr) minmax(24rem, 30%);
        align-items: start;

        .definition {
            order: 1;
        }
    }
</style>

<template>
    <template v-if="ready">
        <ExecutionRootTopBar v-model:reviewOpen="reviewOpen" :routeInfo="routeInfo">
            <template #secondary v-if="secondaryAction">
                <component :is="secondaryAction" />
            </template>
        </ExecutionRootTopBar>
        <Tabs
            :key="loadedExecutionKey"
            :routeName="routeName"
            :tabs="tabs"
        />
        <ReviewPanel v-if="executionsStore.execution" v-model:open="reviewOpen" :execution="executionsStore.execution" />
    </template>
    <div v-else class="full-space" v-ks-loading="true">
        {{ executionsStore.execution?.id }}
    </div>
</template>

<script setup lang="ts">
    import {computed, provide, ref} from "vue"
    import {useExecutionsStore} from "../../stores/executions"
    import {useExecutionRoot} from "./composables/useExecutionRoot"
    import {EXECUTION_ARTIFACTS_KEY} from "./composables/useExecutionArtifacts"
    import {useActiveTab} from "../../composables/useActiveTab"
    import useRouteContext from "../../composables/useRouteContext"
    import Tabs from "../../components/Tabs.vue"
    import ExecutionRootTopBar from "./ExecutionRootTopBar.vue"
    import ReviewPanel from "./ReviewPanel.vue"
    import {secondaryActionComponents} from "override/components/executions/executionTabsExtension"

    const executionsStore = useExecutionsStore()
    const reviewOpen = ref(false)

    const {routeInfo, routeName, ready, loadedExecutionKey, tabs, executionArtifacts, setupLifecycle} = useExecutionRoot()
    provide(EXECUTION_ARTIFACTS_KEY, executionArtifacts)
    const activeTab = useActiveTab()
    const secondaryAction = computed(() => activeTab.value ? secondaryActionComponents[activeTab.value] : undefined)

    useRouteContext(routeInfo, false)

    setupLifecycle()
</script>
<style scoped>
    .full-space {
        flex: 1 1 auto;
    }
</style>

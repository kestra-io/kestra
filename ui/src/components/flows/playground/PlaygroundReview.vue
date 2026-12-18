<template>
    <template v-if="flowLoaded">
        <Review v-if="pausedOnApproval" :execution />
        <Resume v-else-if="paused" :execution />
    </template>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import {State} from "@kestra-io/design-system"
    import Review from "../../executions/overview/components/actions/Review.vue"
    import Resume from "../../executions/overview/components/actions/Resume.vue"
    import {findApprovalTaskRun} from "../../../utils/approval"
    import {useExecutionsStore, type Execution} from "../../../stores/executions"

    const props = defineProps<{
        execution: Execution;
    }>()

    const executionsStore = useExecutionsStore()

    // Until the run's own revision is loaded, an Approval task cannot be told from a Pause task.
    const flowLoaded = computed(() => {
        const flow = executionsStore.flow
        return flow !== undefined && flow.id === props.execution.flowId
            && flow.namespace === props.execution.namespace && flow.revision === props.execution.flowRevision
    })

    const paused = computed(() => State.isPaused(props.execution.state.current))
    const pausedOnApproval = computed(() => findApprovalTaskRun(props.execution, executionsStore.flow, "PAUSED") !== undefined)
</script>

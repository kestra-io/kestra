<template>
    <template v-if="flowLoaded">
        <template v-if="approval">
            <NavBarAction v-if="enabled" :icon="ClipboardCheckOutline" data-test="playground-review" @click="openReview">
                {{ $t("approval.review") }}
            </NavBarAction>
            <ReviewDialog
                v-if="opened"
                v-model="dialogOpen"
                :execution
                :taskRun="opened.taskRun"
                :task="opened.task"
                @closed="opened = undefined"
            />
        </template>
        <Resume v-else-if="paused" :execution />
    </template>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {State} from "@kestra-io/design-system"
    import ClipboardCheckOutline from "vue-material-design-icons/ClipboardCheckOutline.vue"
    import NavBarAction from "../../layout/NavBarAction.vue"
    import ReviewDialog from "../../executions/ReviewDialog.vue"
    import Resume from "../../executions/overview/components/actions/Resume.vue"
    import {useApprovalReviewer} from "../../../composables/useApprovalReviewer"
    import type {ApprovalTask, ApprovalTaskRun} from "../../../utils/approval"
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
    const {approval, enabled} = useApprovalReviewer(() => props.execution)

    const dialogOpen = ref(false)
    const opened = ref<{taskRun: ApprovalTaskRun; task: ApprovalTask}>()

    function openReview() {
        opened.value = approval.value
        dialogOpen.value = true
    }
</script>

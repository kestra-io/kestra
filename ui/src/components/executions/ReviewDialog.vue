<template>
    <KsDialog
        v-model="visible"
        destroyOnClose
        appendToBody
        scrollable
        :dirty="form?.isDirty"
        data-test="review-dialog"
    >
        <template #header>
            <i18n-t keypath="approval.title" tag="span" scope="global">
                <template #task><code>{{ taskRun.taskId }}</code></template>
                <template #id><code>{{ execution.id }}</code></template>
            </i18n-t>
        </template>

        <ReviewForm ref="form" hideDecisions :execution :taskRun :task @reviewed="onReviewed" />

        <template #footer>
            <ReviewDecisions :task :submitting="form?.submitting" :names="form?.decisionNames" @decide="form?.submit($event)" />
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import {useTemplateRef} from "vue"
    import ReviewDecisions from "./ReviewDecisions.vue"
    import ReviewForm from "./ReviewForm.vue"
    import type {ApprovalTask, ApprovalTaskRun} from "../../utils/approval"
    import type {Execution, ReviewDecision} from "../../stores/executions"

    defineProps<{
        execution: Execution;
        taskRun: ApprovalTaskRun;
        task: ApprovalTask;
    } & /* @vue-ignore */ {onClosed?: () => void}>()

    const emit = defineEmits<{reviewed: [decision: ReviewDecision]}>()

    const visible = defineModel<boolean>({default: false})

    const form = useTemplateRef("form")

    function onReviewed(decision: ReviewDecision) {
        visible.value = false
        emit("reviewed", decision)
    }
</script>

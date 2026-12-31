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

        <ReviewForm ref="form" hideDecisions :execution :taskRun :task @reviewed="onReviewed" @failed="onFailed">
            <template #default="{due}">
                <KsText v-if="due" class="deadline" type="secondary" size="small" data-test="review-deadline">
                    {{ $t("approval.deadline") }} <KsDateAgo :date="due" />
                </KsText>
                <component :is="approvalRequestComponent" v-if="approvalRequestComponent" :execution />
            </template>
        </ReviewForm>

        <template #footer>
            <ReviewDecisions :task :submitting="form?.submitting" :names="form?.decisionNames" @decide="form?.submit($event)" />
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import {useTemplateRef} from "vue"
    import ReviewDecisions from "./ReviewDecisions.vue"
    import ReviewForm from "./ReviewForm.vue"
    import {approvalRequestComponent} from "override/components/executions/overview/OverviewExtensions"
    import type {ApprovalTask, ApprovalTaskRun} from "../../utils/approval"
    import type {Execution, ReviewDecision} from "../../stores/executions"
    import type {KestraHttpError} from "../../utils/kestraHttp"

    defineProps<{
        execution: Execution;
        taskRun: ApprovalTaskRun;
        task: ApprovalTask;
    } & /* @vue-ignore */ {onClosed?: () => void}>()

    const emit = defineEmits<{reviewed: [decision: ReviewDecision]; refused: []}>()

    const visible = defineModel<boolean>({default: false})

    const form = useTemplateRef("form")

    function onReviewed(decision: ReviewDecision) {
        visible.value = false
        emit("reviewed", decision)
    }

    // Only a 409 says the request no longer waits for a decision: after any other failure, what was typed can be sent again.
    function onFailed(error: unknown) {
        if ((error as KestraHttpError).status !== 409) return
        visible.value = false
        emit("refused")
    }
</script>

<style scoped>
    .deadline {
        align-self: flex-start;
    }
</style>

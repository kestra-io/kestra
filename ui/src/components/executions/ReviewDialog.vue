<template>
    <KsDialog
        v-model="visible"
        destroyOnClose
        appendToBody
        scrollable
        :dirty="isDirty"
        data-test="review-dialog"
    >
        <template #header>
            <i18n-t keypath="approval.title" tag="span" scope="global">
                <template #task><code>{{ taskRun.taskId }}</code></template>
                <template #id><code>{{ execution.id }}</code></template>
            </i18n-t>
        </template>

        <KsText v-if="title" tag="p" data-test="review-title">{{ title }}</KsText>
        <KsForm :model="inputs" labelPosition="top" ref="form" @submit.prevent="false">
            <InputsForm
                v-if="inputsList.length > 0"
                :initialInputs="inputsList"
                v-model="inputs"
                :submitAttempted="submitAttempted"
                @validation="validateInputs"
                @ready="baseline = snapshot()"
            />
            <KsFormItem data-test="review-dialog-approval-comment-field" :label="$t('approval.comment')">
                <KsInput v-model="comment" type="textarea" :rows="3" data-test="review-comment" />
                <KsText size="small" type="info" data-test="review-comment-hint">
                    {{ $t(commentHintKey) }}
                </KsText>
            </KsFormItem>
        </KsForm>

        <template #footer>
            <KsButton :loading="submitting" @click="submit('DENY')" data-test="review-deny">
                {{ decisionLabel(task.decisions?.deny) ?? $t("approval.deny") }}
            </KsButton>
            <KsButton type="primary" :loading="submitting" @click="submit('APPROVE')" data-test="review-approve">
                {{ decisionLabel(task.decisions?.approve) ?? $t("approval.approve") }}
            </KsButton>
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRouter, type RouteLocationRaw} from "vue-router"
    import InputsForm from "../inputs/InputsForm.vue"
    import {inputsToFormData} from "../../utils/submitTask"
    import {decisionLabel, type ApprovalTask, type ApprovalTaskRun} from "../../utils/approval"
    import {useExecutionsStore, type Execution, type ReviewDecision, type ValidationEventPayload} from "../../stores/executions"
    import {REVIEW_COMMENT_PART, useApprovalReview} from "../../composables/useApprovalReview"
    import {useToast} from "../../utils/toast"
    import type {FormInstance} from "@kestra-io/design-system"

    const props = defineProps<{
        execution: Execution;
        taskRun: ApprovalTaskRun;
        task: ApprovalTask;
        afterReview?: {label: string; to: RouteLocationRaw};
    } & /* @vue-ignore */ {onClosed?: () => void}>()

    const emit = defineEmits<{reviewed: [decision: ReviewDecision]}>()

    const visible = defineModel<boolean>({default: false})

    const REVIEW_COMMENT_PLACEHOLDER = "-"

    const {t} = useI18n()
    const executionsStore = useExecutionsStore()
    const toast = useToast()
    const router = useRouter()

    const form = ref<FormInstance | null>(null)
    const inputs = ref<Record<string, unknown>>({})
    const submitAttempted = ref(false)

    const inputsList = computed(() => props.task.inputs ?? [])

    const {comment, submitting, title, commentHintKey, loadOutputs, isCommentMissing, send} = useApprovalReview(
        () => ({executionId: props.execution.id, taskRunId: props.taskRun.id, task: props.task}),
    )

    const baseline = ref("")
    const snapshot = () => JSON.stringify(inputs.value)
    const isDirty = computed(() => snapshot() !== baseline.value || comment.value !== "")

    watch(visible, (open) => {
        if (open) {
            inputs.value = {}
            comment.value = ""
            baseline.value = snapshot()
            loadOutputs()
        }
    }, {immediate: true})

    // This check only validates the inputs, the comment is checked on submit: a placeholder keeps commentRequired from refusing it.
    function validateInputs({formData = new FormData(), callback}: ValidationEventPayload) {
        formData.set(REVIEW_COMMENT_PART, REVIEW_COMMENT_PLACEHOLDER)
        executionsStore.validateReview({id: props.execution.id, taskRunId: props.taskRun.id, decision: "APPROVE", formData}).then(callback)
    }

    function submit(decision: ReviewDecision) {
        submitAttempted.value = true
        if (isCommentMissing(decision)) {
            return
        }

        form.value?.validate(async (valid: boolean) => {
            if (!valid || !await send(decision, inputsToFormData(inputsList.value, inputs.value) ?? undefined)) {
                return
            }
            visible.value = false
            emit("reviewed", decision)
            const afterReview = props.afterReview
            toast.success(t("approval.review done"), undefined, afterReview && {action: {label: afterReview.label, onClick: () => router.push(afterReview.to)}})
        })
    }
</script>

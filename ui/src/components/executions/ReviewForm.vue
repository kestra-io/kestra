<template>
    <div class="review-form">
        <div class="fields">
            <KsText v-if="title && !hideTitle" tag="p" size="large" class="title" data-test="review-title">{{ title }}</KsText>
            <slot :due :outputs />
            <KsForm v-if="!readonly" :model="inputs" labelPosition="top" ref="form" @submit.prevent="false">
                <InputsForm
                    v-if="inputsList.length > 0"
                    :initialInputs="inputsList"
                    v-model="inputs"
                    :submitAttempted="submitAttempted"
                    @validation="validateInputs"
                    @ready="baseline = snapshot()"
                />
                <KsFormItem ref="commentField" :validateStatus="commentMissing ? 'error' : undefined" data-test="review-comment-field" :label="$t('approval.comment')">
                    <KsInput v-model="comment" type="textarea" :rows="3" data-test="review-comment" />
                    <KsText size="small" :type="commentMissing ? 'danger' : 'info'" data-test="review-comment-hint">
                        {{ $t(commentHintKey) }}
                    </KsText>
                </KsFormItem>
            </KsForm>
        </div>

        <div v-if="!readonly && !hideDecisions" class="decisions">
            <ReviewDecisions :task :submitting :names="decisionNames" @decide="submit" />
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed, onMounted, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRouter, type RouteLocationRaw} from "vue-router"
    import ReviewDecisions from "./ReviewDecisions.vue"
    import InputsForm from "../inputs/InputsForm.vue"
    import {inputsToFormData} from "../../utils/submitTask"
    import type {ApprovalTask, ApprovalTaskRun} from "../../utils/approval"
    import {useExecutionsStore, type Execution, type ReviewDecision, type ValidationEventPayload} from "../../stores/executions"
    import {REVIEW_COMMENT_PART, useApprovalReview} from "../../composables/useApprovalReview"
    import {useToast} from "../../utils/toast"
    import type {FormInstance} from "@kestra-io/design-system"

    const props = defineProps<{
        execution: Execution;
        taskRun: ApprovalTaskRun;
        task: ApprovalTask;
        afterReview?: {label: string; to: RouteLocationRaw};
        readonly?: boolean;
        hideDecisions?: boolean;
        hideTitle?: boolean;
    }>()

    const emit = defineEmits<{reviewed: [decision: ReviewDecision]; failed: []}>()

    const REVIEW_COMMENT_PLACEHOLDER = "-"

    const {t} = useI18n()
    const executionsStore = useExecutionsStore()
    const toast = useToast()
    const router = useRouter()

    const form = ref<FormInstance | null>(null)
    const commentField = ref<{$el?: HTMLElement} | null>(null)
    const commentMissing = ref(false)
    const inputs = ref<Record<string, unknown>>({})
    const submitAttempted = ref(false)

    const inputsList = computed(() => props.task.inputs ?? [])

    const {comment, submitting, title, due, outputs, decisionNames, commentHintKey, loadOutputs, lacksComment, send} = useApprovalReview(
        () => ({executionId: props.execution.id, taskRunId: props.taskRun.id, task: props.task}),
    )

    const snapshot = () => JSON.stringify(inputs.value)
    const baseline = ref(snapshot())
    const isDirty = computed(() => snapshot() !== baseline.value || comment.value !== "")

    onMounted(loadOutputs)

    watch(comment, () => {
        commentMissing.value = false
    })

    // This check only validates the inputs, the comment is checked on submit: a placeholder keeps commentRequired from refusing it.
    function validateInputs({formData = new FormData(), callback}: ValidationEventPayload) {
        formData.set(REVIEW_COMMENT_PART, REVIEW_COMMENT_PLACEHOLDER)
        executionsStore.validateReview({id: props.execution.id, taskRunId: props.taskRun.id, decision: "APPROVE", formData}).then(callback)
    }

    function submit(decision: ReviewDecision) {
        submitAttempted.value = true
        if (lacksComment(decision)) {
            commentMissing.value = true
            commentField.value?.$el?.scrollIntoView({block: "nearest"})
            return
        }

        form.value?.validate(async (valid: boolean) => {
            if (!valid) return
            const sent = await send(decision, inputsToFormData(inputsList.value, inputs.value) ?? undefined).catch((e: unknown) => {
                emit("failed")
                throw e
            })
            if (!sent) return
            emit("reviewed", decision)
            const afterReview = props.afterReview
            toast.success(t("approval.review done"), undefined, afterReview && {action: {label: afterReview.label, onClick: () => router.push(afterReview.to)}})
        })
    }

    defineExpose({isDirty, submitting, decisionNames, submit})
</script>

<style scoped>
    .review-form {
        display: flex;
        flex-direction: column;
        min-height: 0;
        --ks-form-item-label-font-weight: var(--ks-font-weight-semibold);
    }

    .fields {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
        min-height: 0;
        overflow-y: auto;
    }

    .title {
        align-self: flex-start;
        font-weight: var(--ks-font-weight-semibold);
    }

    .decisions {
        display: flex;
        flex: none;
        justify-content: flex-end;
        gap: var(--ks-spacing-2);
        padding-top: var(--ks-spacing-4);
        --ks-button-adjacent-margin: 0;
    }

    @media (max-width: 767px) {
        .decisions > * {
            flex: 1;
        }
    }
</style>

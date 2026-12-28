import {computed, ref} from "vue"
import {useI18n} from "vue-i18n"
import {isCommentRequired, type ApprovalTask} from "../utils/approval"
import {useExecutionsStore, type ReviewDecision} from "../stores/executions"
import {loadTaskRunOutputs} from "./useTaskRunOutputs"
import {handledIf} from "../utils/kestraHttp"
import {useToast} from "../utils/toast"

export const REVIEW_COMMENT_PART = "kestra_review_comment"

const COMMENT_HINT_KEYS: Record<string, string> = {
    ALWAYS: "approval.comment hint.always",
    ON_APPROVE: "approval.comment hint.on approve",
    ON_DENY: "approval.comment hint.on deny",
}

/** The comment and the sending of a review, shared by the dialog and by a screen that decides in place. */
export function useApprovalReview(target: () => {executionId: string; taskRunId: string; task: ApprovalTask}) {
    const {t} = useI18n()
    const executionsStore = useExecutionsStore()
    const toast = useToast()

    const comment = ref("")
    const submitting = ref(false)

    // The task properties can be expressions, so the rendered values are read from the paused task run's outputs.
    const renderedCommentRequired = ref<string>()
    const title = ref<string>()
    const due = ref<string>()
    const outputs = ref<Record<string, unknown>>({})
    const commentRequired = computed(() => renderedCommentRequired.value ?? target().task.commentRequired)
    const decisionNames = computed(() => {
        const {approve, deny} = (outputs.value.decisionNames ?? {}) as Record<string, unknown>
        return {
            approve: typeof approve === "string" ? approve : undefined,
            deny: typeof deny === "string" ? deny : undefined,
        }
    })
    const isCommentOptional = computed(() => !((commentRequired.value ?? "") in COMMENT_HINT_KEYS))
    const commentHintKey = computed(() => COMMENT_HINT_KEYS[commentRequired.value ?? ""] ?? "approval.comment hint.optional")

    async function loadOutputs() {
        renderedCommentRequired.value = undefined
        title.value = undefined
        due.value = undefined
        outputs.value = {}
        const {executionId, taskRunId} = target()
        const loaded = await loadTaskRunOutputs(executionId, taskRunId).catch((e: unknown): Record<string, unknown> => {
            if (!handledIf(e, [403])) throw e
            return {}
        })
        outputs.value = loaded
        if (typeof loaded.commentRequired === "string") {
            renderedCommentRequired.value = loaded.commentRequired
        }
        if (typeof loaded.title === "string") {
            title.value = loaded.title
        }
        if (typeof loaded.due === "string") {
            due.value = loaded.due
        }
    }

    const lacksComment = (decision: ReviewDecision) => isCommentRequired(commentRequired.value, decision) && comment.value.trim() === ""

    /** @return whether the review was recorded */
    async function send(decision: ReviewDecision, formData = new FormData()) {
        const trimmedComment = comment.value.trim()
        if (trimmedComment !== "") {
            formData.append(REVIEW_COMMENT_PART, trimmedComment)
        }

        submitting.value = true
        try {
            const {executionId, taskRunId} = target()
            const options = {id: executionId, taskRunId, decision, formData}
            const validation = await executionsStore.validateReview(options)
            const errors = validation.inputs?.flatMap(input => input.errors?.map(error => error.message) ?? []) ?? []
            if (errors.length > 0) {
                toast.error(t("approval.inputs invalid", {errors: errors.join(" ")}))
                return false
            }
            await executionsStore.review(options)
            return true
        } finally {
            submitting.value = false
        }
    }

    return {comment, submitting, title, due, outputs, decisionNames, commentHintKey, isCommentOptional, loadOutputs, lacksComment, send}
}

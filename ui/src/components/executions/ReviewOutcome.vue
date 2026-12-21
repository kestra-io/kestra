<template>
    <div v-ks-loading="loading">
        <KsText v-if="title" tag="p" size="large" class="title" data-test="reviewed-title">{{ title }}</KsText>
        <KsAlert v-if="!loading && !decisionKey" type="info" :closable="false" showIcon data-test="reviewed-explanation">
            {{ $t("approval.reviewed.explanation") }}
        </KsAlert>

        <ApprovalDecisionCard
            v-if="decisionKey"
            :outcome
            :title="$t('approval.reviewed.decision')"
            :reason="$t(decisionKey)"
            :note="comment"
            :inputs="reviewInputs"
            :by
            :byText="by && $t(closed ? 'approval.reviewed.cancelled by' : 'approval.reviewed.by', {name: by})"
            :at="on"
        />
    </div>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {vKsLoading} from "@kestra-io/design-system"
    import {loadTaskRunOutputs} from "../../composables/useTaskRunOutputs"
    import {handledIf} from "../../utils/kestraHttp"
    import type {ApprovalTaskRun} from "../../utils/approval"
    import type {Execution} from "../../stores/executions"
    import ApprovalDecisionCard, {type DecisionOutcome} from "./ApprovalDecisionCard.vue"

    const props = defineProps<{
        execution: Execution;
        taskRun: ApprovalTaskRun;
    }>()

    const DECISION_KEYS: Record<string, string> = {
        APPROVED: "approval.reviewed.decisions.approved",
        DENIED: "approval.reviewed.decisions.denied",
        EXPIRED: "approval.reviewed.decisions.expired",
    }

    const CLOSED_KEYS: Record<string, string> = {
        CANCELLED: "approval.reviewed.decisions.cancelled",
        KILLED: "approval.reviewed.decisions.killed",
    }

    const loading = ref(false)
    const outputs = ref<Record<string, unknown>>({})

    const taskRunState = computed(() => props.execution.taskRunList?.find(taskRun => taskRun.id === props.taskRun.id)?.state?.current)
    const closed = computed(() => !DECISION_KEYS[String(outputs.value.decision)] && !!CLOSED_KEYS[String(taskRunState.value)])
    const decisionKey = computed(() => DECISION_KEYS[String(outputs.value.decision)] ?? CLOSED_KEYS[String(taskRunState.value)])
    const title = computed(() => typeof outputs.value.title === "string" ? outputs.value.title : undefined)
    const by = computed(() => typeof outputs.value.by === "string" ? outputs.value.by : undefined)
    const outcome = computed(() => (closed.value ? taskRunState.value : outputs.value.decision) as DecisionOutcome)
    const on = computed(() => typeof outputs.value.on === "string" ? outputs.value.on : undefined)
    const comment = computed(() => typeof outputs.value.comment === "string" ? outputs.value.comment : undefined)
    const reviewInputs = computed(() => {
        const value = outputs.value.inputs
        return value && typeof value === "object" && Object.keys(value).length > 0 ? value : undefined
    })

    // The outputs can be written after the state the decision leads to, so they are read again as that state changes.
    watch(taskRunState, async () => {
        loading.value = true
        try {
            outputs.value = await loadTaskRunOutputs(props.execution.id, props.taskRun.id).catch((e: unknown) => {
                if (handledIf(e, [403])) return {}
                throw e
            })
        } finally {
            loading.value = false
        }
    }, {immediate: true})
</script>

<style scoped>
    .title {
        margin-bottom: var(--ks-spacing-4);
        font-weight: var(--ks-font-weight-semibold);
    }
</style>

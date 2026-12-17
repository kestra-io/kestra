<template>
    <div v-ks-loading="loading">
        <KsText v-if="title" tag="p" size="large" class="title" data-test="reviewed-title">{{ title }}</KsText>
        <KsAlert v-if="!loading && !decisionKey" type="info" :closable="false" showIcon data-test="reviewed-explanation">
            {{ $t("approval.reviewed.explanation") }}
        </KsAlert>

        <KsDescriptions v-if="decisionKey" :column="1" border>
            <KsDescriptionsItem :label="$t('approval.reviewed.decision')">
                <span data-test="reviewed-decision">{{ $t(decisionKey) }}</span>
            </KsDescriptionsItem>
            <KsDescriptionsItem v-if="by" :label="closed ? $t('approval.reviewed.cancelled by') : $t('approval.reviewed.by')">
                <span data-test="reviewed-by">{{ by }}</span>
            </KsDescriptionsItem>
            <KsDescriptionsItem v-if="on" :label="closed ? $t('approval.reviewed.cancelled on') : $t('approval.reviewed.on')">
                <span data-test="reviewed-on">{{ on }}</span>
            </KsDescriptionsItem>
            <KsDescriptionsItem v-if="comment" :label="$t('approval.comment')">
                <span data-test="reviewed-comment">{{ comment }}</span>
            </KsDescriptionsItem>
            <KsDescriptionsItem v-if="reviewInputs" :label="$t('inputs')">
                <KsJsonTree :value="reviewInputs" defaultExpanded data-test="reviewed-inputs" />
            </KsDescriptionsItem>
        </KsDescriptions>
    </div>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {dateUtils, vKsLoading} from "@kestra-io/design-system"
    import {loadTaskRunOutputs} from "../../composables/useTaskRunOutputs"
    import {handledIf} from "../../utils/kestraHttp"
    import type {ApprovalTaskRun} from "../../utils/approval"
    import type {Execution} from "../../stores/executions"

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
    const on = computed(() => typeof outputs.value.on === "string" ? dateUtils.dateFilter(outputs.value.on) : undefined)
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

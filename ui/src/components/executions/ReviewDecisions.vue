<template>
    <KsButton :loading="submitting" data-test="review-deny" @click="emit('decide', 'DENY')">
        {{ names?.deny ?? decisionLabel(task.decisions?.deny) ?? $t("approval.deny") }}
    </KsButton>
    <KsButton type="primary" :loading="submitting" data-test="review-approve" @click="emit('decide', 'APPROVE')">
        {{ names?.approve ?? decisionLabel(task.decisions?.approve) ?? $t("approval.approve") }}
    </KsButton>
</template>

<script setup lang="ts">
    import {decisionLabel, type ApprovalTask} from "../../utils/approval"
    import type {ReviewDecision} from "../../stores/executions"

    defineProps<{
        task: ApprovalTask;
        submitting?: boolean;
        names?: {approve?: string; deny?: string};
    }>()

    const emit = defineEmits<{decide: [decision: ReviewDecision]}>()
</script>

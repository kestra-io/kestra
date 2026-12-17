<template>
    <KsButton
        v-if="link"
        class="link"
        type="primary"
        link
        tag="router-link"
        :to="link.to"
        data-test="review-approval-link"
    >
        {{ link.label }}
    </KsButton>
    <KsDescriptions v-if="assignees.length > 0 || due" :column="1">
        <KsDescriptionsItem v-if="assignees.length > 0" :label="$t('approval.assignees')">
            <span data-test="review-assignees">{{ assignees.join(", ") }}</span>
        </KsDescriptionsItem>
        <KsDescriptionsItem v-if="due" :label="$t('approval.deadline')">
            <KsDateAgo :date="due" />
        </KsDescriptionsItem>
    </KsDescriptions>
</template>

<script setup lang="ts">
    import {useApprovalLink} from "override/components/executions/overview/OverviewExtensions"

    const props = defineProps<{
        execution: {id: string; namespace?: string};
        taskRun: {id: string};
        assignees: string[];
        due?: string;
    }>()

    const link = useApprovalLink(() => props.execution, () => props.taskRun)
</script>

<style scoped>
    .link {
        align-self: flex-start;
        padding: 0;
    }
</style>

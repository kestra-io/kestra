<template>
    <KsTooltip :placement="props.tooltipPlacement" :showAfter="props.tooltipShowAfter">
        <template #content>
            <span class="badge-tooltip">{{ props.tooltip ?? props.label }}</span>
        </template>
        <KsTag type="primary" size="small" round class="badge" :label="props.label" />
    </KsTooltip>
</template>

<script setup lang="ts">
    import type {KsTooltipProps} from "@kestra-io/design-system"

    interface Props {
        label: string;
        tooltip?: string;
        tooltipPlacement?: KsTooltipProps["placement"];
        tooltipShowAfter?: KsTooltipProps["showAfter"];
    }
    const props = defineProps<Props>()
</script>

<style scoped>
.badge {
    margin-left: var(--ks-spacing-2);
}

.badge-tooltip {
    display: block;
    max-width: 40ch;
}
</style>

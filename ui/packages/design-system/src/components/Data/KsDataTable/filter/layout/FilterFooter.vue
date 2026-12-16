<template>
    <div class="panel-footer">
        <div class="selection-display">
            <small
                v-if="footerText && timeRangeMode !== 'custom'"
            >
                {{ footerText }}
            </small>
        </div>

        <div class="action-buttons">
            <KsButton
                data-test="filter-footer-emits"
                :tooltip="$t('filter.reset_tooltip')"
                tooltipPlacement="top"
                size="small"
                :icon="Restore"
                @click="emits('reset')"
            />
        </div>
    </div>
</template>

<script setup lang="ts">
    import {Restore} from "../utils/icons"

    defineProps<{
        footerText: string;
        timeRangeMode: "predefined" | "custom";
    }>()

    const emits = defineEmits<{
        reset: [];
    }>()
</script>

<style scoped>
.panel-footer {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 1rem;
    bottom: 0;
    flex-shrink: 0;
    position: sticky;
    z-index: 1;
    border-top: 1px solid var(--ks-border-default);

    & .selection-display {
        font-size: var(--ks-font-size-xs);
        white-space: nowrap;
        overflow: hidden;
        text-overflow: ellipsis;
        margin-right: 0.875rem;
        color: var(--ks-text-dim);
    }

    & .action-buttons {
        display: flex;
        gap: 0.5rem;

        & :deep(.kel-button) {
            margin: 0;
        }
    }
}
</style>
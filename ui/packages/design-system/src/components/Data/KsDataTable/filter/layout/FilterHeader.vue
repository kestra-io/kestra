<template>
    <div class="filter-header">
        <div class="filter-title">
            <label class="filter-label">{{ label }}</label>
            <small v-if="description" class="filter-description">{{ description }}</small>
        </div>
        <div class="filter-header-trailing">
            <slot name="trailing" />
            <KsButton
                data-test="filter-header-emits"
                link
                size="small"
                :aria-label="$t('filter.close')"
                :icon="Close"
                @click="emits('close')"
            />
        </div>
    </div>
</template>

<script setup lang="ts">
    import {Close} from "../utils/icons"

    defineProps<{
        label: string;
        description?: string;
    }>()

    const emits = defineEmits<{close: []}>()
</script>

<style scoped>
.filter-header {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    padding: 1rem 1rem 0 1rem;
    gap: var(--ks-spacing-2);

    & .filter-title {
        min-width: 0;
        display: flex;
        flex-direction: column;
    }

    & .filter-label {
        font-size: var(--ks-font-size-base);
        margin: 0;
        font-weight: 600;
        color: var(--ks-text-primary);
    }

    & .filter-description {
        margin-top: 0.25rem;
        color: var(--ks-text-secondary);
        font-size: var(--ks-font-size-xs);
        line-height: 1.2;
    }

    & .filter-header-trailing {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-1);
        flex-shrink: 0;
    }

    & :deep(.close-icon) {
        font-size: var(--ks-font-size-base);
        padding-right: 0;
        cursor: pointer;
        color: var(--ks-text-dim);

        &:hover {
            color: var(--ks-text-link);
        }
    }
}
</style>

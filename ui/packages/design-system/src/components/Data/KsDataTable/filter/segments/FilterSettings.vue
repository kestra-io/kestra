<template>
    <div class="settings-panel">
        <div class="header">
            <h6>{{ $t("filter.options") }}</h6>
            <KsButton data-test="filter-settings-filter-close" link :aria-label="$t('filter.close')" :icon="Close" size="small" class="close-icon" @click="$emit('close')" />
        </div>

        <div class="list">
            <div v-if="chartShown" class="row">
                <span class="label">{{ $t("filter.show chart") }}</span>
                <KsSwitch data-test="filter-settings-local-chart-visible-switch" v-model="localChartVisible" />
            </div>
            <div class="row">
                <KsTooltip :content="refreshTooltip" placement="top">
                    <span class="label">{{ $t("filter.auto refresh") }}</span>
                </KsTooltip>
                <KsSwitch data-test="filter-settings-periodic-refresh-enabled-switch" v-model="periodicRefreshEnabled" />
            </div>

            <slot name="extra-options" />
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed, inject, ref, watch} from "vue"
    import {Close} from "../utils/icons"
    import {usePeriodicRefresh} from "../composables/usePeriodicRefresh"
    import {FILTER_CONTEXT_INJECTION_KEY} from "../utils/filterInjectionKeys"

    defineEmits<{close: []}>()

    const filter = inject(FILTER_CONTEXT_INJECTION_KEY)!

    const {isEnabled: periodicRefreshEnabled, tooltip: refreshTooltip} = usePeriodicRefresh()

    const chartShown = computed(() => filter.tableOptions.value?.chart?.shown !== false)
    const localChartVisible = ref(filter.chartVisible.value)

    watch(() => filter.chartVisible.value, (value) => {
        localChartVisible.value = value ?? true
    })

    watch(localChartVisible, (value) => {
        filter.updateChart(value)
    })
</script>

<style scoped>
.settings-panel {
    display: flex;
    flex-direction: column;
    border-radius: var(--ks-radius-lg);

    & .header {
        display: flex;
        justify-content: space-between;
        align-items: center;
        padding: var(--ks-spacing-3) var(--ks-spacing-4) var(--ks-spacing-2);
        background-color: var(--ks-bg-active);
        border-bottom: 1px solid var(--ks-border-default);

        & h6 {
            margin: 0;
            font-size: var(--ks-font-size-sm);
            font-weight: 700;
        }

        & :deep(.close-icon) {
            color: var(--ks-text-dim);

            &:hover {
                color: var(--ks-text-link);
            }
        }
    }

    & .list {
        display: flex;
        flex-direction: column;
    }

    /* Vue scopes a nested :slotted() rule that has children of its own as a plain one, so it stays flat. */
    & .row {
        display: flex;
        justify-content: space-between;
        align-items: center;
        gap: var(--ks-spacing-3);
        padding: var(--ks-spacing-2) var(--ks-spacing-4);
        border-bottom: 1px solid var(--ks-border-default);

        &:last-child {
            border-bottom: none;
        }
    }

    & :slotted(.row) {
        display: flex;
        justify-content: space-between;
        align-items: center;
        gap: var(--ks-spacing-3);
        padding: var(--ks-spacing-2) var(--ks-spacing-4);
        border-bottom: 1px solid var(--ks-border-default);
    }

    & :slotted(.row):last-child {
        border-bottom: none;
    }

    & .row .label,
    & :slotted(.row) .label {
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-primary);
    }
}
</style>

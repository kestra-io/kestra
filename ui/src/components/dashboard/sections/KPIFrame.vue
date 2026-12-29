<template>
    <section class="kpi">
        <span class="title">{{ getChartTitle(chart) }}</span>
        <slot name="value">
            <div class="pending" aria-hidden="true" />
        </slot>
        <div v-if="chart.chartOptions?.numberType === 'PERCENTAGE' || $slots.progress" class="progress-space">
            <slot name="progress" />
        </div>
        <span v-if="chart.chartOptions?.description" class="description">{{ chart.chartOptions.description }}</span>
    </section>
</template>

<script setup lang="ts">
    import {type Chart, getChartTitle} from "../composables/useDashboards"

    defineProps<{chart: Chart}>()
</script>

<style scoped>
    .kpi {
        display: flex;
        flex-direction: column;
        align-items: flex-start;
        height: 100%;
        text-align: left;

        .title {
            padding-bottom: var(--ks-spacing-2);
            font-size: var(--ks-font-size-xs);
            font-weight: var(--ks-font-weight-regular);
        }

        .pending {
            height: 1lh;
            width: 4ch;
            font-size: var(--ks-font-size-2xl);
            background: linear-gradient(var(--ks-bg-base) 0 0) left center / 100% 60% no-repeat;
        }

        .progress-space {
            width: 100%;
            min-height: 6px;
            margin-top: var(--ks-spacing-3);
        }

        .description {
            font-size: var(--ks-font-size-xs);
            font-weight: var(--ks-font-weight-regular);
            color: var(--ks-text-secondary);
        }
    }
</style>

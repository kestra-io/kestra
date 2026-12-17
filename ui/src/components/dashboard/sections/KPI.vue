<template>
    <KPIFrame v-if="loading || data" :chart>
        <template v-if="data" #value>
            <p class="value">
                {{ getPropertyValue(data, "value") }}<span v-if="percentageShown" class="percent">%</span>
            </p>
        </template>
        <template v-if="data && percentageShown && progressValue > 0" #progress>
            <KsProgress
                class="progress"
                :percentage="progressValue"
                :strokeWidth="6"
                :radius="60"
                :color="progressColor"
                :showText="false"
            />
        </template>
    </KPIFrame>

    <KsNoData v-else />
</template>

<script setup lang="ts">
    import {computed, watch} from "vue"
    import {useRoute} from "vue-router"

    import KPIFrame from "./KPIFrame.vue"
    import {KsProgress} from "@kestra-io/design-system"
    import {QueryFilter} from "@kestra-io/kestra-sdk"

    import {Chart, getPropertyValue, useChartGenerator} from "../composables/useDashboards"
    import {getConsistentHEXColor} from "../composables/charts"
    import {useTheme} from "../../../composables/useTheme"

    const props = withDefaults(defineProps<{
        dashboardId?: string;
        chart: Chart;
        filters?: QueryFilter[];
        showDefault?: boolean;
    }>(), {
        dashboardId: undefined,
        filters: () => [],
        showDefault: false,
    })

    const route = useRoute()
    const theme = useTheme()

    const {percentageShown, data, loading, generate} = useChartGenerator(props.dashboardId, props)

    const progressValue = computed(() => {
        const value = Number(getPropertyValue(data.value, "value"))
        return Number.isFinite(value) ? Math.min(100, Math.max(0, value)) : 0
    })

    const progressColor = computed(() => {
        const state = (props.chart.data?.numerator as {values?: string[]}[] | undefined)?.[0]?.values?.[0]
        return state ? getConsistentHEXColor(theme.value, state) : undefined
    })

    function refresh() {
        return generate()
    }

    defineExpose({refresh})

    watch(() => route.fullPath, refresh)
</script>

<style scoped>
    .value {
        margin: 0;
        font-size: var(--ks-font-size-2xl);
        font-weight: var(--ks-font-weight-semibold);
    }

    .percent {
        font-size: var(--ks-font-size-md);
        font-weight: var(--ks-font-weight-bold);
        color: var(--ks-text-muted);
    }

    .progress {
        width: 100%;
        --ks-progress-track-color: var(--ks-bg-base);
    }
</style>

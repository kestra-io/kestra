<template>
    <div class="timeline-toolbar">
        <div class="primary-controls">
            <TimelineScrubber
                class="range-scrubber"
                :domainStartMs="domainStartMs"
                :domainEndMs="domainEndMs"
                :rangeStartMs="rangeStartMs"
                :rangeEndMs="rangeEndMs"
                :density="density"
                :densityGranularityMs="densityGranularityMs"
                :widthPx="scrubberWidthPx"
                @change="onScrubberChange"
            />
        </div>

        <KsText v-if="densityIgnoredFilters.length > 0" size="small" class="density-note" data-test="timeline-density-ignored">
            {{ $t("executionsTimeline.scrubber.ignoredFilters", {filters: densityIgnoredFilters.join(", ")}) }}
        </KsText>
        <KsText v-if="densityLoadFailed" size="small" class="density-note" data-test="timeline-density-error">
            {{ $t("executionsTimeline.scrubber.loadError") }}
        </KsText>

        <div class="secondary-controls">
            <span class="range-readout" data-test="timeline-range-readout">
                <CalendarRange />
                <KsText size="small">{{ readout() }}</KsText>
            </span>

            <div class="zoom-controls">
                <KsIconButton data-test="timeline-toolbar-pan" :tooltip="$t('executionsTimeline.toolbar.panBack')" placement="top" @click="emit('pan', -0.5)">
                    <ChevronLeft />
                </KsIconButton>
                <KsIconButton data-test="timeline-toolbar-zoom" :tooltip="$t('executionsTimeline.toolbar.zoomOut')" placement="top" @click="emit('zoom', 2)">
                    <MagnifyMinusOutline />
                </KsIconButton>
                <KsIconButton data-test="timeline-toolbar-zoom-in" :tooltip="$t('executionsTimeline.toolbar.zoomIn')" placement="top" @click="emit('zoom', 0.5)">
                    <MagnifyPlusOutline />
                </KsIconButton>
                <KsIconButton data-test="timeline-toolbar-pan-forward" :tooltip="$t('executionsTimeline.toolbar.panForward')" placement="top" @click="emit('pan', 0.5)">
                    <ChevronRight />
                </KsIconButton>
                <KsButton data-test="timeline-toolbar-now" :icon="Crosshairs" size="small" @click="emit('now')">
                    {{ $t("now") }}
                </KsButton>
                <KsIconButton
                    data-test="timeline-toolbar-expanded"
                    :tooltip="expanded ? $t('collapse') : $t('expand')"
                    placement="top"
                    :aria-pressed="expanded"
                    @click="emit('update:expanded', !expanded)"
                >
                    <ArrowCollapseAll v-if="expanded" />
                    <ArrowExpandAll v-else />
                </KsIconButton>
            </div>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import {useI18n} from "vue-i18n"
    import CalendarRange from "vue-material-design-icons/CalendarRange.vue"
    import ChevronLeft from "vue-material-design-icons/ChevronLeft.vue"
    import ChevronRight from "vue-material-design-icons/ChevronRight.vue"
    import MagnifyPlusOutline from "vue-material-design-icons/MagnifyPlusOutline.vue"
    import MagnifyMinusOutline from "vue-material-design-icons/MagnifyMinusOutline.vue"
    import Crosshairs from "vue-material-design-icons/Crosshairs.vue"
    import ArrowExpandAll from "vue-material-design-icons/ArrowExpandAll.vue"
    import ArrowCollapseAll from "vue-material-design-icons/ArrowCollapseAll.vue"
    import {dateUtils, durationUtils} from "@kestra-io/design-system"
    import TimelineScrubber from "./TimelineScrubber.vue"
    import type {DensityPoint} from "../../../utils/executionsTimeline"
    import {computeScrubberDomain} from "../../../composables/useTimelineRange"

    const props = defineProps<{
        rangeStartMs: number;
        rangeEndMs: number;
        expanded: boolean;
        density: DensityPoint[];
        densityGranularityMs: number;
        densityIgnoredFilters: string[];
        densityLoadFailed?: boolean;
        scrubberWidthPx: number;
    }>()

    const emit = defineEmits<{
        "zoom": [factor: number];
        "pan": [fractionOfSpan: number];
        "now": [];
        "update:expanded": [value: boolean];
        "custom-range": [range: {startMs: number; endMs: number}];
    }>()

    const {t} = useI18n()

    // dateUtils.dateFilter() needs getCurrentInstance(), so this must stay a template-called function, not a computed.
    function readout() {
        return t("executionsTimeline.toolbar.range", {
            start: dateUtils.dateFilter(new Date(props.rangeStartMs).toISOString(), "lll"),
            end: dateUtils.dateFilter(new Date(props.rangeEndMs).toISOString(), "lll"),
            duration: durationUtils.humanDuration((props.rangeEndMs - props.rangeStartMs) / 1000),
        })
    }

    const scrubberDomain = computed(() => computeScrubberDomain(props.rangeStartMs, props.rangeEndMs))
    const domainStartMs = computed(() => scrubberDomain.value[0])
    const domainEndMs = computed(() => scrubberDomain.value[1])

    function onScrubberChange({startMs, endMs}: {startMs: number; endMs: number}) {
        emit("custom-range", {startMs, endMs})
    }
</script>

<style scoped>
.timeline-toolbar {
    display: flex;
    flex-direction: column;
    gap: var(--ks-spacing-3);
    padding: var(--ks-spacing-3) var(--ks-spacing-4);
    border-bottom: 1px solid var(--ks-border-default);
    background: var(--ks-bg-surface);
}

.primary-controls {
    display: flex;
    align-items: center;
    padding-block: var(--ks-spacing-1);
}

.range-scrubber {
    width: 100%;
}

.density-note {
    color: var(--ks-text-secondary);
}

.secondary-controls {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: var(--ks-spacing-2);
}

.range-readout {
    display: inline-flex;
    align-items: center;
    gap: var(--ks-spacing-1);
    color: var(--ks-text-secondary);
    font-variant-numeric: tabular-nums;
}

.zoom-controls {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-1);
    margin-left: auto;
}
</style>

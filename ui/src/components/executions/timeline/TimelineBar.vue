<template>
    <template v-if="execution">
        <KsPopover
            data-test="timeline-bar-namespace-popover"
            v-model:visible="popoverVisible"
            trigger="click"
            :placement="popoverPlacement"
            :popperOptions="POPOVER_POPPER_OPTIONS"
            :width="280"
            :showArrow="true"
        >
            <template #reference>
                <button
                    data-test="timeline-bar-executions-timeline-bar-label"
                    ref="barRef"
                    type="button"
                    class="timeline-bar"
                    :class="{dimmed}"
                    :data-state="execution.state"
                    :style="barStyle"
                    :aria-label="$t('executionsTimeline.bar.label', {flow: execution.flowId, state: stringUtils.enumLabel(execution.state)})"
                    @mouseenter="tooltipVisible = true"
                    @mouseleave="tooltipVisible = false"
                    @focus="tooltipVisible = true"
                    @blur="tooltipVisible = false"
                />
            </template>

            <div class="timeline-bar-popover">
                <div class="popover-id">
                    <KsId :value="execution.id" :shrink="true" />
                </div>
                <div class="popover-row">
                    <span class="k">{{ $t("namespace") }}</span>
                    <span class="v">{{ execution.namespace }}</span>
                </div>
                <div class="popover-row">
                    <span class="k">{{ $t("flow") }}</span>
                    <span class="v">{{ execution.flowId }}</span>
                </div>
                <div class="popover-row">
                    <span class="k">{{ $t("state") }}</span>
                    <KsExecutionStatus class="v" :status="execution.state" size="small" />
                </div>
                <div class="popover-row">
                    <span class="k">{{ $t("start date") }}</span>
                    <span class="v">{{ formattedStart }}</span>
                </div>
                <div v-if="!execution.ongoing" class="popover-row">
                    <span class="k">{{ $t("end date") }}</span>
                    <span class="v">{{ formattedEnd }}</span>
                </div>
                <div class="popover-actions">
                    <KsButton data-test="timeline-bar-open-execution" type="primary" @click="openExecution">
                        {{ $t("executionsTimeline.popover.openExecution") }}
                    </KsButton>
                    <KsButton data-test="timeline-bar-show-only-this-flow" @click="showOnlyThisFlow">
                        {{ $t("executionsTimeline.popover.showOnlyFlow") }}
                    </KsButton>
                </div>
            </div>
        </KsPopover>

        <KsTooltip
            trigger="manual"
            placement="top"
            :rawContent="true"
            :visible="tooltipVisible && !popoverVisible"
            :virtualRef="barRef ?? undefined"
            virtualTriggering
        >
            <template #content>
                <div class="timeline-bar-tooltip-glance">
                    <KsExecutionStatus :status="execution.state" size="small" />
                    <span>{{ tooltipDuration }}</span>
                    <KsDateAgo :date="new Date(execution.startMs)" :showTooltip="false" />
                </div>
            </template>
        </KsTooltip>
    </template>

    <KsTooltip v-else-if="bucket" placement="top" :rawContent="true">
        <template #content>
            <div class="timeline-bar-tooltip">
                <strong>{{ $t("executionsTimeline.row.runsCount", {count: bucket.total}) }}</strong>
                <span v-for="[state, count] in Object.entries(bucket.byState)" :key="state">
                    {{ $t("executionsTimeline.bucket.stateCount", {state: stringUtils.enumLabel(state), count}) }}
                </span>
                <span class="hint">{{ $t("executionsTimeline.bucket.hint") }}</span>
            </div>
        </template>
        <component
            :is="zoomable ? 'button' : 'div'"
            class="timeline-bar timeline-bucket"
            :class="{dimmed, zoomable}"
            :type="zoomable ? 'button' : undefined"
            :aria-label="zoomable ? bucketLabel() : undefined"
            :data-bucket-state="bucket.dominantState"
            :style="bucketStyle"
            @click="zoomToBucket"
        />
    </KsTooltip>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRouter} from "vue-router"
    import {dateUtils, durationUtils, stringUtils} from "@kestra-io/design-system"
    import {stateChartColor, type StateBucket, type TimelineExecution} from "../../../utils/executionsTimeline"

    const props = defineProps<{
        execution?: TimelineExecution;
        bucket?: StateBucket;
        leftPercent: number;
        widthPercent: number;
        dimmed: boolean;
        intensity?: number;
        zoomable?: boolean;
    }>()

    const emit = defineEmits<{
        "show-only-flow": [{namespace: string; flowId: string}];
        "zoom-to-range": [{startMs: number; endMs: number}];
    }>()

    // Popper's flip modifier has to stay off for an explicit placement to stick.
    const POPOVER_MIN_SPACE_ABOVE_PX = 300
    const POPOVER_POPPER_OPTIONS = {modifiers: [{name: "flip", enabled: false}]}

    const {t} = useI18n()
    const router = useRouter()
    const popoverVisible = ref(false)
    const tooltipVisible = ref(false)
    const barRef = ref<HTMLButtonElement | null>(null)
    const popoverPlacement = ref<"top" | "bottom">("top")

    watch(popoverVisible, (visible) => {
        if (!visible) return
        const card = barRef.value?.closest(".executions-timeline")
        if (!barRef.value || !(card instanceof HTMLElement)) return
        const spaceAbove = barRef.value.getBoundingClientRect().top - card.getBoundingClientRect().top
        popoverPlacement.value = spaceAbove < POPOVER_MIN_SPACE_ABOVE_PX ? "bottom" : "top"
    })

    const barStyle = computed(() => ({
        left: `${props.leftPercent}%`,
        width: `${Math.max(props.widthPercent, 0.3)}%`,
    }))

    const bucketStyle = computed(() => {
        if (!props.bucket) return barStyle.value
        const tint = stateChartColor(props.bucket.dominantState)
        const mixPercent = 30 + Math.round((props.intensity ?? 1) * 70)
        return {
            ...barStyle.value,
            background: `color-mix(in srgb, ${tint} ${mixPercent}%, var(--ks-bg-hover))`,
        }
    })

    function bucketLabel() {
        const {bucket} = props
        if (!bucket) return undefined
        return [
            t("executionsTimeline.row.runsCount", {count: bucket.total}),
            t("executionsTimeline.bucket.stateCount", {state: stringUtils.enumLabel(bucket.dominantState), count: bucket.byState[bucket.dominantState]}),
            t("executionsTimeline.toolbar.range", {
                start: dateUtils.dateFilter(new Date(bucket.startMs).toISOString()),
                end: dateUtils.dateFilter(new Date(bucket.endMs).toISOString()),
                duration: durationUtils.humanDuration((bucket.endMs - bucket.startMs) / 1000),
            }),
        ].join(", ")
    }

    const formattedStart = computed(() => props.execution ? dateUtils.dateFilter(new Date(props.execution.startMs).toISOString()) : "")
    const formattedEnd = computed(() => props.execution ? dateUtils.dateFilter(new Date(props.execution.endMs).toISOString()) : "")
    const tooltipDuration = computed(() => props.execution ? durationUtils.humanDuration((props.execution.endMs - props.execution.startMs) / 1000) : "")

    function openExecution() {
        if (!props.execution) return
        popoverVisible.value = false
        tooltipVisible.value = false
        router.push({
            name: "executions/update",
            params: {
                namespace: props.execution.namespace,
                flowId: props.execution.flowId,
                id: props.execution.id,
            },
        })
    }

    function zoomToBucket() {
        if (!props.bucket || !props.zoomable) return
        emit("zoom-to-range", {startMs: props.bucket.startMs, endMs: props.bucket.endMs})
    }

    function showOnlyThisFlow() {
        if (!props.execution) return
        popoverVisible.value = false
        tooltipVisible.value = false
        emit("show-only-flow", {namespace: props.execution.namespace, flowId: props.execution.flowId})
    }
</script>

<style scoped>
.timeline-bar {
    position: absolute;
    top: 0.3rem;
    bottom: 0.3rem;
    min-width: 0.1875rem;
    margin: 0;
    padding: 0;
    border: none;
    border-radius: var(--ks-radius-xs);
    font: inherit;
    cursor: pointer;
    outline: 2px solid transparent;
    outline-offset: 1px;
    transition: opacity var(--ks-duration-fast) ease, outline-color var(--ks-duration-fast) ease;

    &:hover,
    &:focus-visible {
        outline-color: var(--ks-border-focus);
        z-index: 5;
    }

    &.dimmed {
        opacity: 0.2;
    }
}

.timeline-bucket {
    top: 0.125rem;
    bottom: 0.125rem;
    border-radius: var(--ks-radius-xs);
    cursor: default;

    &.zoomable {
        cursor: pointer;
    }
}

.timeline-bar[data-state="SUCCESS"] {
    background: var(--ks-chart-success);
}

.timeline-bar[data-state="FAILED"] {
    background: var(--ks-chart-failed);
}

.timeline-bar[data-state="WARNING"] {
    background: var(--ks-chart-warning);
}

.timeline-bar[data-state="PAUSED"] {
    background: var(--ks-chart-paused);
}

.timeline-bar[data-state="CANCELLED"] {
    background: var(--ks-chart-cancelled);
}

.timeline-bar[data-state="SKIPPED"] {
    background: var(--ks-chart-skipped);
}

.timeline-bar[data-state="CREATED"] {
    background: var(--ks-chart-created);
}

.timeline-bar[data-state="RESTARTED"] {
    background: var(--ks-chart-restarted);
}

.timeline-bar[data-state="RETRIED"] {
    background: var(--ks-chart-retried);
}

.timeline-bar[data-state="RETRYING"] {
    background: var(--ks-chart-retrying);
}

.timeline-bar[data-state="BREAKPOINT"] {
    background: var(--ks-chart-breakpoint);
}

.timeline-bar[data-state="SUBMITTED"] {
    background: var(--ks-chart-created);
}

.timeline-bar[data-state="QUEUED"] {
    background: repeating-linear-gradient(
        45deg,
        var(--ks-chart-queued),
        var(--ks-chart-queued) 0.3125rem,
        color-mix(in srgb, var(--ks-chart-queued) 55%, transparent) 0.3125rem,
        color-mix(in srgb, var(--ks-chart-queued) 55%, transparent) 0.625rem
    );
}

.timeline-bar[data-state="RUNNING"],
.timeline-bar[data-state="KILLING"] {
    background-size: 200% 200%;
    animation: timeline-bar-stripe-move 900ms linear infinite;
}

.timeline-bar[data-state="RUNNING"] {
    background-image: repeating-linear-gradient(
        45deg,
        var(--ks-chart-running),
        var(--ks-chart-running) 0.3125rem,
        color-mix(in srgb, var(--ks-chart-running) 65%, transparent) 0.3125rem,
        color-mix(in srgb, var(--ks-chart-running) 65%, transparent) 0.625rem
    );
}

.timeline-bar[data-state="KILLING"] {
    background-image: repeating-linear-gradient(
        45deg,
        var(--ks-chart-killing),
        var(--ks-chart-killing) 0.3125rem,
        color-mix(in srgb, var(--ks-chart-killing) 55%, transparent) 0.3125rem,
        color-mix(in srgb, var(--ks-chart-killing) 55%, transparent) 0.625rem
    );
}

.timeline-bar[data-state="KILLED"] {
    background: repeating-linear-gradient(
        135deg,
        var(--ks-chart-killed),
        var(--ks-chart-killed) 0.1875rem,
        color-mix(in srgb, var(--ks-chart-killed) 55%, var(--ks-text-primary) 15%) 0.1875rem,
        color-mix(in srgb, var(--ks-chart-killed) 55%, var(--ks-text-primary) 15%) 0.375rem
    );
}

@keyframes timeline-bar-stripe-move {
    from {
        background-position: 0 0;
    }
    to {
        background-position: 0.875rem 0;
    }
}

@media (prefers-reduced-motion: reduce) {
    .timeline-bar[data-state="RUNNING"],
    .timeline-bar[data-state="KILLING"] {
        animation: none;
    }
}

.timeline-bar-tooltip {
    display: flex;
    flex-direction: column;
    gap: var(--ks-spacing-1);
    font-size: var(--ks-font-size-xs);

    & .hint {
        color: var(--ks-text-secondary);
    }
}

.timeline-bar-tooltip-glance {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
    font-size: var(--ks-font-size-xs);
}

.timeline-bar-popover {
    display: flex;
    flex-direction: column;

    & .popover-id {
        margin-bottom: var(--ks-spacing-2);
    }

    & .popover-row {
        display: flex;
        justify-content: space-between;
        gap: var(--ks-spacing-3);
        padding: var(--ks-spacing-1) 0;
        border-bottom: 1px solid var(--ks-border-subtle);
        font-size: var(--ks-font-size-sm);

        &:last-of-type {
            border-bottom: none;
        }

        & .k {
            color: var(--ks-text-secondary);
        }

        & .v {
            color: var(--ks-text-primary);
            font-weight: 500;
            text-align: right;
        }
    }

    & .popover-actions {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-2);
        margin-top: var(--ks-spacing-3);

        & > * {
            margin-left: 0;
        }
    }
}
</style>

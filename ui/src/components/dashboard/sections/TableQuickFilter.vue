<template>
    <div class="quick-filters">
        <template v-if="hasQuickFilters">
            <button
                data-test="table-quick-filter-select-tab"
                :data-value="tab.key"
                v-for="tab in tabs"
                :key="tab.key"
                class="quick-filter-tab"
                :class="{active: activeTab === tab.key}"
                :disabled="isTabDisabled(tab.key)"
                :style="{'--tab-color': `var(${tab.token})`}"
                @click="selectTab(tab.key)"
            >
                {{ $t(`dashboards.quick_filters.${tab.key}`) }}
                <KsBadge
                    v-if="counts?.[tab.key]"
                    :value="counts[tab.key]"
                    :max="MAX_BADGE_COUNT"
                    type="neutral"
                    inline
                    class="tab-count"
                />
                <Motion
                    v-if="activeTab === tab.key"
                    as="span"
                    class="tab-indicator"
                    layoutId="tab-indicator"
                    :transition="{type: 'spring', stiffness: 400, damping: 30}"
                />
            </button>
        </template>
    </div>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"

    import {Motion} from "motion-v"
    import {QueryFilter} from "@kestra-io/kestra-sdk"

    import type {Chart} from "../types.ts"
    import {
        QUICK_FILTER_TABS,
        UPCOMING_TAB,
        type TabKey,
        hasQuickFilters as chartHasQuickFilters,
        stateFilterForTab,
    } from "./quickFilters"

    const MAX_BADGE_COUNT = 999

    const props = defineProps<{
        chart: Chart;
        showUpcoming?: boolean;
        /** Number of executions behind each tab. A tab with no entry is still loading and stays selectable. */
        counts?: Partial<Record<TabKey, number>>;
    }>()

    const emit = defineEmits<{change: [filter: QueryFilter | null, tab: TabKey]}>()


    const hasQuickFilters = computed(() => chartHasQuickFilters(props.chart))

    const tabs = computed<readonly {key: TabKey; token: string}[]>(() =>
        props.showUpcoming ? [...QUICK_FILTER_TABS, UPCOMING_TAB] : QUICK_FILTER_TABS,
    )

    const activeTab = ref<TabKey>("all")

    // The active tab stays enabled even if a refresh empties it, otherwise the selection would look broken.
    const isTabDisabled = (key: TabKey) =>
        activeTab.value !== key && props.counts?.[key] === 0

    const selectTab = (key: TabKey) => {
        if (activeTab.value === key) return
        activeTab.value = key
        emit("change", key === UPCOMING_TAB.key ? null : stateFilterForTab(props.chart, key), key)
    }
</script>

<style scoped>
    .quick-filters {
        display: flex;
        align-items: center;
        min-height: var(--ks-spacing-6);
        overflow-x: auto;
        scrollbar-width: none;

        &::-webkit-scrollbar {
            display: none;
        }
    }

    .quick-filter-tab {
        display: inline-flex;
        align-items: center;
        padding: var(--ks-spacing-2);
        font-size: var(--ks-font-size-xs);
        font-weight: var(--ks-font-weight-regular);
        color: var(--ks-text-secondary);
        background: none;
        border: none;
        cursor: pointer;
        white-space: nowrap;
        position: relative;
        flex-shrink: 0;
        gap: var(--ks-spacing-1);
        transition: color var(--ks-duration-fast);

        &:hover:not(:disabled),
        &.active {
            color: var(--tab-color);
        }

        &:disabled {
            cursor: not-allowed;
            opacity: 0.5;
        }
    }

    .tab-indicator {
        position: absolute;
        bottom: 0;
        left: 0;
        right: 0;
        height: var(--ks-border-width-base);
        background: var(--tab-color);
        border-radius: var(--ks-radius-xs) var(--ks-radius-xs) 0 0;
    }
</style>

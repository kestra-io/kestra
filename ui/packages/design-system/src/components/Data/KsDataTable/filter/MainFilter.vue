<template>
    <div ref="tokensRef" class="filter-tokens">
        <KsPopover
            data-test="main-filter-customize-popover"
            v-if="filter.hasFilterKeys?.value"
            v-model:visible="isCustomizeFiltersVisible"
            placement="bottom-start"
            trigger="click"
            :width="300"
            popperClass="customize-filters-popper"
            :showArrow="false"
            :disabled="filter.readOnly?.value || isComplex"
            @hide="isCustomizeFiltersVisible = false"
        >
            <template #reference>
                <KsButton
                    data-test="main-filter-customize-click"
                    :icon="FilterOutline"
                    size="default"
                    class="customize-button"
                    :disabled="filter.readOnly?.value"
                    @click="onCustomizeClick"
                >
                    <KsTooltip
                        placement="top"
                        :content="$t('filter.customize tooltip')"
                        :disabled="filter.readOnly?.value"
                    >
                        <span>{{ $t("filter.customize") }}</span>
                    </KsTooltip>
                </KsButton>
            </template>

            <CustomizeFilters
                :configuration="filter.configuration?.value"
                :appliedFilters="filter.appliedFilters?.value"
                @add-filter="handleAddFilter"
                @remove-filter="filter.removeFilter"
                @open-advanced="openAdvanced('.customize-button')"
                @close="isCustomizeFiltersVisible = false"
            />
        </KsPopover>

        <div
            v-if="filter.showSearchInput?.value"
            class="search-container"
            :class="{
                'search-grow': filter.searchInputFullWidth?.value,
                'read-only': filter.readOnly?.value
            }"
        >
            <KsSearch
                data-test="filter-search"
                v-model="localSearchQuery"
                @update:modelValue="(v) => debouncedUpdateSearch(v ?? '')"
                :placeholder="filter.configuration?.value?.searchPlaceholder"
                clearable
            />
        </div>

        <div
            v-if="isComplex"
            ref="pillWrapRef"
            class="filter-chip-wrap"
            :class="{
                'ends-conditional-group': globalFilters.length > 0,
                'shows-group-separator': globalFilters.length > 0 && isGroupSeparatorVisible,
            }"
        >
            <KsButton
                data-test="main-filter-open-advanced"
                size="default"
                class="rules-pill"
                :disabled="filter.readOnly?.value"
                @click="openAdvanced('.rules-pill')"
            >
                <span class="rules-pill-content">
                    <KsIcon class="rules-pill-icon"><FilterVariant /></KsIcon>
                    <span class="rules-pill-label">{{ ruleLabel }}</span>
                    <KsIcon class="rules-pill-chevron"><ChevronDown /></KsIcon>
                </span>
                <span class="rules-pill-dot" />
            </KsButton>
        </div>

        <div
            v-for="(cf, index) in conditionalFilters"
            v-else
            :key="cf.id"
            class="filter-chip-wrap"
            :class="{
                'ends-conditional-group': isLastConditional(index),
                'shows-group-separator': isLastConditional(index) && isGroupSeparatorVisible,
            }"
        >
            <FilterChip
                :ref="(el: Element | ComponentPublicInstance | null) => setChipRef(cf.id, el)"
                :filter="cf"
                :filterKey="keyConfigFor(cf)"
                :class="{'read-only': filter.readOnly?.value}"
                class="filter-chip"
                @remove="filter.removeFilter"
                @update="filter.updateFilter"
            />
        </div>

        <div
            v-for="gf in globalFilters"
            :key="gf.id"
            class="filter-chip-wrap"
        >
            <FilterChip
                :ref="(el: Element | ComponentPublicInstance | null) => setChipRef(gf.id, el)"
                :filter="gf"
                :filterKey="keyConfigFor(gf)"
                :class="{'read-only': filter.readOnly?.value}"
                class="filter-chip"
                @remove="filter.removeFilter"
                @update="filter.updateFilter"
            />
        </div>

        <template v-if="!filter.readOnly?.value">
            <KsButton
                v-for="key in unappliedGlobalKeys"
                :key="`add-${key.key}`"
                :icon="Plus"
                size="default"
                class="add-global-btn"
                data-test="filter-add-global-key"
                @click="addGlobalFilter(key)"
            >
                {{ key.label }}
            </KsButton>
        </template>

        <KsTooltip
            v-if="filter.hasFilterKeys?.value"
            placement="top"
            :content="$t('filter.reset_all')"
            :disabled="filter.readOnly?.value"
        >
            <KsButton
                data-test="main-filter-reset"
                link
                class="refresh-btn"
                @click="handleReset"
                :disabled="!canReset || filter.readOnly?.value"
            >
                {{ $t("filter.reset") }}
            </KsButton>
        </KsTooltip>

        <AdvancedFilterBuilder v-model="isAdvancedOpen" :anchor="advancedAnchor" />
    </div>
</template>

<script setup lang="ts">
    import {ref, inject, nextTick, computed, watch, onMounted, onUpdated, onBeforeUnmount, type ComponentPublicInstance} from "vue"
    import {useI18n} from "vue-i18n"
    import {useDebounceFn} from "@vueuse/core"

    import {ChevronDown, FilterOutline, FilterVariant, Plus} from "./utils/icons"

    import CustomizeFilters from "./segments/CustomizeFilters.vue"
    import AdvancedFilterBuilder from "./AdvancedFilterBuilder.vue"
    import FilterChip from "./layout/FilterChip.vue"

    import {buildNewFilter} from "./utils/filterChipFactory"
    import {SAME_ROW_TOLERANCE_PX} from "./utils/constants"
    import {type AppliedFilter, type FilterKeyConfig, isPickableKey} from "./utils/filterTypes"
    import {FILTER_CONTEXT_INJECTION_KEY} from "./utils/filterInjectionKeys"

    const {t} = useI18n({useScope: "global"})

    const tokensRef = ref<HTMLElement | null>(null)
    const pillWrapRef = ref<HTMLElement | null>(null)
    const isGroupSeparatorVisible = ref(false)

    const isCustomizeFiltersVisible = ref(false)
    const isAdvancedOpen = ref(false)
    const advancedAnchor = ref(".customize-button")
    type FilterChipInstance = InstanceType<typeof FilterChip>
    const chipRefs = ref<Record<string, FilterChipInstance>>({})
    const filter = inject(FILTER_CONTEXT_INJECTION_KEY)!

    const openAdvanced = (anchor = ".customize-button") => {
        advancedAnchor.value = anchor
        isCustomizeFiltersVisible.value = false
        isAdvancedOpen.value = true
    }

    const keyConfigFor = (appliedFilter: AppliedFilter): FilterKeyConfig | null =>
        filter.configuration?.value?.keys?.find((key) => key.key === appliedFilter.key) ?? null

    const isGlobal = (appliedFilter: AppliedFilter): boolean =>
        keyConfigFor(appliedFilter)?.groupable === false

    const globalFilters = computed(() =>
        (filter.appliedFilters?.value ?? []).filter(isGlobal),
    )

    const conditionalFilters = computed(() =>
        (filter.appliedFilters?.value ?? []).filter((f) => !isGlobal(f)),
    )

    const unappliedGlobalKeys = computed(() =>
        (filter.configuration?.value?.keys ?? [])
            .filter((key: FilterKeyConfig) => key.groupable === false && isPickableKey(key))
            .filter((key: FilterKeyConfig) => !globalFilters.value.some((f: AppliedFilter) => f.key === key.key)),
    )

    const addGlobalFilter = (key: FilterKeyConfig) => {
        const newFilter = buildNewFilter(key)
        if (!newFilter) return
        filter.addFilter(newFilter)
        nextTick(() => chipRefs.value[newFilter.id]?.editPopover?.toggleDialog())
    }

    const setChipRef = (filterId: string, el: Element | ComponentPublicInstance | null) => {
        if (el && !(el instanceof Element)) chipRefs.value[filterId] = el as FilterChipInstance
        else delete chipRefs.value[filterId]
    }

    const hasValue = (value: AppliedFilter["value"]): boolean => {
        if (Array.isArray(value)) return value.length > 0
        if (value == null) return false
        if (typeof value === "string") return value !== ""
        return true
    }

    const ruleCount = computed(() =>
        conditionalFilters.value.filter((f) => hasValue(f.value)).length,
    )

    const isComplex = computed(() => {
        const groups = filter.groups?.value ?? []
        return ruleCount.value > 1
            || groups.length > 1
            || groups.some((group) => group.kind === "wrapper")
    })

    const onCustomizeClick = () => {
        if (isComplex.value) openAdvanced(".customize-button")
    }

    const ruleLabel = computed(() =>
        ruleCount.value === 1
            ? t("filter.rule_count", {count: ruleCount.value})
            : t("filter.rules_count", {count: ruleCount.value}),
    )

    const canReset = computed(() => {
        return (
            !!filter.hasAppliedFilters?.value ||
            !!filter.hasDismissedDefaultVisibleKeys?.value ||
            !!filter.searchQuery?.value
        )
    })

    const handleAddFilter = (newFilter: AppliedFilter) => {
        filter.addFilter(newFilter)
        isCustomizeFiltersVisible.value = false
        nextTick(() => {
            if (isComplex.value) openAdvanced(".customize-button")
            else chipRefs.value[newFilter.id]?.editPopover?.toggleDialog()
        })
    }

    const handleReset = () => {
        filter.clearFilters()
    }

    const localSearchQuery = ref(filter.searchQuery?.value ?? "")
    watch(() => filter.searchQuery?.value, (v) => {
        if (v !== localSearchQuery.value) localSearchQuery.value = v ?? ""
    })

    const debouncedUpdateSearch = useDebounceFn((value: string) => {
        filter.searchQuery.value = value
    }, 700)

    const isLastConditional = (index: number) =>
        globalFilters.value.length > 0 && index === conditionalFilters.value.length - 1

    const chipElement = (id?: string): HTMLElement | undefined =>
        id ? chipRefs.value[id]?.$el : undefined

    const centreOf = (element: HTMLElement) => {
        const box = element.getBoundingClientRect()
        return (box.top + box.bottom) / 2
    }

    const conditionalGroupEnd = (): HTMLElement | undefined =>
        isComplex.value ? pillWrapRef.value ?? undefined : chipElement(conditionalFilters.value.at(-1)?.id)

    const measureGroupSeparator = () => {
        const before = conditionalGroupEnd()
        const after = chipElement(globalFilters.value[0]?.id)
        if (!before || !after) {
            isGroupSeparatorVisible.value = false
            return
        }
        isGroupSeparatorVisible.value = Math.abs(centreOf(before) - centreOf(after)) <= SAME_ROW_TOLERANCE_PX
    }

    let separatorObserver: ResizeObserver | undefined

    const observeSeparatorInputs = () => {
        const bar = tokensRef.value?.parentElement
        if (!separatorObserver || !bar) return
        separatorObserver.disconnect()
        separatorObserver.observe(bar)
        bar.querySelectorAll(".filter-chip-wrap").forEach((wrap) => separatorObserver?.observe(wrap))
    }

    onMounted(() => {
        if (typeof ResizeObserver !== "undefined") {
            separatorObserver = new ResizeObserver(() => measureGroupSeparator())
            observeSeparatorInputs()
        }
        nextTick(measureGroupSeparator)
    })
    onBeforeUnmount(() => separatorObserver?.disconnect())
    onUpdated(() => {
        observeSeparatorInputs()
        measureGroupSeparator()
    })
</script>

<style scoped>
.filter-tokens {
    --ks-box-shadow: 0 1px 2px var(--ks-shadow-surface);
    display: contents;
}

.filter-chip-wrap {
    flex-shrink: 0;
}

/* The border box is always present and only its colour toggles, so drawing the rule cannot
   change the layout that decides whether to draw it. */

.filter-chip-wrap.ends-conditional-group {
    padding-right: var(--ks-spacing-2);
    border-right: 1px solid transparent;
}

.filter-chip-wrap.ends-conditional-group.shows-group-separator {
    border-right-color: var(--ks-border-default);
}

.filter-chip {
    flex-shrink: 0;
    box-shadow: var(--ks-box-shadow);

    &.read-only {
        pointer-events: none;
        opacity: 0.6;
    }
}

.add-global-btn {
    margin: 0 !important;
    flex-shrink: 0;
    font-size: var(--ks-font-size-sm);
    color: var(--ks-text-secondary);
    border: 1px dashed var(--ks-border-default);
    background: transparent;

    &:hover {
        color: var(--ks-text-primary);
        background: var(--ks-bg-hover);
    }
}

.rules-pill {
    position: relative;
    margin: 0 !important;
    background-color: var(--ks-btn-secondary-bg-default);
    font-size: var(--ks-font-size-sm);
    flex-shrink: 0;
    box-shadow: var(--ks-box-shadow);

    &:hover {
        background-color: var(--ks-btn-secondary-bg-hover);
    }

    & .rules-pill-content {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-1);
    }

    & .rules-pill-label {
        color: var(--ks-text-link);
        font-weight: 600;
    }

    & :deep(.rules-pill-icon svg) {
        color: var(--ks-text-link) !important;
        font-size: var(--ks-font-size-md);
    }

    & :deep(.rules-pill-chevron svg) {
        color: var(--ks-text-dim) !important;
        font-size: var(--ks-font-size-md);
    }

    & .rules-pill-dot {
        position: absolute;
        top: -2px;
        right: -2px;
        width: 7px;
        height: 7px;
        border-radius: 50%;
        background-color: var(--ks-status-warning);
    }
}

.customize-button {
    margin: 0 !important;
    background-color: var(--ks-btn-secondary-bg-default);
    font-size: var(--ks-font-size-sm);
    flex-shrink: 0;
    box-shadow: var(--ks-box-shadow);

    &:hover {
        background-color: var(--ks-btn-secondary-bg-hover);
    }

    & :deep(svg) {
        color: var(--ks-text-dim) !important;
        font-size: var(--ks-font-size-md);
    }
}

.refresh-btn {
    margin: 0 !important;
    align-self: center;
    font-size: var(--ks-font-size-sm);
    color: var(--ks-text-secondary);

    &:hover {
        color: var(--ks-text-primary);
        text-decoration: underline;
    }
}

.search-container {
    position: relative;
    flex: 0 0 200px;
    min-width: 150px;
    max-width: 200px;

    & :deep(.kel-input__wrapper),
    & :deep(.kel-input__inner) {
        border-radius: var(--ks-radius-base);
    }

    & :deep(.kel-input__wrapper) {
        height: 32px;
    }

    &.search-grow {
        flex: 2 1 auto;
        max-width: none;
        min-width: 200px;
    }

    &.read-only {
        pointer-events: none;
        opacity: 0.6;
    }
}
</style>

<style>
.customize-filters-popper.customize-filters-popper {
    padding: 0;
}
</style>

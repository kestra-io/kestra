<template>
    <button
        v-if="isCollapsed"
        class="task-edit-data-rail"
        type="button"
        :aria-label="`${$t('expand')} — ${title}`"
        :title="title"
        :data-test="`task-edit-data-${kind}`"
        @click="emit('toggle')"
    >
        <component :is="stacked ? ChevronUp : (side === 'right' ? ChevronLeft : ChevronRight)" class="task-edit-data-rail-ico" />
        <span class="task-edit-data-rail-label">{{ title }}</span>
    </button>
    <div v-else class="task-edit-data" :data-test="`task-edit-data-${kind}`">
        <div class="task-edit-data-head">
            <div class="task-edit-data-head-text">
                <span class="task-edit-data-title">{{ title }}</span>
                <span class="task-edit-data-sub">{{ subtitle }}</span>
            </div>
            <KsIconButton
                data-test="task-edit-data-collapse"
                v-if="collapsible"
                class="task-edit-data-collapse"
                :tooltip="$t('collapse')"
                @click="emit('toggle')"
            >
                <component :is="stacked ? ChevronDown : (side === 'right' ? ChevronRight : ChevronLeft)" />
            </KsIconButton>
        </div>

        <p v-if="interactive" class="task-edit-data-hint">
            {{ $t("block_editor.chip_hint") }}
        </p>

        <div v-if="filterable" class="task-edit-data-filter">
            <Magnify class="task-edit-data-filter-ico" />
            <input
                data-test="task-edit-data-filter-input"
                v-model="filter"
                class="task-edit-data-filter-input"
                :placeholder="$t('block_editor.filter_data')"
                :aria-label="$t('block_editor.filter_data')"
                autocomplete="off"
                spellcheck="false"
            >
        </div>

        <div class="task-edit-data-scroll">
            <div v-for="section in visibleSections" :key="section.key" class="task-edit-data-section">
                <button
                    data-test="task-edit-data-new"
                    class="task-edit-data-section-head"
                    type="button"
                    :aria-expanded="isExpanded(section.key)"
                    @click="toggle(section.key)"
                >
                    <ChevronRight class="task-edit-data-chevron" :class="{'task-edit-data-chevron--open': isExpanded(section.key)}" />
                    <span class="task-edit-data-section-label">{{ section.label }}</span>
                    <KsNewBadge v-if="section.isNew">{{ $t("new") }}</KsNewBadge>
                    <span class="task-edit-data-count">{{ chipCount(section) }}</span>
                </button>

                <div v-if="isExpanded(section.key)" class="task-edit-data-chips">
                    <template v-for="chip in section.chips" :key="`${chip.groupKey ?? ''}|${chip.label}`">
                        <a
                            data-test="task-edit-data-open-in-new-link"
                            v-if="chip.href"
                            class="task-edit-data-chip task-edit-data-chip--link"
                            :href="chip.href"
                            target="_blank"
                            rel="noopener noreferrer"
                            :title="chip.detail"
                        >
                            <span class="task-edit-data-chip-label">{{ chip.label }}</span>
                            <span v-if="chip.detail" class="task-edit-data-chip-detail">{{ chip.detail }}</span>
                            <OpenInNew class="task-edit-data-chip-open" />
                        </a>
                        <button
                            data-test="task-edit-data-chip-activate"
                            v-else-if="interactive && chip.expr"
                            class="task-edit-data-chip"
                            type="button"
                            draggable="true"
                            :title="chip.expr"
                            @mousedown.prevent
                            @click="emit('chip-activate', chip.expr, section.key)"
                            @dragstart="onDragStart($event, chip.expr, section.key)"
                        >
                            <span class="task-edit-data-chip-label">{{ chip.label }}</span>
                        </button>
                        <div v-else class="task-edit-data-chip task-edit-data-chip--static" :title="chip.detail">
                            <span class="task-edit-data-chip-label">{{ chip.label }}</span>
                            <span v-if="chip.detail" class="task-edit-data-chip-detail">{{ chip.detail }}</span>
                            <span v-if="chip.type" class="task-edit-data-chip-type">{{ chip.type }}</span>
                        </div>
                    </template>
                </div>
            </div>

            <p v-if="visibleSections.length === 0" class="task-edit-data-empty">
                {{ $t("block_editor.no_data_matches") }}
            </p>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {CHIP_DRAG_MIME, CHIP_SECTION_DRAG_MIME} from "./chipInsertion"
    import {KsNewBadge} from "@kestra-io/design-system"
    import Magnify from "vue-material-design-icons/Magnify.vue"
    import OpenInNew from "vue-material-design-icons/OpenInNew.vue"
    import ChevronRight from "vue-material-design-icons/ChevronRight.vue"
    import ChevronLeft from "vue-material-design-icons/ChevronLeft.vue"
    import ChevronUp from "vue-material-design-icons/ChevronUp.vue"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import type {DataSection} from "./contextSections/types"
    import {trackContextSectionExpanded} from "../../utils/analytics/taskEditorEvents"

    const props = withDefaults(defineProps<{
        kind: string
        title: string
        subtitle: string
        sections: DataSection[]
        filterable?: boolean
        collapsible?: boolean
        isCollapsed?: boolean
        side?: "left" | "right"
        stacked?: boolean
        interactive?: boolean
        defaultCollapsedKeys?: string[]
    }>(), {
        filterable: false,
        collapsible: false,
        isCollapsed: false,
        side: "left",
        stacked: false,
        interactive: true,
        defaultCollapsedKeys: () => [],
    })

    const emit = defineEmits<{(e: "toggle"): void; (e: "chip-activate", expr: string, sectionKey: string): void}>()

    const filter = ref("")
    const collapsed = ref(new Set<string>(props.defaultCollapsedKeys))

    const isFiltering = computed(() => filter.value.trim() !== "")

    const visibleSections = computed<DataSection[]>(() => {
        const q = filter.value.trim().toLowerCase()
        return props.sections
            .map(section => q
                ? {...section, chips: section.chips.filter(c => c.label.toLowerCase().includes(q) || (c.expr ?? "").toLowerCase().includes(q) || (c.detail ?? "").toLowerCase().includes(q))}
                : section)
            .filter(section => section.chips.length > 0)
    })

    function isExpanded(key: string) {
        return isFiltering.value || !collapsed.value.has(key)
    }

    function toggle(key: string) {
        if (isFiltering.value) return
        if (collapsed.value.has(key)) {
            collapsed.value.delete(key)
            trackContextSectionExpanded(`${props.kind}.${key}`)
        } else {
            collapsed.value.add(key)
        }
        collapsed.value = new Set(collapsed.value)
    }

    function chipCount(section: DataSection) {
        return new Set(section.chips.map(chip => chip.groupKey ?? chip.label)).size
    }

    function onDragStart(event: DragEvent, expr: string, sectionKey: string) {
        event.dataTransfer?.setData("text/plain", expr)
        event.dataTransfer?.setData(CHIP_DRAG_MIME, expr)
        event.dataTransfer?.setData(CHIP_SECTION_DRAG_MIME, sectionKey)
        if (event.dataTransfer) event.dataTransfer.effectAllowed = "copy"
    }
</script>

<style scoped>
    .task-edit-data {
        display: flex;
        flex-direction: column;
        min-height: 0;
        background: var(--ks-bg-base);
    }

    .task-edit-data-head {
        display: flex;
        align-items: flex-start;
        justify-content: space-between;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-3) var(--ks-spacing-2) var(--ks-spacing-2) var(--ks-spacing-3);
    }

    .task-edit-data-head-text {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-px);
        min-width: 0;
    }

    .task-edit-data-collapse {
        flex-shrink: 0;
    }

    .task-edit-data-rail {
        display: flex;
        flex-direction: column;
        align-items: center;
        gap: var(--ks-spacing-2);
        width: 100%;
        height: 100%;
        padding: var(--ks-spacing-3) 0;
        background: var(--ks-bg-base);
        border: none;
        cursor: pointer;
        color: var(--ks-text-secondary);
        transition: color 0.12s, background-color 0.12s;
    }

    .task-edit-data-rail:hover {
        color: var(--ks-text-primary);
        background: var(--ks-bg-hover);
    }

    .task-edit-data-rail-ico {
        display: flex;
        font-size: var(--ks-font-size-sm);
    }

    .task-edit-data-rail-label {
        writing-mode: vertical-rl;
        font-size: var(--ks-font-size-xs);
        font-weight: 600;
        text-transform: uppercase;
        letter-spacing: 0.04em;
    }

    @container (max-width: 760px) {
        .task-edit-data-rail {
            flex-direction: row;
            justify-content: space-between;
            height: auto;
            padding: var(--ks-spacing-2) var(--ks-spacing-3);
        }

        .task-edit-data-rail-ico {
            order: 1;
        }

        .task-edit-data-rail-label {
            writing-mode: horizontal-tb;
        }
    }

    .task-edit-data-title {
        font-size: var(--ks-font-size-sm);
        font-weight: 600;
        color: var(--ks-text-primary);
    }

    .task-edit-data-sub {
        font-size: var(--ks-font-size-xs);
        color: var(--ks-text-muted);
    }

    .task-edit-data-hint {
        margin: 0 var(--ks-spacing-3) var(--ks-spacing-2);
        font-size: var(--ks-font-size-xs);
        color: var(--ks-text-muted);
    }

    .task-edit-data-filter {
        position: relative;
        display: flex;
        align-items: center;
        margin: 0 var(--ks-spacing-3) var(--ks-spacing-2);
    }

    .task-edit-data-filter-ico {
        position: absolute;
        left: var(--ks-spacing-2);
        display: flex;
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-muted);
        pointer-events: none;
    }

    .task-edit-data-filter-input {
        width: 100%;
        padding: var(--ks-spacing-1) var(--ks-spacing-2) var(--ks-spacing-1) var(--ks-spacing-6);
        font-size: var(--ks-font-size-xs);
        color: var(--ks-text-primary);
        background: var(--ks-bg-surface);
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
        outline: none;

        &:focus {
            border-color: var(--ks-border-focus);
        }
    }

    .task-edit-data-scroll {
        flex: 1;
        min-height: 0;
        overflow-y: auto;
        padding: 0 var(--ks-spacing-2) var(--ks-spacing-3);
    }

    .task-edit-data-section-head {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-1);
        width: 100%;
        padding: var(--ks-spacing-2);
        background: transparent;
        border: none;
        cursor: pointer;
        color: var(--ks-text-secondary);
        font-size: var(--ks-font-size-xs);
        font-weight: 600;
        text-transform: uppercase;
        letter-spacing: 0.04em;
    }

    .task-edit-data-chevron {
        display: flex;
        font-size: var(--ks-font-size-xs);
        transition: transform 0.12s;
    }

    .task-edit-data-chevron--open {
        transform: rotate(90deg);
    }

    .task-edit-data-section-label {
        flex: 1;
        text-align: left;
    }

    .task-edit-data-count {
        font-family: var(--ks-font-family-mono);
        color: var(--ks-text-muted);
    }

    .task-edit-data-chips {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-1);
        padding: 0 var(--ks-spacing-1) var(--ks-spacing-2) var(--ks-spacing-5);
    }

    .task-edit-data-chip {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-1) var(--ks-spacing-2);
        background: var(--ks-bg-surface);
        border: 1px solid var(--ks-border-subtle);
        border-radius: var(--ks-radius-base);
        cursor: pointer;
        text-align: left;
        transition: border-color 0.12s, background-color 0.12s;

        &:hover {
            border-color: var(--ks-text-link);
            background: var(--ks-bg-tag-hover);
        }
    }

    .task-edit-data-chip--static {
        cursor: default;
    }

    .task-edit-data-chip--static:hover {
        border-color: var(--ks-border-subtle);
        background: var(--ks-bg-surface);
    }

    .task-edit-data-chip-label {
        min-width: 0;
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
        font-size: var(--ks-font-size-xs);
        font-family: var(--ks-font-family-mono);
        color: var(--ks-text-primary);
    }

    .task-edit-data-chip--link {
        text-decoration: none;
    }

    .task-edit-data-chip-detail {
        flex: 1;
        min-width: 0;
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
        text-align: right;
        font-size: var(--ks-font-size-xs);
        font-family: var(--ks-font-family-mono);
        color: var(--ks-text-muted);
    }

    .task-edit-data-chip-open {
        display: flex;
        flex-shrink: 0;
        font-size: var(--ks-font-size-xs);
        color: var(--ks-text-muted);
    }

    .task-edit-data-chip-type {
        flex-shrink: 0;
        font-size: var(--ks-font-size-xs);
        font-family: var(--ks-font-family-mono);
        color: var(--ks-text-muted);
        text-transform: uppercase;
    }

    .task-edit-data-empty {
        padding: var(--ks-spacing-4) var(--ks-spacing-2);
        font-size: var(--ks-font-size-xs);
        color: var(--ks-text-muted);
        text-align: center;
        margin: 0;
    }
</style>

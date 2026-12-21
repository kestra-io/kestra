<template>
    <div ref="wrapper" class="tabs-wrapper">
        <div v-if="!isMobile" class="tabs">
            <template v-for="element of tabs" :key="element.uid">
                <KsDivider v-if="element.button.divided" direction="vertical" data-test="editor-tabs-divider" />
                <KsTooltip
                    :content="element.button.disabled ? (element.button.disabledTooltip ?? element.button.label) : element.button.label"
                    placement="bottom"
                    :showAfter="500"
                >
                    <button
                        data-test="multi-panel-editor-tabs-set-tab-value"
                        :data-tab-id="element.uid"
                        :data-panel-state="panelState(element.uid)"
                        :aria-pressed="openTabs.includes(element.uid)"
                        :disabled="element.button.disabled"
                        @click="setTabValue(element.uid)"
                    >
                        <component class="tabs-icon" :is="element.button.icon" />
                        <span class="tab-label">{{ element.button.label }}</span>
                    </button>
                </KsTooltip>
            </template>
        </div>
        <KsDropdown
            data-test="multi-panel-editor-tabs-select-view-dropdown"
            v-else
            trigger="click"
            :hideOnClick="false"
            class="mobile-tabs-dropdown"
        >
            <KsButton data-test="multi-panel-editor-tabs-select-view">
                {{ $t("select view") }}
                <ChevronDown class="chevron" />
            </KsButton>
            <template #dropdown>
                <KsDropdownMenu>
                    <KsDropdownItem
                        data-test="multi-panel-editor-tabs-set-tab-value-item"
                        :data-tab-id="element.uid"
                        v-for="element of tabs"
                        :key="element.uid"
                        :disabled="element.button.disabled"
                        :divided="element.button.divided"
                        @click="setTabValue(element.uid)"
                    >
                        <span class="mobile-tab" :data-panel-state="panelState(element.uid)">
                            <component class="tabs-icon" :is="element.button.icon" />
                            <span class="tab-label">{{ element.button.label }}</span>
                            <Check v-if="shownTabs.includes(element.uid)" class="check-icon" />
                        </span>
                    </KsDropdownItem>
                </KsDropdownMenu>
            </template>
        </KsDropdown>
        <slot />
    </div>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {Tab} from "../utils/multiPanelTypes"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import Check from "vue-material-design-icons/Check.vue"
    import {EDITOR_HEADER_BREAKPOINTS, provideEditorHeaderWidth} from "../composables/useEditorHeaderWidth"

    const props = defineProps<{
        tabs: Tab[],
        openTabs: string[];
        shownTabs: string[];
    }>()

    const emit = defineEmits<{
        (e: "update:tabs", tabValue: string): void;
    }>()

    const wrapper = ref<HTMLElement>()
    const headerWidth = provideEditorHeaderWidth(wrapper)
    const isMobile = computed(() => headerWidth.value <= EDITOR_HEADER_BREAKPOINTS.tabsAsDropdown)

    function panelState(uid: string) {
        if (props.shownTabs.includes(uid)) return "shown"
        return props.openTabs.includes(uid) ? "hidden" : "closed"
    }

    function setTabValue(tabValue: string) {
        emit("update:tabs", tabValue)
    }
</script>

<style scoped>
    .tabs-wrapper {
        container: editor-header / inline-size;
        display: flex;
        align-items: center;
        justify-content: space-between;
        border-bottom: 1px solid var(--ks-border-default);
        background: var(--ks-bg-surface);
        overflow-x: auto;
        scrollbar-width: none;
    }

    .tabs {
        padding: var(--ks-spacing-2) var(--ks-spacing-4);
        display: flex;
        flex-wrap: wrap;
        align-items: center;
        gap: var(--ks-spacing-1);

        & > button {
            background: transparent;
            border: 1px solid transparent;
            border-radius: var(--ks-radius-base);
            padding: var(--ks-spacing-1) var(--ks-spacing-2);
            font-size: var(--ks-font-size-sm);
            white-space: nowrap;
            color: var(--ks-text-secondary);
            display: inline-flex;
            align-items: center;
            justify-content: center;
            transition: background-color var(--ks-duration-fast) var(--ks-ease-standard), color var(--ks-duration-fast) var(--ks-ease-standard), opacity var(--ks-duration-fast) var(--ks-ease-standard);
            gap: var(--ks-spacing-2);

            &:hover:not(:disabled, [data-panel-state=shown]) {
                background-color: var(--ks-bg-base);
            }

            &:disabled {
                opacity: 0.5;
                cursor: not-allowed;
            }

            &:not([data-panel-state=closed]) {
                color: var(--ks-text-link);
                opacity: 1;
            }

            &[data-panel-state=shown] {
                background-color: var(--ks-bg-panel-btn-shown);
            }
        }
    }

    .tabs-icon {
        font-size: var(--ks-font-size-lg);
        vertical-align: middle;
        flex-shrink: 0;
    }

    .mobile-tab {
        display: contents;

        &:not([data-panel-state=closed]) {
            color: var(--ks-text-link);
        }
    }

    .mobile-tabs-dropdown {
        padding: var(--ks-spacing-2) var(--ks-spacing-4);

        .chevron {
            margin-left: var(--ks-spacing-1);
            display: inline-flex;
            align-items: center;
        }
    }

    @container editor-header (max-width: 950px) {
        .tabs .tab-label {
            display: none;
        }

        .tabs {
            gap: var(--ks-spacing-1);
            padding: var(--ks-spacing-2);
        }

        .tabs > button {
            padding: var(--ks-spacing-2);
            gap: 0;
            aspect-ratio: 1 / 1;
        }
    }
</style>

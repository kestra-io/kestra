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
                        :class="{active: openTabs.includes(element.uid)}"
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
            v-else
            trigger="click"
            :hideOnClick="false"
            class="mobile-tabs-dropdown"
        >
            <KsButton>
                {{ $t("select view") }}
                <ChevronDown class="chevron" />
            </KsButton>
            <template #dropdown>
                <KsDropdownMenu>
                    <KsDropdownItem
                        v-for="element of tabs"
                        :key="element.uid"
                        :class="{active: openTabs.includes(element.uid)}"
                        :disabled="element.button.disabled"
                        :divided="element.button.divided"
                        @click="setTabValue(element.uid)"
                    >
                        <component class="tabs-icon" :is="element.button.icon" />
                        <span class="tab-label">{{ element.button.label }}</span>
                        <Check v-if="openTabs.includes(element.uid)" class="check-icon" />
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

    defineProps<{
        tabs: Tab[],
        openTabs: string[];
    }>()

    const emit = defineEmits<{
        (e: "update:tabs", tabValue: string): void;
    }>()

    const wrapper = ref<HTMLElement>()
    const headerWidth = provideEditorHeaderWidth(wrapper)
    const isMobile = computed(() => headerWidth.value <= EDITOR_HEADER_BREAKPOINTS.tabsAsDropdown)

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

            &:hover:not(:disabled) {
                background-color: var(--ks-bg-base);
            }

            &:disabled {
                opacity: 0.5;
                cursor: not-allowed;
            }

            &.active {
                background-color: var(--ks-btn-secondary-bg-active);
                color: var(--ks-text-link);
                opacity: 1;
            }
        }
    }

    .tabs-icon {
        font-size: var(--ks-font-size-lg);
        vertical-align: middle;
        flex-shrink: 0;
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

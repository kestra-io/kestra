<template>
    <ElDropdown
        ref="dropdown"
        :persistent="false"
        :popperOptions="POPPER_OPTIONS"
        v-bind="$attrs"
    >
        <template v-if="$slots.default" #default>
            <slot />
        </template>
        <template v-if="$slots.dropdown" #dropdown>
            <slot name="dropdown" />
        </template>
    </ElDropdown>
</template>

<script setup lang="ts">
    import {ref, watchPostEffect, type ExtractPublicPropTypes, type HTMLAttributes} from "vue"
    import {ElDropdown, dropdownProps, type DropdownInstance} from "element-plus"
    import type {NativeAttributes} from "../../../utils/nativeAttributes"

    defineOptions({inheritAttrs: false})

    const props = defineProps<{
        /** data-test of the main half of a split button. */
        mainButtonDataTest?: string
        /** data-test of the arrow half of a split button, the one that opens the menu. */
        caretButtonDataTest?: string
    } & /* @vue-ignore */ (NativeAttributes<ExtractPublicPropTypes<typeof dropdownProps> & HTMLAttributes> & {
        onCommand?: (command: never) => void
        onVisibleChange?: (visible: boolean) => void
    })>()

    const POPPER_OPTIONS = {
        modifiers: [
            {name: "flip", options: {rootBoundary: "viewport", padding: 8}},
            {name: "preventOverflow", options: {rootBoundary: "viewport", padding: 8}},
        ],
    }

    defineSlots<{
        default?(): unknown
        dropdown?(): unknown
    }>()

    // Forward the underlying ElDropdown open/close controls so callers can dismiss the menu
    // programmatically — needed when the dropdown holds custom content (not KsDropdownItems,
    // which auto-close on click).
    const dropdown = ref<DropdownInstance>()
    defineExpose({
        handleOpen: () => dropdown.value?.handleOpen(),
        handleClose: () => dropdown.value?.handleClose(),
    })

    // Element Plus hands buttonProps to both halves of a split button, so a caller cannot name
    // them apart: name each half here, on the buttons ElDropdown keeps a reference to.
    type SplitButtonHalves = {
        referenceElementRef?: {$el?: Element}
        triggeringElementRef?: {$el?: Element}
    }

    function setDataTest(element: Element | undefined, name: string | undefined) {
        if (element instanceof HTMLElement && name) element.setAttribute("data-test", name)
    }

    watchPostEffect(() => {
        const halves = dropdown.value as unknown as SplitButtonHalves | undefined
        setDataTest(halves?.referenceElementRef?.$el, props.mainButtonDataTest)
        setDataTest(halves?.triggeringElementRef?.$el, props.caretButtonDataTest)
    })
</script>

<style lang="scss">
    @use '../../../assets/styles/el-ns';
    @use 'element-plus/theme-chalk/src/dropdown';
</style>

<style>
    .kel-dropdown {
        /* Element Plus draws the split-button divider as the border colour at half opacity, */
        /* which vanishes against every Kestra button fill; use the strong border token instead */

        & .kel-dropdown__caret-button.kel-button::before {
            background: var(--ks-border-strong);
            opacity: 1;
        }

        /* a primary button is filled, so use the lighter button-group divide colour instead */

        & .kel-dropdown__caret-button.kel-button--primary:not(.is-disabled)::before {
            background: var(--kel-button-divide-border-color);
        }

        /* Split-button halves are plain ElButtons without KsButton's .is-plain, so in dark mode Element Plus falls back to light hover/active fills. */

        html.dark & .kel-button-group > .kel-button:not(.kel-button--primary):not(.kel-button--success):not(.kel-button--warning):not(.kel-button--danger):not(.kel-button--info):not(.is-text):not(.is-link) {
            --kel-button-text-color: var(--ks-text-primary);
            --kel-button-border-color: var(--ks-btn-secondary-border-default);
            --kel-button-bg-color: var(--ks-btn-secondary-bg-default);
            --kel-button-hover-text-color: var(--ks-text-primary);
            --kel-button-hover-bg-color: var(--ks-btn-secondary-bg-hover);
            --kel-button-hover-border-color: var(--ks-btn-secondary-border-hover);
            --kel-button-active-text-color: var(--ks-text-primary);
            --kel-button-active-bg-color: var(--ks-btn-secondary-bg-active);
            --kel-button-active-border-color: var(--ks-btn-secondary-border-active);
            --kel-button-disabled-text-color: var(--ks-text-inactive);
            --kel-button-disabled-bg-color: var(--ks-btn-secondary-bg-inactive);
            --kel-button-disabled-border-color: var(--ks-btn-secondary-border-inactive);
        }
    }

    .kel-dropdown__popper {
        --kel-popper-border-radius: var(--ks-radius-base);
        --kel-dropdown-menuItem-hover-fill: var(--ks-bg-hover-elevated);
        --kel-dropdown-menuItem-hover-color: var(--ks-text-primary);
        background: var(--ks-bg-elevated);
        border: 1px solid var(--ks-border-strong);
        box-shadow: 0 8px 24px 0 var(--ks-shadow-elevated);
        font-size: var(--ks-font-size-xs);

        &.separator-m-0 .kel-dropdown-menu__item--divided {
            margin: 0;
        }

        & .m-dropdown-menu {
            display: flex;
            flex-direction: column;
            width: 20rem;
            padding: 0;
        }

        & .kel-dropdown-menu {
            background: transparent;
            border: 0;
            box-shadow: none;
            padding: var(--ks-spacing-1);

            & .kel-dropdown-menu__item + .kel-dropdown-menu__item {
                margin-top: var(--ks-spacing-1);
            }
        }

        & .kel-dropdown-menu__item {
            border-radius: var(--ks-radius-xs);
            display: flex;
            gap: var(--ks-spacing-2);

            & i {
                margin-right: 0;
            }

            &:not(.is-disabled) i {
                color: var(--ks-icon-muted);
            }

            &:not(.is-disabled):hover,
            &:not(.is-disabled):focus {
                background-color: var(--ks-bg-hover-elevated);
                outline: none;
                box-shadow: none;
            }

            &.is-danger:not(.is-disabled):hover,
            &.is-danger:not(.is-disabled):focus {
                background-color: var(--ks-dropdown-danger-bg, var(--ks-bg-error));
                color: var(--ks-dropdown-danger-color, var(--ks-text-error));

                & i {
                    color: var(--ks-icon-error);
                }
            }

            & > a,
            & > button {
                color: inherit;
                text-decoration: none;
                background: transparent;
                border: 0;
                padding: 0;
                font: inherit;
                cursor: pointer;
            }
        }
    }
</style>

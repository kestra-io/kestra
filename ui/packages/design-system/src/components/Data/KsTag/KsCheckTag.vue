<template>
    <ElCheckTag
        v-bind="({...filteredProps(), ...$attrs} as CheckTagProps)"
        :class="[
            `kel-check-tag--${size}`,
            {'kel-check-tag--pill': pill, 'kel-check-tag--truncate': truncate},
        ]"
        @change="emit('change', $event)"
    >
        <template v-if="$slots.icon || $slots.default" #default>
            <span v-if="$slots.icon" class="kel-check-tag__icon">
                <slot name="icon" />
            </span>
            <span v-if="truncate" class="kel-check-tag__label"><slot /></span>
            <slot v-else />
        </template>
    </ElCheckTag>
</template>

<script setup lang="ts">
    import type {NativeAttributes} from "../../../utils/nativeAttributes"
    import type {HTMLAttributes} from "vue"
    import {ElCheckTag, type CheckTagProps} from "element-plus"

    import {useFilteredProps} from "../../../utils/filteredProps"

    defineOptions({inheritAttrs: false})

    const props = withDefaults(defineProps<{
        checked?: boolean
        disabled?: boolean
        size?: "large" | "default" | "small"
        pill?: boolean
        /** Clips a long label with an ellipsis instead of letting the tag outgrow its container. */
        truncate?: boolean
    } & /* @vue-ignore */ NativeAttributes<HTMLAttributes>>(), {
        size: "small",
        pill: false,
        truncate: false,
    })

    const emit = defineEmits<{
        change: [checked: boolean]
    }>()

    defineSlots<{
        default?(): unknown
        icon?(): unknown
    }>()

    const filteredProps = useFilteredProps(props, ["size", "pill", "truncate"])
</script>

<style lang="scss">
    @use '../../../assets/styles/el-ns';
    @use 'element-plus/theme-chalk/src/check-tag';
</style>

<style>
    .kel-check-tag {
        --kel-color-info-light-9: var(--ks-bg-tag);
        --kel-color-info-light-7: var(--ks-bg-tag-hover);
        --kel-color-info: var(--ks-text-secondary);
        --kel-color-primary-light-8: var(--ks-bg-tag-active);
        --kel-color-primary-light-7: var(--ks-bg-tag-active);
        --kel-color-primary: var(--ks-text-primary);
    }

    .kel-check-tag--small {
        --kel-font-size-base: var(--ks-font-size-xs);
        padding: 3px 8px;
    }

    .kel-check-tag--default {
        --kel-font-size-base: var(--ks-font-size-base);
        padding: 7px 15px;
    }

    .kel-check-tag--large {
        --kel-font-size-base: var(--ks-font-size-md);
        padding: 9px 18px;
    }

    .kel-check-tag__icon {
        display: inline-flex;
        align-items: center;
        justify-content: center;
        flex-shrink: 0;
        vertical-align: middle;
    }

    .kel-check-tag--truncate {
        min-width: 0;
        max-width: 100%;
        white-space: nowrap;
    }

    /* The label is clipped rather than the tag: an ellipsis does not render on the items of a flex tag such as a pill. */
    .kel-check-tag__label {
        display: inline-block;
        min-width: 0;
        max-width: 100%;
        overflow: hidden;
        text-overflow: ellipsis;
        vertical-align: bottom;
    }

    .kel-check-tag.is-disabled {
        --kel-color-info-light-9: var(--ks-bg-tag-inactive);
        --kel-color-primary-light-8: var(--ks-bg-tag-inactive);
    }

    .kel-check-tag.kel-check-tag--pill {
        display: inline-flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-2) var(--ks-spacing-4);
        border-radius: 999px;
        background-color: var(--ks-bg-surface);
        color: var(--ks-text-secondary);
        border: 1px solid transparent;

        &:hover:not(.is-disabled) {
            background-color: var(--ks-bg-active);
            border-color: var(--ks-border-focus);
        }

        &.is-checked {
            background-color: var(--ks-bg-active);
            border: 1px solid var(--ks-border-focus);
            color: var(--ks-text-primary);
        }

        &.is-disabled {
            cursor: not-allowed;
            opacity: 0.5;
        }
    }
</style>

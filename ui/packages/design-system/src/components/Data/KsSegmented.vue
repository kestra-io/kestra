<template>
    <ElSegmented
        ref="segmented"
        :modelValue="props.modelValue"
        @update:modelValue="(value: string | number | boolean) => emit('update:modelValue', value as T)"
        :class="[props.disabled ? 'is-disabled' : undefined, props.variant === 'neutral' ? 'ks-segmented-neutral' : undefined, {'ks-segmented-equal': props.equalWidth}]"
        v-bind="({...filteredProps(), ...$attrs} as SegmentedProps)"
        @change="(value: string | number | boolean) => emit('change', value as T)"
    >
        <template v-if="$slots.default" #default="scope">
            <slot v-bind="scope" />
        </template>
        <template v-else-if="hasIcons" #default="{item}">
            <span class="ks-segmented-item">
                <KsIcon v-if="iconOf(item)" :size="iconSize"><component :is="iconOf(item)" /></KsIcon>
                {{ labelOf(item) }}
            </span>
        </template>
    </ElSegmented>
</template>

<script setup lang="ts" generic="T extends string | number | boolean = string">
    import type {NativeAttributes} from "../../utils/nativeAttributes"
    import {computed, onMounted, useTemplateRef, watch, type Component, type ComponentPublicInstance, type HTMLAttributes} from "vue"
    import {ElSegmented, type SegmentedProps} from "element-plus"
    import KsIcon from "../Basic/KsIcon.vue"
    import {useFilteredProps} from "../../utils/filteredProps"

    defineOptions({inheritAttrs: false})

    type SegmentedObjectOption = {label: string; value: string | number | boolean; disabled?: boolean; icon?: Component}

    const props = defineProps<{
        modelValue?: T
        options?: Array<string | number | SegmentedObjectOption>
        size?: "large" | "default" | "small"
        disabled?: boolean
        block?: boolean
        variant?: "primary" | "neutral"
        /** Every item takes the width of the widest one, in a control that still shrink-wraps its content. */
        equalWidth?: boolean
    } & /* @vue-ignore */ NativeAttributes<HTMLAttributes>>()

    const emit = defineEmits<{
        "update:modelValue": [value: T]
        change: [value: T]
    }>()

    const segmented = useTemplateRef<ComponentPublicInstance>("segmented")

    /** Element Plus gives its items no attribute of their own. Lets a test choose one by its value, not its translated label. */
    function nameItems() {
        const items = (segmented.value?.$el as HTMLElement | undefined)?.querySelectorAll(".kel-segmented__item") ?? []
        items.forEach((item, index) => {
            const option = props.options?.[index]
            item.setAttribute("data-value", String(typeof option === "object" ? option.value : option))
        })
    }

    onMounted(nameItems)
    watch(() => props.options, nameItems, {flush: "post", deep: true})

    const filteredProps = useFilteredProps(props, ["variant", "equalWidth", "modelValue"])

    // Only take over the item rendering when an icon is actually in play, so options without one
    // keep Element Plus's own markup.
    const hasIcons = computed(() => (props.options ?? []).some(option => typeof option === "object" && option.icon))

    // Element Plus types its slot item as its own `Option`, which knows nothing of our `icon`.
    const asObjectOption = (item: unknown): SegmentedObjectOption | undefined =>
        (typeof item === "object" && item !== null ? item as SegmentedObjectOption : undefined)

    const iconOf = (item: unknown): Component | undefined => asObjectOption(item)?.icon

    const labelOf = (item: unknown): unknown => asObjectOption(item)?.label ?? item

    // Keep the icon proportional to the control it sits in, rather than one fixed size.
    const iconSize = computed(() => {
        switch (props.size) {
        case "large": return "base"
        case "small": return "xs"
        default: return "sm"
        }
    })
</script>

<style lang="scss">
    @use '../../assets/styles/el-ns';
    @use 'element-plus/theme-chalk/src/segmented';
</style>

<style>
    .el-segmented__item-selected {
        font-weight: 500;
    }

    .ks-segmented-item {
        display: inline-flex;
        align-items: center;
        gap: var(--ks-spacing-1);
    }

    /* In light theme --ks-bg-hover-elevated equals --ks-bg-base, so the track */
    /* background is invisible against the page; --ks-bg-elevated gives contrast. */

    html:not(.dark) .el-segmented,
    html:not(.dark) .kel-segmented {
        --el-fill-color-light: var(--ks-bg-elevated);
        --kel-fill-color-light: var(--ks-bg-elevated);
    }

    .kel-segmented.ks-segmented-neutral {
        --kel-segmented-bg-color: var(--ks-bg-elevated);
        --kel-segmented-color: var(--ks-text-secondary);
        --kel-segmented-item-selected-bg-color: var(--ks-bg-hover);
        --kel-segmented-item-selected-color: var(--ks-text-primary);

        & .kel-segmented__item {
            padding: var(--ks-spacing-1) var(--ks-spacing-3);
        }
    }

    .kel-segmented.ks-segmented-equal .kel-segmented__group {
        display: grid;
        grid-auto-flow: column;
        grid-auto-columns: 1fr;
    }

    html:not(.dark) .kel-segmented.ks-segmented-neutral {
        --kel-segmented-bg-color: var(--ks-bg-hover);
        --kel-segmented-item-selected-bg-color: var(--ks-bg-elevated);
    }

    .el-segmented.is-disabled .el-segmented__item-selected,
    .kel-segmented.is-disabled .kel-segmented__item-selected {
        background-color: var(--ks-bg-inactive);
    }

    .el-segmented.is-disabled .el-segmented__item.is-selected,
    .kel-segmented.is-disabled .kel-segmented__item.is-selected {
        color: var(--ks-text-secondary);
    }
</style>

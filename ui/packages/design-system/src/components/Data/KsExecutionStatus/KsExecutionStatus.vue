<template>
    <component
        :is="dot ? 'span' : 'button'"
        :type="dot ? undefined : 'button'"
        data-test="ks-execution-status"
        :data-value="status"
        :class="classes"
        :disabled="dot ? undefined : disabled"
        :role="dot ? 'img' : undefined"
        v-bind="forwardedAttrs"
    >
        <component
            v-if="icon && !dot"
            :is="statusIcon"
            class="ks-execution-status__icon"
        />
        <span class="ks-execution-status__text">
            <template v-if="$slots.title">
                <slot name="title" />
            </template>
            <template v-else>
                {{ displayText }}
            </template>
        </span>
    </component>
</template>

<script setup lang="ts">
    import type {NativeAttributes} from "../../../utils/nativeAttributes"
    import {computed, useAttrs, type HTMLAttributes} from "vue"
    import {EXECUTION_STATUSES, type ExecutionStatus} from "./types"
    import {enumLabel} from "../../../utils/string"

    defineOptions({inheritAttrs: false})

    const attrs = useAttrs()

    const props = withDefaults(defineProps<{
        status: ExecutionStatus;
        title?: string;
        icon?: boolean;
        size?: "large" | "default" | "small";
        glow?: boolean;
        clickable?: boolean;
        disabled?: boolean;
        dot?: boolean;
        iconOnly?: boolean;
    } & /* @vue-ignore */ NativeAttributes<HTMLAttributes>>(), {
        icon: true,
        size: "default",
        title: undefined,
        glow: false,
        clickable: false,
        disabled: false,
        dot: false,
        iconOnly: false,
    })

    defineSlots<{
        title?: unknown
    }>()

    const statusIcon = computed(() => {
        return EXECUTION_STATUSES[props.status]?.icon
    })

    const displayText = computed(() => {
        return props.title ?? enumLabel(props.status)
    })

    // Built from the status name, so the token lint cannot see them: KsExecutionStatus.test.ts checks both exist.
    const statusColor = computed(() => `var(--ks-status-${props.status.toLowerCase()})`)
    const statusBackground = computed(() => `var(--ks-status-background-${props.status.toLowerCase()})`)

    const forwardedAttrs = computed(() => ({
        ...(props.dot || props.iconOnly ? {"aria-label": displayText.value} : {}),
        ...Object.fromEntries(Object.entries(attrs).filter(([, value]) => value !== undefined)),
    }))

    const classes = computed(() => [
        "ks-execution-status",
        props.status?.toLowerCase() && `ks-execution-status--${props.status.toLowerCase()}`,
        props.size !== "default" && `ks-execution-status--${props.size}`,
        props.dot && "ks-execution-status--dot",
        props.iconOnly && !props.dot && "ks-execution-status--icon-only",
        props.glow && "ks-execution-status--glow",
        props.clickable && !props.disabled && "ks-execution-status--clickable",
    ].filter(Boolean))
</script>

<style scoped>
.ks-execution-status {
    display: inline-flex;
    justify-content: center;
    align-items: center;
    line-height: 1;
    white-space: nowrap;
    text-align: center;
    box-sizing: border-box;
    outline: none;
    margin: 0;
    transition: background-color var(--ks-duration-fast) var(--ks-ease-standard), color var(--ks-duration-fast) var(--ks-ease-standard), box-shadow var(--ks-duration-fast) var(--ks-ease-standard);
    font-weight: 500;
    user-select: none;
    vertical-align: middle;
    appearance: none;
    border: none;
    border-radius: var(--ks-radius-sm);
    background: var(--ks-bg-badge);
    color: v-bind(statusColor);
    background-color: v-bind(statusBackground);
    font-family: inherit;
    height: 2rem;
    padding: 0.5rem 0.9375rem;
    font-size: var(--ks-font-size-sm);
    gap: 0.375rem;

    & .ks-execution-status__icon {
        display: inline-flex;
        align-items: center;
        font-size: var(--ks-font-size-xl);
    }

    & .ks-execution-status__text {
        display: inline-flex;
        align-items: center;
    }

    &::-moz-focus-inner {
        border: 0;
    }

    &.ks-execution-status--large {
        height: 2.5rem;
        padding: 0.75rem 1.1875rem;
        font-size: var(--ks-font-size-sm);
        gap: 0.5rem;
    }

    &.ks-execution-status--small {
        height: 1.5rem;
        padding: 0 var(--ks-spacing-2);
        font-size: var(--ks-font-size-xs);
        gap: 0.25rem;
    }

    &.ks-execution-status--icon-only {
        padding-inline: var(--ks-spacing-2);

        & .ks-execution-status__text {
            display: none;
        }
    }

    &.ks-execution-status--dot {
        position: relative;
        width: 0.625rem;
        height: 0.625rem;
        padding: 0;
        border-radius: 50%;
        background-color: currentColor;
        pointer-events: none;

        & .ks-execution-status__text {
            display: none;
        }
    }

    /* The CSS reset (_reboot.css) puts `cursor: pointer` on `[type="button"]:not(:disabled)`, which ties
       with this scoped block's `.ks-execution-status[data-v-hash]` at (0,2,0) and wins on source
       order — so the badge advertised a click it does not handle. The extra `:not()` breaks the
       tie. `inherit` rather than `default`: a badge is often the target inside a clickable row,
       and pinning `default` would leave a dead patch in the middle of it. */

    &:not(.ks-execution-status--clickable) {
        cursor: inherit;
    }

    &.ks-execution-status--clickable {
        cursor: pointer;

        &:hover,
        &:focus-visible {
            box-shadow: inset 0 0 0 1px currentColor;
        }
    }

    &.ks-execution-status--glow {
        box-shadow: 0 9.85px 29.54px 0 v-bind(statusBackground);
    }

    &.ks-execution-status--glow.ks-execution-status--clickable {
        &:hover,
        &:focus-visible {
            box-shadow: inset 0 0 0 1px currentColor, 0 9.85px 29.54px 0 v-bind(statusBackground);
        }
    }
}
</style>

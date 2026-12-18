<template>
    <div class="ks-radio-card-group" role="radiogroup" :aria-label="ariaLabel">
        <template v-for="option in options" :key="`${typeof option.value}:${option.value}`">
            <label
                class="card"
                :class="{selected: modelValue === option.value, disabled: option.disabled, open: isOpen(option)}"
            >
                <input
                    :checked="modelValue === option.value"
                    type="radio"
                    :name="name"
                    :value="option.value"
                    :disabled="option.disabled"
                    @change="select(option.value)"
                >
                <span class="title">{{ option.label }}</span>
                <component
                    :is="option.icon"
                    v-if="option.icon"
                    :size="16"
                    class="icon"
                />
                <span v-if="option.hint" class="hint">{{ option.hint }}</span>
            </label>
            <div v-if="isOpen(option)" class="detail">
                <slot name="detail" :option="option" />
            </div>
        </template>
    </div>
</template>

<script setup lang="ts" generic="T extends string | number | boolean = string">
    import {Comment, Fragment, useId, type Component, type VNode} from "vue"

    type Option = {value: T; label: string}

    const props = defineProps<{
        modelValue?: T
        options: {
            value: T
            label: string
            hint?: string
            disabled?: boolean
            icon?: Component
        }[]
        ariaLabel?: string
    }>()

    const slots = defineSlots<{detail?: (props: {option: Option}) => VNode[]}>()

    const emit = defineEmits<{
        "update:modelValue": [value: T]
        change: [value: T]
    }>()

    function select(value: T) {
        emit("update:modelValue", value)
        emit("change", value)
    }

    const name = useId()

    function rendersSomething(nodes: VNode[]): boolean {
        return nodes.some(node => node.type !== Comment
            && (node.type !== Fragment || rendersSomething(node.children as VNode[])))
    }

    /** The detail hangs under the selected card, joined to it, when the slot has something for that option. */
    function isOpen(option: Option) {
        return props.modelValue === option.value && rendersSomething(slots.detail?.({option}) ?? [])
    }
</script>

<style scoped>
    .ks-radio-card-group {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-2);
        width: 100%;

        & .card {
            display: flex;
            align-items: center;
            gap: var(--ks-spacing-4);
            padding: var(--ks-spacing-2) var(--ks-spacing-4);
            border: 1px solid var(--ks-border-default);
            border-radius: var(--ks-radius-lg);
            background: var(--ks-bg-inactive);
            color: var(--ks-text-primary);
            cursor: pointer;
            transition: border-color var(--ks-duration-fast) var(--ks-ease-standard), background-color var(--ks-duration-fast) var(--ks-ease-standard);

            & input[type="radio"] {
                appearance: none;
                -webkit-appearance: none;
                flex-shrink: 0;
                display: grid;
                place-content: center;
                width: 1.25rem;
                height: 1.25rem;
                margin: 0;
                border: 2px solid var(--ks-border-strong);
                border-radius: 50%;
                background: transparent;
                cursor: pointer;
                transition: border-color 0.15s ease;

                &::after {
                    content: "";
                    width: 0.625rem;
                    height: 0.625rem;
                    border-radius: 50%;
                    background: var(--ks-toggle-active);
                    transform: scale(0);
                    transition: transform 0.15s ease;
                }

                &:checked {
                    border-color: var(--ks-toggle-active);

                    &::after {
                        transform: scale(1);
                    }
                }

                &:focus-visible {
                    outline: 2px solid var(--ks-border-focus);
                    outline-offset: 2px;
                }
            }

            & .title {
                display: inline-flex;
                align-items: center;
                gap: var(--ks-spacing-2);
                font-size: var(--ks-font-size-sm);
                color: var(--ks-text-primary);
            }

            & .icon {
                flex-shrink: 0;
            }

            & .hint {
                margin-left: auto;
                font-size: var(--ks-font-size-sm);
                color: var(--ks-text-secondary);
                text-align: right;
            }

            &.selected {
                border-color: var(--ks-border-strong);
                background: var(--ks-bg-active);
            }

            &.open {
                border-bottom-right-radius: 0;
                border-bottom-left-radius: 0;
            }

            &.disabled {
                opacity: 0.4;
                cursor: not-allowed;

                & input[type="radio"] {
                    cursor: not-allowed;
                }
            }

            &:hover:not(.selected):not(.disabled) {
                border-color: var(--ks-border-strong);
            }
        }

        & .detail {
            display: flex;
            flex-direction: column;
            gap: var(--ks-spacing-3);
            margin-top: calc(-1 * var(--ks-spacing-2));
            padding: var(--ks-spacing-4);
            border: 1px solid var(--ks-border-strong);
            border-top: 0;
            border-radius: 0 0 var(--ks-radius-lg) var(--ks-radius-lg);
        }
    }
</style>

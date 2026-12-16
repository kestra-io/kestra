<template>
    <div class="radio">
        <div class="option" data-test="filter-radio-default" :class="{selected: selectedOption === 'ALL'}" @click="selectOption('ALL')">
            <div class="content">
                <span class="title">{{ allLabel ?? $t("filter.hierarchy.all") }}</span>
                <span class="desc">{{ allDescription ?? $t("filter.show default") }}</span>
            </div>
            <KsRadio data-test="filter-radio-selected-option-radio" :modelValue="selectedOption" :value="'ALL'" label="" />
        </div>

        <div
            v-for="option in options"
            :key="option.value"
            :data-test="`filter-radio-${option.value}`"
            class="option"
            :class="{selected: selectedOption === option.value}"
            @click="selectOption(option.value)"
        >
            <div class="content">
                <span class="title">{{ option.label }}</span>
                <span v-if="option.description" class="desc">{{ option.description }}</span>
            </div>
            <KsRadio data-test="filter-radio-selected-option-radio-2" :modelValue="selectedOption" :value="option.value" label="" />
        </div>
    </div>
</template>

<script setup lang="ts">
    import {ref, watch} from "vue"
    import type {FilterValue} from "../utils/filterTypes"

    const props = defineProps<{
        modelValue: string;
        options: FilterValue[];
        allLabel?: string;
        allDescription?: string;
    }>()

    const emits = defineEmits<{
        "update:modelValue": [value: string];
    }>()

    const selectedOption = ref(props.modelValue)

    watch(() => props.modelValue, (newValue) => {
        selectedOption.value = newValue
    })

    const selectOption = (option: string) => {
        selectedOption.value = option
        emits("update:modelValue", option)
    }
</script>

<style scoped>
.radio {
    padding: 1rem;
    display: flex;
    flex-direction: column;
    gap: 0.35rem;

    & .option {
        cursor: pointer;
        transition: background-color 0.2s;
        padding: 0.25rem 0.75rem;
        padding-right: 4px;
        border-radius: var(--ks-radius-base);
        border: 1px solid var(--ks-border-default);
        display: flex;
        align-items: center;
        justify-content: space-between;

        &.selected {
            border-color: var(--ks-text-link);
        }

        &:hover {
            background-color: var(--ks-bg-hover-elevated);
        }

        & :deep(.kel-radio) {
            margin-right: 0;
            height: 2.5rem;

            & .kel-radio__inner {
                width: 1.15rem;
                height: 1.15rem;
                border: 0.125rem solid var(--ks-text-link);
                background: transparent;

                &::after {
                    width: 0.5rem;
                    height: 0.5rem;
                    background-color: var(--ks-text-link);
                }
            }

            &.is-checked {
                & .kel-radio__label {
                    color: var(--ks-text-link);
                }

                & .kel-radio__inner {
                    border-color: var(--ks-text-link);
                    background: transparent;
                }
            }

            &:hover {
                & .kel-radio__label {
                    color: var(--ks-text-link);
                }

                & .kel-radio__inner {
                    border-color: var(--ks-text-link);
                }
            }
        }

        & .content {
            display: flex;
            flex-direction: column;
            flex: 1;
            padding-right: .5rem;

            & .title {
                font-size: var(--ks-font-size-sm);
                font-weight: 500;
                color: var(--ks-text-primary);
            }

            & .desc {
                font-size: var(--ks-font-size-xs);
                color: var(--ks-text-dim);
                line-height: 1.4;
            }
        }
    }
}
</style>

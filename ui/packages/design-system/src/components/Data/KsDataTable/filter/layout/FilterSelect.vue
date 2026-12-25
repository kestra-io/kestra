<template>
    <div class="select-panel">
        <TimeRangeSwitch
            v-if="filterKey?.key === 'timeRange' || filterKey?.valueType === 'time-range'"
            v-model="local.timeRangeMode"
        />

        <div v-if="local.timeRangeMode === 'predefined'" class="section">
            <KsSelect
                data-test="filter-select-local-select"
                v-model="local.value"
                :placeholder="placeholder ?? $t('filter.select_option')"
                :showArrow="false"
                :filterable="filterKey?.allowCustomValue"
                :allowCreate="filterKey?.allowCustomValue"
                :defaultFirstOption="filterKey?.allowCustomValue && !options.length"
                :remote="filterKey?.allowCustomValue"
                remoteShowSuffix
                :remoteMethod="(search: string) => emit('update:search', search)"
            >
                <template #label="{value}">
                    {{ options.find(opt => opt.value === value)?.label ?? value }}
                </template>
                <KsOption
                    v-for="option in options"
                    :key="option.value"
                    :label="option.label"
                    :value="option.value"
                >
                    <span class="option-content">
                        <span
                            v-if="option.color"
                            class="color-dot"
                            :style="{backgroundColor: option.color}"
                        />
                        {{ option.label }}
                        <KsText v-if="option.description" type="secondary" size="small">{{ option.description }}</KsText>
                        <KsBadge
                            v-if="option.count !== undefined"
                            :value="formatCount(option.count!)"
                            type="neutral"
                            inline
                        />
                    </span>
                </KsOption>
            </KsSelect>
        </div>

        <div v-else class="section">
            <div class="date-field">
                <label class="form-label">{{ $t("filter.start_date") }}</label>
                <KsDatePicker
                    data-test="filter-select-start-date-value-date"
                    v-model="local.startDateValue"
                    type="datetime"
                    :disabledDate="isAfterEndDate"
                    :placeholder="$t('filter.select_start_date')"
                />
            </div>
            <div class="date-field">
                <label class="form-label">{{ $t("filter.end_date") }}</label>
                <KsDatePicker
                    data-test="filter-select-end-date-value-date"
                    v-model="local.endDateValue"
                    type="datetime"
                    :defaultTime="endDateDefaultTime"
                    :disabledDate="isBeforeStartDate"
                    :placeholder="$t('filter.select_end_date')"
                />
            </div>
        </div>

        <div v-if="filterKey?.dateFilterOptions?.length" class="section date-filter-section">
            <label class="form-label">{{ $t("filter.timeRange.applyTo") }}</label>
            <div class="date-filter-options">
                <button
                    data-test="filter-select-date-filter-mode"
                    v-for="opt in filterKey.dateFilterOptions"
                    :key="opt.value"
                    class="date-filter-option"
                    :class="{active: local.dateFilterMode === opt.value}"
                    type="button"
                    @click.stop="local.dateFilterMode = opt.value"
                >
                    {{ opt.label }}
                </button>
            </div>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {reactive, toRefs, watchEffect} from "vue"
    import TimeRangeSwitch from "./TimeRangeSwitch.vue"
    import type {DateFilterOption, FilterValue} from "../utils/filterTypes"
    import {formatCount} from "../utils/helpers"

    const props = defineProps<{
        label?: string;
        modelValue: string;
        placeholder?: string;
        filterKey?: {key: string; valueType?: string; allowCustomValue?: boolean; dateFilterOptions?: DateFilterOption[]};
        endDateValue?: Date | null;
        startDateValue?: Date | null;
        timeRangeMode?: "predefined" | "custom";
        dateFilterMode?: string;
        options: FilterValue[];
    }>()

    const emit = defineEmits<{
        "update:modelValue": [value: string];
        "update:endDateValue": [date: Date | null];
        "update:startDateValue": [date: Date | null];
        "update:timeRangeMode": [mode: "predefined" | "custom"];
        "update:dateFilterMode": [mode: string];
        "update:search": [search: string];
    }>()

    const {modelValue, timeRangeMode, startDateValue, endDateValue, dateFilterMode} = toRefs(props)

    // The day panels only offer days that keep start <= end; the same-day time case is caught by the
    // caller before it reaches the API.
    const startOfDay = (date: Date) => new Date(date.getFullYear(), date.getMonth(), date.getDate())

    const isAfterEndDate = (date: Date) =>
        local.endDateValue ? startOfDay(date) > startOfDay(local.endDateValue) : false

    const isBeforeStartDate = (date: Date) =>
        local.startDateValue ? startOfDay(date) < startOfDay(local.startDateValue) : false

    // Without a default time, picking a day in the end date panel pre-fills 00:00:00, which excludes the whole selected day; default the time part to now so picking today covers up to the current time.
    const endDateDefaultTime = new Date()

    const local = reactive({
        value: modelValue.value,
        endDateValue: endDateValue.value,
        startDateValue: startDateValue.value,
        timeRangeMode: timeRangeMode.value ?? "predefined",
        dateFilterMode: dateFilterMode.value ?? props.filterKey?.dateFilterOptions?.[0]?.value ?? "",
    })

    watchEffect(() => {
        local.value = modelValue.value
        local.endDateValue = endDateValue.value ?? null
        local.startDateValue = startDateValue.value ?? null
        local.timeRangeMode = timeRangeMode.value ?? "predefined"
        if (dateFilterMode.value !== undefined) {
            local.dateFilterMode = dateFilterMode.value
        }
    })

    watchEffect(() => {
        emit("update:modelValue", local.value)
        emit("update:timeRangeMode", local.timeRangeMode)
        emit("update:endDateValue", local.endDateValue ?? null)
        emit("update:startDateValue", local.startDateValue ?? null)
        emit("update:dateFilterMode", local.dateFilterMode)
    })
</script>

<style scoped>
.select-panel {
    & .section {
        padding: 1rem;

        & .date-field {
            &:not(:last-child) {
                margin-bottom: 0.5rem;
            }

            & .form-label {
                display: block;
                color: var(--ks-text-secondary);
                font-size: var(--ks-font-size-xs);
                font-weight: 500;
                margin-bottom: 0.25rem;
            }
        }
    }

    & .date-filter-section {
        border-top: 1px solid var(--ks-border-default);
        padding-top: 0.75rem;

        & .form-label {
            display: block;
            color: var(--ks-text-secondary);
            font-size: var(--ks-font-size-xs);
            font-weight: 500;
            margin-bottom: 0.5rem;
        }

        & .date-filter-options {
            display: flex;
            gap: 0.25rem;
            flex-wrap: wrap;
        }

        & .date-filter-option {
            background: var(--ks-bg-surface);
            border: 1px solid var(--ks-border-default);
            border-radius: var(--ks-radius-sm);
            color: var(--ks-text-primary);
            cursor: pointer;
            font-size: var(--ks-font-size-xs);
            font-weight: 500;
            padding: 4px 10px;
            transition: background 0.15s, border-color 0.15s;

            &:hover {
                background: var(--ks-bg-hover);
            }

            &.active {
                background: var(--ks-bg-tag-active);
                border-color: var(--ks-border-focus);
                color: var(--ks-text-link);
            }
        }
    }
}

:deep(.kel-date-editor) {
    & .kel-input__prefix .kel-input__icon {
        color: var(--ks-text-dim);
        font-size: var(--ks-font-size-base);
    }
}

.kel-select-dropdown__item {
    font-size: var(--ks-font-size-sm);
}

.option-content {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);

    & .color-dot {
        display: inline-block;
        width: 10px;
        height: 10px;
        border-radius: 50%;
        flex-shrink: 0;
    }
}
</style>

<template>
    <KsTooltip :disabled="tooltip === undefined" :content="tooltip">
        <KsSelect
            data-test="date-select"
            :modelValue="value"
            :placeholder="placeholder"
            @change="emit('change', $event)"
            :clearable="clearable"
        >
            <template #prefix>
                <ClockOutline />
            </template>
            <KsOption
                v-for="preset in options"
                :key="preset.value"
                data-test="date-select-option"
                :data-value="preset.value"
                :label="$t(preset.label)"
                :value="preset.value"
            />
        </KsSelect>
    </KsTooltip>
</template>

<script setup lang="ts">
    import ClockOutline from "vue-material-design-icons/ClockOutline.vue"

    interface Option {
        value?: string;
        label: string;
    }

    defineProps<{
        placeholder?: string,
        value?: string,
        options: Option[],
        tooltip?: string,
        clearable?: boolean
    }>()

    const emit = defineEmits<{
        (e: "change", value: string | undefined): void
    }>()
</script>

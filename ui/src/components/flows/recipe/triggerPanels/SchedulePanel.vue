<template>
    <KsForm class="schedule-panel" labelPosition="top" @submit.prevent>
        <KsFormItem data-test="schedule-panel-recipe-schedule-frequency-field" :label="$t('recipe.schedule.frequency')">
            <KsSegmented
                v-model="selectedFrequency"
                :options="frequencyOptions"
                data-test="recipe-frequency-segmented"
            />
        </KsFormItem>

        <KsFormItem data-test="schedule-panel-recipe-schedule-cron-field" :label="$t('recipe.schedule.cron')">
            <KsInput
                v-model="cron"
                class="cron-input"
                :placeholder="DEFAULT_CRON"
                data-test="recipe-cron-input"
            />
            <span v-if="cronHint" class="hint">{{ cronHint }}</span>
        </KsFormItem>

        <KsFormItem data-test="schedule-panel-recipe-schedule-timezone-field" :label="$t('recipe.schedule.timezone')">
            <KsSelect
                v-model="timezone"
                filterable
                clearable
                :placeholder="$t('recipe.schedule.timezone_placeholder')"
                data-test="recipe-timezone-select"
            >
                <KsOption
                    v-for="tz in timezones"
                    :key="tz"
                    :label="tz"
                    :value="tz"
                />
            </KsSelect>
        </KsFormItem>
    </KsForm>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {useI18n} from "vue-i18n"
    import {DEFAULT_CRON} from "../../../../utils/recipeToYaml"
    import {timeZones} from "../../../../utils/timeZones"

    const cron = defineModel<string>("cron", {required: true})
    const timezone = defineModel<string>("timezone")

    const {t} = useI18n()

    const FREQUENCY_CRONS: Record<string, string> = {
        daily: DEFAULT_CRON,
        hourly: "0 * * * *",
        weekly: "0 9 * * 1",
    }

    const frequencyOptions = computed(() => [
        {label: t("recipe.schedule.daily"), value: "daily"},
        {label: t("recipe.schedule.hourly"), value: "hourly"},
        {label: t("recipe.schedule.weekly"), value: "weekly"},
        {label: t("recipe.schedule.custom"), value: "custom"},
    ])

    // Picking Custom over a preset cron changes no cron, so the choice is kept here.
    const customPicked = ref(false)

    const selectedFrequency = computed({
        get() {
            if (customPicked.value) return "custom"
            for (const [key, candidate] of Object.entries(FREQUENCY_CRONS)) {
                if (cron.value === candidate) return key
            }
            return "custom"
        },
        set(value: string) {
            customPicked.value = value === "custom"
            if (value !== "custom" && FREQUENCY_CRONS[value]) {
                cron.value = FREQUENCY_CRONS[value]
            }
        },
    })

    const cronHint = computed(() => {
        const hints: Record<string, string> = {
            daily: t("recipe.schedule.daily_hint"),
            hourly: t("recipe.schedule.hourly_hint"),
            weekly: t("recipe.schedule.weekly_hint"),
        }
        return hints[selectedFrequency.value] ?? ""
    })

    const timezones = timeZones()
</script>

<style scoped>
    .schedule-panel {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
    }

    .cron-input {
        font-family: var(--ks-font-family-mono, monospace);
    }

    .hint {
        display: block;
        margin-top: var(--ks-spacing-1);
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);
    }
</style>

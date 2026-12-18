<template>
    <KsPopover data-test="log-display-settings-popover" placement="bottom-end" trigger="click" :title="$t('display_settings')" width="300">
        <template #reference>
            <KsButton data-test="log-display-settings" square type="default" size="default" :icon="Cog" :aria-label="$t('display_settings')" />
        </template>
        <template #default>
            <div class="log-display-settings">
                <div class="row row--stack">
                    <span class="row-label">{{ $t('density') }}</span>
                    <KsSegmented data-test="log-display-settings-logs-density-segmented" v-model="logsDensity" :options="densityOptions" block class="density-segmented" />
                </div>
                <div class="row">
                    <span class="row-label">{{ $t('font size') }}</span>
                    <KsInputNumber data-test="log-display-settings-logs-font-size-input" v-model="logsFontSize" :min="10" :max="24" :step="1" controlsPosition="right" class="row-number" />
                </div>
                <div class="row">
                    <span class="row-label">{{ $t('pretty_json') }}</span>
                    <KsSwitch data-test="log-display-settings-logs-pretty-json-switch" v-model="logsPrettyJson" />
                </div>
                <div class="row">
                    <span class="row-label">{{ $t('expand_by_default') }}</span>
                    <KsSwitch data-test="log-display-settings-logs-expand-by-default-switch" v-model="logsExpandByDefault" :disabled="!logsPrettyJson" />
                </div>
                <div class="row">
                    <span class="row-label">{{ $t('body_line_clamp') }}</span>
                    <div class="clamp-control">
                        <KsInputNumber
                            data-test="log-display-settings-clamp-model-input"
                            v-model="clampModel"
                            :disabled="!clampEnabled"
                            :min="1"
                            :max="50"
                            :step="1"
                            controlsPosition="right"
                            class="row-number"
                        />
                        <KsSwitch data-test="log-display-settings-clamp-enabled-switch" v-model="clampEnabled" />
                    </div>
                </div>
            </div>
        </template>
    </KsPopover>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {useI18n} from "vue-i18n"
    import Cog from "vue-material-design-icons/Cog.vue"
    import {logsFontSize, logsDensity, logsBodyClamp, logsPrettyJson, logsExpandByDefault} from "../../composables/useLogDisplay"

    const {t} = useI18n()

    const densityOptions = computed(() => [
        {label: t("density_compact"), value: "compact"},
        {label: t("density_normal"), value: "normal"},
        {label: t("density_expanded"), value: "expanded"},
    ])

    const lastClampValue = ref(logsBodyClamp.value > 0 ? logsBodyClamp.value : 5)

    const clampEnabled = computed({
        get: () => logsBodyClamp.value > 0,
        set: (value: boolean) => {
            logsBodyClamp.value = value ? (lastClampValue.value || 5) : 0
        },
    })

    const clampModel = computed({
        get: () => (clampEnabled.value ? logsBodyClamp.value : lastClampValue.value),
        set: (val: number | null | undefined) => {
            if (val == null || val < 1) return
            lastClampValue.value = val
            logsBodyClamp.value = val
        },
    })
</script>

<style scoped>
    .log-display-settings {
        display: flex;
        flex-direction: column;
    }

    .row {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: var(--ks-spacing-4);
        padding: var(--ks-spacing-2) 0;

        & + .row {
            border-top: 1px solid var(--ks-border-subtle);
        }
    }

    .row--stack {
        flex-direction: column;
        align-items: stretch;
        gap: var(--ks-spacing-2);
    }

    .density-segmented {
        width: 100%;
    }

    .row-label {
        color: var(--ks-text-primary);
        font-size: var(--ks-font-size-sm);
    }

    .row-number {
        width: 88px;
    }

    .clamp-control {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
    }
</style>

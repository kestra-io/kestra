<template>
    <div class="ks-setting-row" :class="{'ks-setting-row--stacked': stacked}">
        <div class="ks-setting-row__info">
            <KsText tag="div" class="ks-setting-row__label">
                <span v-if="required" class="ks-setting-row__required">*</span>{{ label }}
            </KsText>
            <KsText v-if="description || $slots.description" tag="div" size="small" class="ks-setting-row__description">
                <slot name="description">{{ description }}</slot>
            </KsText>
        </div>
        <div class="ks-setting-row__control">
            <slot />
        </div>
    </div>
</template>

<script setup lang="ts">
    import type {HTMLAttributes} from "vue"
    import type {NativeAttributes} from "../../../utils/nativeAttributes"
    import KsText from "../../Basic/KsText.vue"

    interface KsSettingRowProps {
        label: string
        description?: string
        stacked?: boolean
        required?: boolean
    }

    defineProps<KsSettingRowProps & /* @vue-ignore */ Omit<NativeAttributes<HTMLAttributes>, keyof KsSettingRowProps>>()

    defineSlots<{
        default?(): unknown
        description?(): unknown
    }>()
</script>

<style>
    .ks-setting-row {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: var(--ks-spacing-4);
        padding: var(--ks-spacing-4);

        &:not(:last-child) {
            border-bottom: 1px solid var(--ks-border-default);
        }

        & .ks-setting-row__info {
            display: flex;
            flex-direction: column;
            align-items: flex-start;
            gap: var(--ks-spacing-1);
            min-width: 0;
        }

        & .ks-setting-row__label {
            align-self: flex-start;
            font-weight: 600;
            color: var(--ks-text-primary);
        }

        & .ks-setting-row__required {
            margin-right: var(--ks-spacing-1);
            color: var(--ks-text-error);
        }

        & .ks-setting-row__description {
            align-self: flex-start;
            color: var(--ks-text-secondary);
        }

        & .ks-setting-row__control {
            flex-shrink: 0;
            display: flex;
            justify-content: flex-end;
            align-items: center;
            min-width: 0;
            max-width: 100%;
            overflow: hidden;
        }
    }

    .ks-setting-row--stacked {
        flex-direction: column;
        align-items: stretch;

        & .ks-setting-row__control {
            width: 100%;
            justify-content: flex-start;
        }
    }
</style>

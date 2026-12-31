<template>
    <section class="ks-settings-section">
        <KsText tag="h2" class="ks-settings-section__heading">{{ heading }}</KsText>
        <KsCard data-test="settings-block-card" shadow="never" :bodyStyle="{padding: '0'}">
            <slot />
        </KsCard>
    </section>
</template>

<script setup lang="ts">
    import type {HTMLAttributes} from "vue"
    import type {NativeAttributes} from "../../../utils/nativeAttributes"
    import KsText from "../../Basic/KsText.vue"
    import KsCard from "../KsCard.vue"

    interface KsSettingsSectionProps {
        heading: string
    }

    defineProps<KsSettingsSectionProps & /* @vue-ignore */ Omit<NativeAttributes<HTMLAttributes>, keyof KsSettingsSectionProps>>()

    defineSlots<{
        default?(): unknown
    }>()
</script>

<style>
    .ks-settings-section {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);

        & .ks-settings-section__heading {
            align-self: flex-start;
            font-size: var(--ks-font-size-lg);
            font-weight: 600;
            color: var(--ks-text-primary);
        }
    }
</style>

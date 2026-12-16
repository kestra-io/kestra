<template>
    <section class="settings-block">
        <KsText tag="h2" class="settings-block__heading">{{ heading }}</KsText>
        <KsCard data-test="settings-block-card" shadow="never" :bodyStyle="{padding: '0'}">
            <slot />
        </KsCard>
    </section>
</template>

<script setup lang="ts">
    defineProps<{
        heading: string
    }>()
</script>

<style scoped>
    .settings-block {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
    }

    .settings-block__heading {
        align-self: flex-start;
        font-size: var(--ks-font-size-lg);
        font-weight: 600;
        color: var(--ks-text-primary);
    }
</style>

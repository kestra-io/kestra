<template>
    <div class="ks-settings-page" v-bind="$attrs">
        <slot />
    </div>
</template>

<script setup lang="ts">
    defineOptions({inheritAttrs: false})

    defineSlots<{
        default?(): unknown
    }>()
</script>

<style>
    .ks-settings-page {
        width: min(600px, 100% - var(--ks-spacing-6));
        margin: 0 auto;
        padding-block: var(--ks-spacing-6) var(--ks-spacing-10);
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-10);
    }
</style>

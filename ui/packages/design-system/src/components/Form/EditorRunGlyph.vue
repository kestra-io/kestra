<template>
    <button
        type="button"
        class="ks-editor-run-glyph"
        :disabled="disabled"
        :aria-label="label"
        :title="label"
        data-test="ks-editor-run-glyph"
        @mousedown.stop
        @click="emit('run', {shiftKey: $event.shiftKey})"
    >
        <KsIcon><Play /></KsIcon>
    </button>
</template>

<script setup lang="ts">
    import Play from "vue-material-design-icons/Play.vue"
    import KsIcon from "../Basic/KsIcon.vue"

    defineProps<{
        label: string
        disabled?: boolean
    }>()

    const emit = defineEmits<{
        (e: "run", payload: {shiftKey: boolean}): void
    }>()
</script>

<style scoped>
    .ks-editor-run-glyph {
        display: flex;
        align-items: center;
        justify-content: center;
        width: 100%;
        height: 100%;
        padding: 0;
        border: none;
        background: none;
        color: var(--ks-icon-success);
        cursor: pointer;

        &:hover:not(:disabled) {
            background: var(--ks-bg-hover);
        }

        &:disabled {
            color: var(--ks-icon-inactive);
            cursor: not-allowed;
        }
    }
</style>

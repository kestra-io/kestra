<template>
    <button
        type="button"
        class="ks-editor-run-glyph"
        :disabled="disabled"
        :aria-label="label"
        :title="markLabel ? `${markLabel}\n${label}` : label"
        data-test="ks-editor-run-glyph"
        @mousedown.stop
        @click="emit('run', {shiftKey: $event.shiftKey})"
    >
        <span
            v-if="mark"
            aria-hidden="true"
            class="ks-editor-run-mark"
            :class="`is-${mark}`"
            :data-mark="mark"
            data-test="ks-editor-run-mark"
        />
        <KsIcon><Play /></KsIcon>
    </button>
</template>

<script setup lang="ts">
    import Play from "vue-material-design-icons/Play.vue"
    import KsIcon from "../Basic/KsIcon.vue"
    import type {KsEditorRunGlyph} from "../../utils/editorTypes"

    defineProps<{
        label: string
        disabled?: boolean
        mark?: KsEditorRunGlyph["mark"]
        markLabel?: string
    }>()

    const emit = defineEmits<{
        (e: "run", payload: {shiftKey: boolean}): void
    }>()
</script>

<style scoped>
    .ks-editor-run-glyph {
        position: relative;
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

        &:disabled {
            color: var(--ks-icon-inactive);
            cursor: not-allowed;
        }
    }

    .ks-editor-run-mark {
        position: absolute;
        inset-block: 15%;
        inset-inline-start: 0;
        width: var(--ks-spacing-1);
        border-radius: var(--ks-spacing-1);
    }

    .ks-editor-run-mark.is-ran {
        background: var(--ks-icon-success);
    }

    .ks-editor-run-mark.is-reused {
        border: 1px dashed var(--ks-icon-muted);
    }
</style>

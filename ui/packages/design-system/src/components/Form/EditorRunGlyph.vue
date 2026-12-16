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
        <KsIcon class="run-icon"><Play /></KsIcon>
        <KsIcon v-if="mark" size="xs" class="mark-icon" :class="`mark-${mark}`" data-test="ks-editor-run-glyph-mark">
            <Close v-if="mark === 'failed'" />
            <Check v-else />
        </KsIcon>
    </button>
</template>

<script setup lang="ts">
    import Check from "vue-material-design-icons/Check.vue"
    import Close from "vue-material-design-icons/Close.vue"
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

    .run-icon {
        margin-inline-start: calc(-1 * var(--ks-spacing-1));
    }

    .mark-icon {
        position: absolute;
        inset-block: 0;
        inset-inline-end: 0;
        margin-block: auto;
        color: var(--ks-text-primary);
    }

    .mark-reused {
        color: var(--ks-icon-muted);
    }

    .mark-failed {
        color: var(--ks-icon-error);
    }
</style>

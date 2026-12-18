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
        <span class="run-icon">
            <KsIcon><Play /></KsIcon>
            <KsIcon v-if="mark" class="mark-icon" :class="`mark-${mark}`" data-test="ks-editor-run-glyph-mark">
                <component :is="MARK_ICONS[mark]" />
            </KsIcon>
        </span>
    </button>
</template>

<script setup lang="ts">
    import type {Component} from "vue"
    import Cached from "vue-material-design-icons/Cached.vue"
    import CheckCircle from "vue-material-design-icons/CheckCircle.vue"
    import CloseOctagon from "vue-material-design-icons/CloseOctagon.vue"
    import Play from "vue-material-design-icons/Play.vue"
    import TimerSand from "vue-material-design-icons/TimerSand.vue"
    import KsIcon from "../Basic/KsIcon.vue"
    import type {KsEditorRunGlyph} from "../../utils/editorTypes"

    const MARK_ICONS: Record<NonNullable<KsEditorRunGlyph["mark"]>, Component> = {
        ran: CheckCircle,
        reused: Cached,
        failed: CloseOctagon,
        running: TimerSand,
    }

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
        container-type: size;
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

    /* Monaco sizes the glyph cell to the line height, so the icons scale with the editor font.
       The Play triangle starts a third into its box: the margin puts it 4px from the editor's edge. */
    .run-icon {
        position: relative;
        display: flex;
        margin-inline-start: calc(var(--ks-spacing-1) - 1em / 3);
        font-size: 125cqmin;
        --ks-material-icon-size: 1em;
    }

    .mark-icon {
        position: absolute;
        z-index: 1;
        inset-block-end: 0;
        inset-inline-end: 0;
        font-size: 0.5em;
        color: var(--ks-icon-success);
        stroke: var(--code-background, var(--ks-bg-input));
        stroke-width: 5;
        stroke-linejoin: round;
        paint-order: stroke;
    }

    .mark-reused {
        color: var(--ks-icon-muted);
    }

    .mark-failed {
        color: var(--ks-icon-error);
    }

    .mark-running {
        color: var(--ks-icon-info);
    }
</style>

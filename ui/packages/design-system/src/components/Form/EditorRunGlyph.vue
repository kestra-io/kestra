<template>
    <button
        type="button"
        class="ks-editor-run-glyph"
        :data-mark="mark"
        :disabled="disabled"
        :aria-label="label"
        :title="markLabel ? `${markLabel}\n${label}` : label"
        data-test="ks-editor-run-glyph"
        @mousedown.stop
        @click="emit('run', {shiftKey: $event.shiftKey})"
    >
        <KsIcon class="run-icon"><Play /></KsIcon>
        <KsIcon v-if="mark && MARK_ICONS[mark]" class="mark-icon" data-test="ks-editor-run-glyph-mark">
            <component :is="MARK_ICONS[mark]" />
        </KsIcon>
    </button>
</template>

<script setup lang="ts">
    import type {Component} from "vue"
    import Cached from "vue-material-design-icons/Cached.vue"
    import Close from "vue-material-design-icons/Close.vue"
    import Loading from "vue-material-design-icons/Loading.vue"
    import Play from "vue-material-design-icons/Play.vue"
    import KsIcon from "../Basic/KsIcon.vue"
    import type {KsEditorRunGlyph} from "../../utils/editorTypes"

    const MARK_ICONS: Partial<Record<NonNullable<KsEditorRunGlyph["mark"]>, Component>> = {
        reused: Cached,
        failed: Close,
        running: Loading,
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
    /* Monaco sizes the glyph cell to the line height; the badge is inset from the editor's edge and
       overflows into the line numbers, which useEditorRunGlyphs widens by one character for it. */
    .ks-editor-run-glyph {
        --run-glyph-bg: var(--ks-btn-bg-success);
        --run-glyph-color: var(--ks-icon-success);
        position: relative;
        display: block;
        container-type: size;
        width: 100%;
        height: 100%;
        padding: 0;
        border: none;
        background: none;
        cursor: pointer;

        &::before {
            content: "";
            position: absolute;
            inset-block: 0;
            inset-inline-start: var(--ks-spacing-1);
            aspect-ratio: 1;
            border-radius: 50%;
            background: var(--run-glyph-bg);
        }

        &:disabled {
            --run-glyph-bg: var(--ks-btn-primary-bg-inactive);
            --run-glyph-color: var(--ks-icon-inactive);
            cursor: not-allowed;
        }

        &[data-mark="reused"],
        &[data-mark="running"] {
            --run-glyph-bg: var(--ks-btn-bg-primary);
            --run-glyph-color: var(--ks-icon-active);
        }

        &[data-mark="failed"] {
            --run-glyph-bg: var(--ks-bg-error);
            --run-glyph-color: var(--ks-icon-error);
        }

        &:enabled:is(:hover, :focus-visible) {
            --run-glyph-bg: var(--ks-status-success);
            --run-glyph-color: var(--code-background, var(--ks-bg-input));
            outline: none;
        }
    }

    .run-icon,
    .mark-icon {
        position: absolute;
        inset-block-start: 0;
        inset-inline-start: var(--ks-spacing-1);
        width: 100cqmin;
        height: 100cqmin;
        color: var(--run-glyph-color);
        --ks-icon-box-size: 75cqmin;
        --ks-icon-glyph-size: 75cqmin;
    }

    .ks-editor-run-glyph:has(.mark-icon) .run-icon,
    .ks-editor-run-glyph:enabled:is(:hover, :focus-visible) .mark-icon {
        display: none;
    }

    .ks-editor-run-glyph:enabled:is(:hover, :focus-visible) .run-icon {
        display: flex;
    }

    .ks-editor-run-glyph[data-mark="running"] .mark-icon {
        animation: ks-editor-run-glyph-spin 1s linear infinite;

        @media (prefers-reduced-motion: reduce) {
            animation: none;
        }
    }

    @keyframes ks-editor-run-glyph-spin {
        to {
            transform: rotate(1turn);
        }
    }
</style>

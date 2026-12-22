<template>
    <Transition name="undo-toast">
        <div v-if="state" class="undo-toast" role="status" aria-live="polite">
            <span class="undo-toast-label">{{ state.label }}</span>
            <KsButton
                text
                type="primary"
                size="small"
                data-test="undo-toast-button"
                @click="emit('undo')"
            >
                {{ $t("block_editor.undo") }}
            </KsButton>
        </div>
    </Transition>
</template>

<script setup lang="ts">
    defineProps<{state: {label: string} | null}>()
    const emit = defineEmits<{undo: []}>()
</script>

<style scoped>
    .undo-toast {
        position: absolute;
        bottom: var(--undo-toast-offset, var(--ks-spacing-4));
        left: 50%;
        transform: translateX(-50%);
        z-index: 11;
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-3);
        padding: var(--ks-spacing-2) var(--ks-spacing-2) var(--ks-spacing-2) var(--ks-spacing-4);
        background: var(--ks-bg-elevated);
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-lg);
        box-shadow: var(--ks-shadow-sm);
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-primary);
    }

    .undo-toast-label {
        white-space: nowrap;
    }

    .undo-toast-enter-active,
    .undo-toast-leave-active {
        transition: opacity var(--ks-duration-base) var(--ks-ease-standard), transform var(--ks-duration-base) var(--ks-ease-standard);
    }

    .undo-toast-enter-from,
    .undo-toast-leave-to {
        opacity: 0;
        transform: translate(-50%, 8px);
    }

    @media (prefers-reduced-motion: reduce) {
        .undo-toast-enter-active,
        .undo-toast-leave-active {
            transition: none;
        }
    }
</style>

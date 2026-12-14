<template>
    <KsDialog
        data-test="key-shortcuts-dialog"
        v-model="isKeyShortcutsDialogShown"
        class="key-shortcuts-dialog"
        headerClass="dialog-header"
        bodyClass="dialog-body"
        scrollable
    >
        <template #header>
            <div class="header-title">
                <KsIcon size="sm">
                    <Keyboard />
                </KsIcon>
                <span class="header-label">
                    {{ $t("editor_shortcuts.label") }}
                </span>
            </div>
        </template>

        <div class="commands-list">
            <div
                v-for="(command, i) in commands"
                :key="i"
                class="command-row"
            >
                <div class="keys">
                    <template v-for="(key, index) in command.keys" :key="index">
                        <KsTag class="key-tag">{{ key }}</KsTag>
                        <span
                            v-if="index < command.keys.length - 1"
                            class="key-separator"
                        >+</span>
                    </template>
                </div>
                <div class="command-description">
                    {{ $t(command.description) }}
                </div>
            </div>
        </div>
    </KsDialog>
</template>

<script setup lang="ts">
    import Keyboard from "vue-material-design-icons/Keyboard.vue"
    import {useKeyShortcuts} from "../../utils/useKeyShortcuts"

    const {isKeyShortcutsDialogShown} = useKeyShortcuts()

    const commands = [
        {
            keys: ["Ctrl", "SPACE"],
            description: "editor_shortcuts.trigger_autocompletion",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "p"],
            description: "editor_shortcuts.command_palette",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "s"],
            description: "editor_shortcuts.save_flow",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "⌥ Option/Alt", "s"],
            description: "publish",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "e"],
            description: "editor_shortcuts.execute_flow",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "⌥ Option/Alt", "Shift", "K"],
            description: "editor_shortcuts.toggle_ai_agent",
        },
        {
            keys: ["⌥ Option/Alt", "↑", "↓"],
            description: "editor_shortcuts.move_line",
        },
        {
            keys: ["⇧ Shift", "⌥ Option/Alt", "↑", "↓"],
            description: "editor_shortcuts.duplicate_cursor",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "k", "l"],
            description: "editor_shortcuts.fold_unfold",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "/"],
            description: "editor_shortcuts.comment_uncomment",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "k", "c"],
            description: "editor_shortcuts.comment",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "k", "u"],
            description: "editor_shortcuts.uncomment",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "↓"],
            description: "editor_shortcuts.decrease_fontsize",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "↑"],
            description: "editor_shortcuts.increase_fontsize",
        },
        {
            keys: ["⌘ Cmd/Ctrl", "0"],
            description: "editor_shortcuts.reset_fontsize",
        },
    ]
</script>

<style scoped>
/* The dialog is teleported to <body>, so scoped :deep() selectors never reach its header and body */
:global(.key-shortcuts-dialog .dialog-header) {
    padding: var(--ks-spacing-4);
}

:global(.key-shortcuts-dialog .dialog-body) {
    padding: var(--ks-spacing-2);
}

.header-title {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
    font-weight: var(--ks-font-weight-regular);
}

.header-label {
    font-size: var(--ks-font-size-base);
}

.commands-list {
    display: flex;
    flex-direction: column;
    gap: var(--ks-spacing-4);
    font-weight: var(--ks-font-weight-regular);
}

.command-row {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-4);
}

.keys {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
}

.key-separator {
    font-weight: var(--ks-font-weight-bold);
}

.command-description {
    overflow-wrap: anywhere;
}

.key-tag {
    background-color: var(--ks-bg-tag);
    color: var(--ks-text-primary);
    font-size: var(--kel-tag-font-size);
    text-transform: capitalize;
    font-weight: 500;
    border: 1px solid var(--ks-border-default);
    border-radius: var(--ks-radius-xs);
    display: inline-block;
    padding: 0.375rem 0.625rem;
}

.key-tag::after {
    content: attr(data-content);
    text-transform: none;
}
</style>

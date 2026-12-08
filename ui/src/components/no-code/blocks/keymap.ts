export type BlockEditorKeymapGroup = "navigate" | "insert" | "edit" | "global"

export interface BlockEditorKeyBinding {
    id: string
    keys: string[]
    alt?: string[]
    group: BlockEditorKeymapGroup
    i18nKey: string
    /** Listed in the help but answered by a page-wide listener, so the block editor must not claim the chord. */
    displayOnly?: boolean
}

export const BLOCK_EDITOR_KEYMAP: BlockEditorKeyBinding[] = [
    {id: "move", keys: ["ArrowUp", "ArrowDown"], alt: ["k", "j"], group: "navigate", i18nKey: "block_editor.shortcuts.move_between"},
    {id: "step-into", keys: ["ArrowRight"], alt: ["l"], group: "navigate", i18nKey: "block_editor.shortcuts.step_into"},
    {id: "step-out", keys: ["ArrowLeft"], alt: ["h"], group: "navigate", i18nKey: "block_editor.shortcuts.step_out"},
    {id: "open", keys: ["Enter"], alt: ["e", " "], group: "navigate", i18nKey: "block_editor.shortcuts.open"},
    {id: "open-split", keys: ["Meta+Enter", "Control+Enter"], group: "navigate", i18nKey: "block_editor.shortcuts.open_split"},
    {id: "clear", keys: ["Escape"], group: "navigate", i18nKey: "block_editor.shortcuts.clear"},

    {id: "insert-after", keys: ["a"], alt: ["n"], group: "insert", i18nKey: "block_editor.shortcuts.add_after"},
    {id: "insert-before", keys: ["Shift+a"], alt: ["Shift+n"], group: "insert", i18nKey: "block_editor.shortcuts.add_before"},
    {id: "quick-insert", keys: ["/"], group: "insert", i18nKey: "block_editor.shortcuts.add_task"},
    {id: "command-menu", keys: ["Meta+Shift+p", "Control+Shift+p"], group: "insert", i18nKey: "block_editor.shortcuts.command_palette"},

    {id: "duplicate", keys: ["d"], group: "edit", i18nKey: "block_editor.duplicate"},
    {id: "copy", keys: ["Meta+c", "Control+c"], group: "edit", i18nKey: "block_editor.shortcuts.copy"},
    {id: "cut", keys: ["Meta+x", "Control+x"], group: "edit", i18nKey: "block_editor.shortcuts.cut"},
    {id: "paste", keys: ["Meta+v", "Control+v"], group: "edit", i18nKey: "block_editor.shortcuts.paste"},
    {id: "delete", keys: ["Backspace", "Delete"], group: "edit", i18nKey: "block_editor.delete"},
    {id: "reorder", keys: ["Alt+ArrowUp", "Alt+ArrowDown"], group: "edit", i18nKey: "block_editor.shortcuts.reorder"},

    {id: "save", keys: ["Meta+s", "Control+s"], group: "global", i18nKey: "block_editor.shortcuts.save"},
    {id: "publish", keys: ["Meta+Alt+s", "Control+Alt+s"], group: "global", i18nKey: "block_editor.shortcuts.publish", displayOnly: true},
    {id: "undo", keys: ["Meta+z", "Control+z"], group: "global", i18nKey: "block_editor.shortcuts.undo"},
    {id: "redo", keys: ["Meta+Shift+z", "Control+y"], group: "global", i18nKey: "block_editor.shortcuts.redo"},
    {id: "help", keys: ["?"], group: "global", i18nKey: "block_editor.shortcuts.toggle"},
]

export function findBlockEditorBinding(id: string): BlockEditorKeyBinding | undefined {
    return BLOCK_EDITOR_KEYMAP.find(binding => binding.id === id)
}

export function blockEditorKeymapByGroup(group: BlockEditorKeymapGroup): BlockEditorKeyBinding[] {
    return BLOCK_EDITOR_KEYMAP.filter(binding => binding.group === group)
}

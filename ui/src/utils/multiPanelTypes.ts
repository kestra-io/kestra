import type {Component} from "vue"

export interface Tab {
    uid: string
    button: {
        icon: Component
        label: string
        disabled?: boolean
        disabledTooltip?: string
        /** Separates this tab from the ones before it in the editor's tab bar. */
        divided?: boolean
    },
    component: Component
    /** Prompts before closing when dirty because unsaved edits live in the tab. */
    confirmDiscardOnClose?: boolean
}

export interface TabLive extends Tab {
    potential?: boolean
    fromPanel?: boolean
    dirty?: boolean,
}

export interface Panel<T extends Tab = Tab> {
    size: number;
    tabs: T[],
    dragover?: boolean,
    activeTab: T,
}

export interface EditorElement extends Tab {
    main?: boolean,
    prepend?: boolean,
    /** Panel width in percent when this element opens its own panel; defaults to an even share. */
    preferredSize?: number,
    deserialize: (uid: string, allowCreate: boolean) => Tab | undefined
}
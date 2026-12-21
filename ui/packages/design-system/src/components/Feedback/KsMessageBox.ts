import {ElMessageBox} from "element-plus"
import type {ElMessageBoxOptions} from "element-plus"
import {nextTick} from "vue"

// KsMessageBox is the Kestra design-system abstraction over ElMessageBox from Element Plus.
// It mirrors the ElMessageBox API exactly so existing call sites can do a drop-in import replacement.

const CONFIRM_CLASS = "ks-message-box-confirm"
const CANCEL_CLASS = "ks-message-box-cancel"

/**
 * Element Plus draws the buttons of a message box and passes them no attributes, only a class.
 * So each button gets a marker class here, and its `data-test` once the box is in the page.
 */
function withButtonClasses<T extends ElMessageBoxOptions | undefined>(options: T): T {
    return {
        ...options,
        confirmButtonClass: [options?.confirmButtonClass, CONFIRM_CLASS].filter(Boolean).join(" "),
        cancelButtonClass: [options?.cancelButtonClass, CANCEL_CLASS].filter(Boolean).join(" "),
    } as T
}

/**
 * `alert`, `confirm` and `prompt` also accept the options as their second argument, in place of the
 * title, and then ignore the third. The marker classes go wherever the options really are.
 */
function withButtonClassesIn<Title, Options extends ElMessageBoxOptions | undefined>(title: Title, options: Options): [Title, Options] {
    if (title !== null && typeof title === "object") {
        return [withButtonClasses(title as ElMessageBoxOptions) as Title, options]
    }
    return [title, withButtonClasses(options)]
}

function nameButtons() {
    void nextTick(() => {
        document.querySelectorAll(`.${CONFIRM_CLASS}:not([data-test])`).forEach(button => button.setAttribute("data-test", "message-box-confirm"))
        document.querySelectorAll(`.${CANCEL_CLASS}:not([data-test])`).forEach(button => button.setAttribute("data-test", "message-box-cancel"))
    })
}

function named<T>(result: T): T {
    nameButtons()
    return result
}

type Alert = typeof ElMessageBox.alert
type Confirm = typeof ElMessageBox.confirm
type Prompt = typeof ElMessageBox.prompt

export const KsMessageBox = Object.assign(
    (options: ElMessageBoxOptions) => named(ElMessageBox(withButtonClasses(options))),
    {
        alert: (message: Parameters<Alert>[0], title?: Parameters<Alert>[1], options?: Parameters<Alert>[2], appContext?: Parameters<Alert>[3]) =>
            named(ElMessageBox.alert(message, ...withButtonClassesIn(title, options), ...(appContext ? [appContext] : []))),
        confirm: (message: Parameters<Confirm>[0], title?: Parameters<Confirm>[1], options?: Parameters<Confirm>[2], appContext?: Parameters<Confirm>[3]) =>
            named(ElMessageBox.confirm(message, ...withButtonClassesIn(title, options), ...(appContext ? [appContext] : []))),
        prompt: (message: Parameters<Prompt>[0], title?: Parameters<Prompt>[1], options?: Parameters<Prompt>[2], appContext?: Parameters<Prompt>[3]) =>
            named(ElMessageBox.prompt(message, ...withButtonClassesIn(title, options), ...(appContext ? [appContext] : []))),
        close: () => ElMessageBox.close(),
    },
)

export default KsMessageBox

import {KsButton, KsMarkdown, KsMessageBox, KsNotification, KsTable, KsTableColumn} from "@kestra-io/design-system"
import {App, type Component, h} from "vue"
import {useI18n} from "vue-i18n"
import {isReportedCentrally, type KestraHttpError} from "./kestraHttp"

// Module-scoped so repeated Ctrl+S collapses earlier "saved" toasts without dismissing
// unrelated notifications (e.g. the plugin auto-install progress toast).
let savedNotificationHandles: {close: () => void}[] = []


/**
 * What a toast body may be: markdown text, or one entry per item for a bulk operation that partly failed.
 */
export type ToastMessageBody = string | {message: string}[]

type KsNotificationOptions = Extract<Parameters<typeof KsNotification>[0], Record<string, unknown>>

export type ToastOptions = Partial<KsNotificationOptions> & {
    multiple?: boolean
    action?: {label: string; onClick: () => void}
    [key: string]: unknown
}

export const makeToast = (t: (t:string, options?: Record<string, string>) => string) => {
    /** A list of items renders as a table; a plain string renders as markdown. */
    function wrapMessage(message: ToastMessageBody, dataTest?: string) {
        if (Array.isArray(message) && message.length > 0) {
            return h(
                KsTable,
                {
                    "data-test": dataTest,
                    stripe: true,
                    tableLayout: "auto",
                    fixed: true,
                    data: message,
                    style: {marginTop: "var(--ks-spacing-2)"},
                    size: "small",
                },
                [
                    // Through KsMarkdown like every other toast body: the messages come from the API and can echo
                    // user-provided ids, so they get the same sanitizing instead of a raw innerHTML.
                    h(KsTableColumn, {label: t("toast_message_column"), formatter: (row: {message: string}) => h(KsMarkdown, {content: row.message})}),
                ],
            )
        } else {
            return h(KsMarkdown, {content: message as string, "data-test": dataTest})
        }
    }

    function MarkdownWrap(message:string) {
        return h(KsMarkdown, {content: message, "data-test": "confirm-message"})
    }

    function error(message: ToastMessageBody, title?:string, options?: ToastOptions) {
        KsNotification({
                title: title ?? t("error"),
                message: wrapMessage(message, "toast-error"),
                position: "bottom-right",
                type: "error",
                duration: 0,
                customClass: "kel-notification__large",
            ...options,
        })
    }

    return {
        confirm: function(message: string | Component, callback: () => Promise<unknown> | unknown, type: "warning" | false = "warning", showCancelButton = true) {
            return KsMessageBox
                .confirm(typeof message === "string" ? MarkdownWrap(message || t("toast confirm")) : h(message), t("confirmation"), {type: type || undefined, showCancelButton})
                .then(() => callback())
                .catch(() => {
                    // User cancelled
                })
        },
        saved: function(name:string, title?:string, options?: ToastOptions) {
            savedNotificationHandles.forEach((handle) => handle.close())
            const message = options?.multiple
                ? t("multiple saved done", {name})
                : t("saved done", {name: name})
            savedNotificationHandles = [KsNotification({
                    title: title || t("saved"),
                    message: wrapMessage(message, "toast-saved"),
                    position: "bottom-right",
                    type: "success",
                ...options,
            })]
        },
        deleted: function(name:string, title?:string, options?: ToastOptions) {
            KsNotification({
                    title: title || t("deleted"),
                    message: wrapMessage(t("deleted confirm", {name: name}), "toast-deleted"),
                    position: "bottom-right",
                    type: "success",
                ...options,
            })
        },
        success: function(message:string, title?:string, options?: ToastOptions) {
            const {action, ...notificationOptions} = options ?? {}
            const handle = KsNotification({
                    title: title || t("success"),
                    message: action
                        ? h("div", {style: {display: "flex", alignItems: "center", gap: "var(--ks-spacing-3)"}}, [
                            wrapMessage(message, "toast-success"),
                            h(KsButton, {
                                size: "small",
                                onClick: () => {
                                    handle.close()
                                    action.onClick()
                                },
                            }, {default: () => action.label}),
                        ])
                        : wrapMessage(message, "toast-success"),
                    position: "bottom-right",
                    type: "success",
                ...notificationOptions,
            })
        },
        warning: function(message:string, title?:string, options?: ToastOptions) {
            KsNotification({
                    title: title || t("warning"),
                    message: wrapMessage(message, "toast-warning"),
                    position: "bottom-right",
                    type: "warning",
                ...options,
            })
        },
        error,
        /** Shows the error only when the global handler did not already toast this failed request. */
        requestError: function(failure: unknown, message: ToastMessageBody, title?: string, options?: ToastOptions) {
            if (!isReportedCentrally(failure as KestraHttpError)) {
                error(message, title, options)
            }
        },
    }
}

export default {
    install(app: App) {
        app.config.globalProperties.$toast = () => {
            return makeToast(app.config.globalProperties.$t)
        }
    },
}

export function useToast(){
    const {t} = useI18n({useScope: "global"})
    return makeToast(t)
}

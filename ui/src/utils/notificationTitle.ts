import type {ComposerTranslation} from "vue-i18n"
import {stringUtils} from "@kestra-io/design-system"
import type {Notification} from "../stores/notifications"
import {humanizeNumber} from "./filters"

export function notificationTitle(notification: Notification, t: ComposerTranslation, te: (key: string) => boolean) {
    const {asyncOperationType, totalItems, details} = notification
    if (!asyncOperationType) {
        return notification.title
    }

    const count = totalItems ?? 0
    const key = `notifications.operation.requested.${asyncOperationType}`
    return te(key)
        ? t(key, {...details, operation: operationName(details?.operation, t, te), count: humanizeNumber(String(count))}, count)
        : notification.title
}

function operationName(type: string | undefined, t: ComposerTranslation, te: (key: string) => boolean) {
    if (!type) {
        return undefined
    }
    const name = stringUtils.afterLastDot(type)
    const key = `notifications.operation.names.${name}`
    return te(key) ? t(key) : name
}

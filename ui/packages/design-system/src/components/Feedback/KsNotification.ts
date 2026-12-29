import {ElNotification} from "element-plus"
import type {NotificationHandle, NotificationOptions} from "element-plus"
import {isVNode, type Component, type VNode} from "vue"
import CheckCircleOutline from "vue-material-design-icons/CheckCircleOutline.vue"
import InformationOutline from "vue-material-design-icons/InformationOutline.vue"
import AlertCircleOutline from "vue-material-design-icons/AlertCircleOutline.vue"
import AlertOutline from "vue-material-design-icons/AlertOutline.vue"

// KsNotification is the Kestra design-system abstraction over ElNotification from Element Plus.
// It mirrors the ElNotification API exactly so existing call sites can do a drop-in import replacement.

const TYPE_ICONS: Partial<Record<NonNullable<NotificationOptions["type"]>, Component>> = {
    success: CheckCircleOutline,
    info: InformationOutline,
    warning: AlertCircleOutline,
    error: AlertOutline,
}

// ElNotification resolves iconComponent as TypeComponentsMap[type] || props.icon,
// so props.icon is only used when type is absent. We strip type from the options,
// inject our icon, and restore the type CSS class via customClass.
function injectIcon(options: Partial<NotificationOptions> | string, type: NonNullable<NotificationOptions["type"]>): NotificationOptions {
    const {type: _stripped, ...rest} = typeof options === "string" ? {message: options} : options

    const opts = rest as NotificationOptions
    if (!opts.icon) {
        opts.icon = TYPE_ICONS[type]
    }
    opts.customClass = [opts.customClass, `kel-notification--${type}`].filter(Boolean).join(" ")

    return opts
}

export type KsNotificationOptions = Partial<NotificationOptions> & {large?: boolean}

type KsNotificationParams = KsNotificationOptions | string | VNode

const LARGE_CLASS = "kel-notification__large"

const isOptions = (options: KsNotificationParams): options is KsNotificationOptions =>
    typeof options !== "string" && !isVNode(options)

function sized({large, ...options}: KsNotificationOptions): Partial<NotificationOptions> {
    if (!large) return options
    return {...options, customClass: [options.customClass, LARGE_CLASS].filter(Boolean).join(" ")}
}

const typed = (type: NonNullable<NotificationOptions["type"]>) =>
    (options: KsNotificationOptions | string): NotificationHandle =>
        ElNotification(injectIcon(typeof options === "string" ? options : sized(options), type))

type KsNotificationType = {
    (options: KsNotificationParams): NotificationHandle
    success(options: KsNotificationOptions | string): NotificationHandle
    warning(options: KsNotificationOptions | string): NotificationHandle
    info(options: KsNotificationOptions | string): NotificationHandle
    error(options: KsNotificationOptions | string): NotificationHandle
    closeAll(): void
}

export const KsNotification: KsNotificationType = Object.assign(
    (options: KsNotificationParams): NotificationHandle => {
        if (!isOptions(options)) return ElNotification(options)

        const opts = sized(options)
        return ElNotification(opts.type ? injectIcon(opts, opts.type) : opts)
    },
    {
        success: typed("success"),
        warning: typed("warning"),
        info: typed("info"),
        error: typed("error"),
        closeAll: (): void => ElNotification.closeAll(),
    },
)

export default KsNotification

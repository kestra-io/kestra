import {stringUtils} from "@kestra-io/design-system"

export function cardName(label: string, displayName: string | undefined): string {
    return displayName || stringUtils.afterLastDot(label) || label
}

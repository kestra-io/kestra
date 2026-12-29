import type {DefineComponent} from "vue"
import type {KsSelect, KsOption, KsButton, KsButtonGroup} from "@kestra-io/design-system"

declare module "vue" {
    interface GlobalComponents {
        KsSelect: typeof KsSelect
        KsOption: typeof KsOption
        KsButton: typeof KsButton
        KsButtonGroup: typeof KsButtonGroup
        // Custom element from rapidoc; the attributes ApiDoc sets, as rapidoc documents them.
        "rapi-doc": DefineComponent<{
            specUrl?: string
            colorScheme?: string
            theme?: string
            renderStyle?: "read" | "view" | "focused"
            showHeader?: "true" | "false"
            showInfo?: "true" | "false"
            allowAuthentication?: "true" | "false"
            allowServerSelection?: "true" | "false"
            allowTry?: "true" | "false"
        }>
    }
}

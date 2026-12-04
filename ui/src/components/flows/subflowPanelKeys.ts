import type {InjectionKey} from "vue"
import type {SubflowReference} from "../../services/subflowReferences"

export const SUBFLOW_PREFIX = "subflow"

export const SUBFLOW_OPEN_TAB_INJECTION_KEY = Symbol("subflow-open-tab") as InjectionKey<(target: SubflowReference) => void>

export const SUBFLOW_CLOSE_TAB_INJECTION_KEY = Symbol("subflow-close-tab") as InjectionKey<(target: SubflowReference) => void>

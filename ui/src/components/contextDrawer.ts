import type {InjectionKey, Ref} from "vue"

export const CONTEXT_DRAWER_EXPANDED: InjectionKey<Ref<boolean>> = Symbol("contextDrawerExpanded")

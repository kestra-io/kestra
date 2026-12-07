import {computed, type ComputedRef} from "vue"

import type {MenuItem} from "./useLeftMenu"

// No-op in OSS; EE adds pages reached from the user menu, which the left menu does not list.
export function useSearchOnlyItems(): ComputedRef<MenuItem[]> {
    return computed(() => [])
}

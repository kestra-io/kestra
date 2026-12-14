import {computed, ref, watch} from "vue"
import {defaultShownStatuses, statusOptions, withShownStatuses} from "../utils/lifecycleFilter"
import type {Element} from "../utils/types"

/**
 * Which asset statuses the graph shows. `onChange` runs on every change after the first load;
 * `keptID`, the node the graph is about, is never hidden.
 */
export function useStatusFilter(getElements: () => Element[], keptID: string | undefined, onChange: () => void) {
    /** Null until the graph has loaded, and for a graph without statuses. */
    const shownStatuses = ref<string[] | null>(null)
    const statusFilterOptions = computed(() => statusOptions(getElements()))
    const visibleData = computed(() => withShownStatuses(getElements(), shownStatuses.value, keptID))

    const showDefaultStatuses = (): void => {
        if (statusFilterOptions.value.length) shownStatuses.value = defaultShownStatuses(statusFilterOptions.value)
    }

    const knownStatuses = (): Set<string> => new Set(statusFilterOptions.value.map((option) => option.status))

    /** Shows the statuses that appeared since `known` was taken, unless their resources are gone. */
    const showAddedStatuses = (known: Set<string>): void => {
        const added = defaultShownStatuses(statusFilterOptions.value).filter((status) => !known.has(status))
        if (added.length) shownStatuses.value = [...(shownStatuses.value ?? []), ...added]
    }

    watch(shownStatuses, (_current, previous) => {
        if (previous !== null) onChange()
    })

    return {shownStatuses, statusFilterOptions, visibleData, showDefaultStatuses, knownStatuses, showAddedStatuses}
}

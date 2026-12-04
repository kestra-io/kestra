import {computed, inject, toValue, type MaybeRefOrGetter} from "vue"
import {TRACED_PATH_INJECTION_KEY} from "../injectionKeys"

// Marks a node or edge from inside its own component: rewriting Vue Flow's nodes would remount every card on the path.
export function useTracedPathClasses(uid: MaybeRefOrGetter<string | undefined>) {
    const tracedPath = inject(TRACED_PATH_INJECTION_KEY, undefined)
    return computed(() => {
        const id = toValue(uid)
        return {
            "topology-path-linked": id !== undefined && Boolean(tracedPath?.value.linkedUids.has(id)),
            "topology-node-hovered": id !== undefined && tracedPath?.value.hoveredUid === id,
        }
    })
}

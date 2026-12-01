import {onUnmounted} from "vue"
import {debounce} from "@kestra-io/design-system"

export const LANES_WRITE_DELAY_MS = 300
export const MAX_STORED_LANES = 200

const isLaneUid = (value: unknown): value is string => typeof value === "string" && value !== ""

function readLanes(key: string): string[] {
    try {
        const stored: unknown = JSON.parse(localStorage.getItem(key) ?? "[]")
        return Array.isArray(stored) ? stored.filter(isLaneUid).slice(0, MAX_STORED_LANES) : []
    } catch {
        return []
    }
}

function writeLanes(key: string, uids: string[]) {
    try {
        if (uids.length) localStorage.setItem(key, JSON.stringify(uids.slice(0, MAX_STORED_LANES)))
        else localStorage.removeItem(key)
    } catch {
        return
    }
}

export function useCollapsedLanesStorage(storageKey: () => string | undefined) {
    const scheduleWrite = debounce(writeLanes, LANES_WRITE_DELAY_MS)

    onUnmounted(() => scheduleWrite.flush())

    function read(): string[] {
        const key = storageKey()
        return key ? readLanes(key) : []
    }

    function write(uids: string[]) {
        const key = storageKey()
        if (key) scheduleWrite(key, uids)
    }

    return {read, write, flush: () => scheduleWrite.flush()}
}

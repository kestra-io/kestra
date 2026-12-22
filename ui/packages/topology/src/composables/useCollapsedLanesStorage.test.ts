import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {defineComponent, h} from "vue"
import {mount} from "@vue/test-utils"
import {LANES_WRITE_DELAY_MS, MAX_STORED_LANES, useCollapsedLanesStorage} from "./useCollapsedLanesStorage"

const KEY = "topology-collapsed-lanes:main:company.team:my_flow"

function withStorage(storageKey: () => string | undefined) {
    let storage!: ReturnType<typeof useCollapsedLanesStorage>
    const wrapper = mount(defineComponent({
        setup() {
            storage = useCollapsedLanesStorage(storageKey)
            return () => h("div")
        },
    }))
    return {storage, wrapper}
}

describe("useCollapsedLanesStorage", () => {
    beforeEach(() => {
        localStorage.clear()
        vi.useFakeTimers()
    })

    afterEach(() => {
        vi.restoreAllMocks()
        vi.useRealTimers()
    })

    it("should read the collapsed lanes stored for the flow", () => {
        localStorage.setItem(KEY, JSON.stringify(["parallel", "each"]))

        expect(withStorage(() => KEY).storage.read()).toEqual(["parallel", "each"])
    })

    it("should read nothing without a storage key", () => {
        const getItem = vi.spyOn(Storage.prototype, "getItem")

        expect(withStorage(() => undefined).storage.read()).toEqual([])
        expect(getItem).not.toHaveBeenCalled()
    })

    it.each([
        ["not JSON", "{"],
        ["not an array", JSON.stringify({parallel: true})],
    ])("should read nothing when the stored value is %s", (_label, stored) => {
        localStorage.setItem(KEY, stored)

        expect(withStorage(() => KEY).storage.read()).toEqual([])
    })

    it("should ignore stored entries that are not lane uids", () => {
        localStorage.setItem(KEY, JSON.stringify(["parallel", 3, null, "", {uid: "each"}]))

        expect(withStorage(() => KEY).storage.read()).toEqual(["parallel"])
    })

    it("should read at most the maximum number of lanes", () => {
        localStorage.setItem(KEY, JSON.stringify(Array.from({length: MAX_STORED_LANES + 5}, (_, index) => `lane${index}`)))

        expect(withStorage(() => KEY).storage.read()).toHaveLength(MAX_STORED_LANES)
    })

    it("should not crash when the storage cannot be read", () => {
        vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
            throw new Error("SecurityError")
        })

        expect(withStorage(() => KEY).storage.read()).toEqual([])
    })

    it("should write the lanes once the gestures settle", () => {
        const setItem = vi.spyOn(Storage.prototype, "setItem")
        const {storage} = withStorage(() => KEY)

        storage.write(["parallel"])
        storage.write(["parallel", "each"])
        expect(setItem).not.toHaveBeenCalled()

        vi.advanceTimersByTime(LANES_WRITE_DELAY_MS)

        expect(setItem).toHaveBeenCalledTimes(1)
        expect(JSON.parse(localStorage.getItem(KEY)!)).toEqual(["parallel", "each"])
    })

    it("should remove the entry once no lane is collapsed", () => {
        localStorage.setItem(KEY, JSON.stringify(["parallel"]))
        const {storage} = withStorage(() => KEY)

        storage.write([])
        vi.advanceTimersByTime(LANES_WRITE_DELAY_MS)

        expect(localStorage.getItem(KEY)).toBeNull()
    })

    it("should write at most the maximum number of lanes", () => {
        const {storage} = withStorage(() => KEY)

        storage.write(Array.from({length: MAX_STORED_LANES + 5}, (_, index) => `lane${index}`))
        vi.advanceTimersByTime(LANES_WRITE_DELAY_MS)

        expect(JSON.parse(localStorage.getItem(KEY)!)).toHaveLength(MAX_STORED_LANES)
    })

    it("should write to the flow the gesture happened on", () => {
        let key = KEY
        const {storage} = withStorage(() => key)

        storage.write(["parallel"])
        key = "topology-collapsed-lanes:main:company.team:other_flow"
        vi.advanceTimersByTime(LANES_WRITE_DELAY_MS)

        expect(JSON.parse(localStorage.getItem(KEY)!)).toEqual(["parallel"])
        expect(localStorage.getItem(key)).toBeNull()
    })

    it("should write nothing without a storage key", () => {
        const setItem = vi.spyOn(Storage.prototype, "setItem")
        const {storage} = withStorage(() => undefined)

        storage.write(["parallel"])
        vi.advanceTimersByTime(LANES_WRITE_DELAY_MS)

        expect(setItem).not.toHaveBeenCalled()
    })

    it("should not crash when the storage is full", () => {
        vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
            throw new Error("QuotaExceededError")
        })
        const {storage} = withStorage(() => KEY)

        storage.write(["parallel"])

        expect(() => vi.advanceTimersByTime(LANES_WRITE_DELAY_MS)).not.toThrow()
    })

    it("should write a pending gesture when the topology unmounts", () => {
        const {storage, wrapper} = withStorage(() => KEY)

        storage.write(["parallel"])
        wrapper.unmount()

        expect(JSON.parse(localStorage.getItem(KEY)!)).toEqual(["parallel"])
    })
})

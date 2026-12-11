import {describe, test, expect, beforeEach, afterEach, vi} from "vitest"
import {nextTick, ref} from "vue"
import {mount} from "@vue/test-utils"
import KestraDesignSystem from "../../index"
import {LOADING_MASK_DELAY_MS} from "./KsLoading"

const globalConfig = {plugins: [KestraDesignSystem]}

describe("vKsLoading", () => {
    test("mounts without errors when loading is false", () => {
        const wrapper = mount(
            {template: "<div v-ks-loading=\"false\">content</div>"},
            {global: globalConfig},
        )
        expect(wrapper.text()).toContain("content")
    })

    beforeEach(() => {
        vi.useFakeTimers()
    })

    afterEach(() => {
        vi.useRealTimers()
    })

    test("applies the loading mask once loading has lasted the delay", async () => {
        const wrapper = mount(
            {template: "<div v-ks-loading=\"true\" style=\"position:relative\">content</div>"},
            {global: globalConfig},
        )
        vi.advanceTimersByTime(LOADING_MASK_DELAY_MS - 1)
        await nextTick()
        expect(wrapper.find(".kel-loading-mask").exists()).toBe(false)

        vi.advanceTimersByTime(1)
        await nextTick()
        expect(wrapper.find(".kel-loading-mask").exists()).toBe(true)
    })

    test("never shows the loading mask for a load that ends before the delay", async () => {
        const loading = ref(true)
        const wrapper = mount(
            {setup: () => ({loading}), template: "<div v-ks-loading=\"loading\" style=\"position:relative\">content</div>"},
            {global: globalConfig},
        )
        vi.advanceTimersByTime(LOADING_MASK_DELAY_MS - 50)
        loading.value = false
        await nextTick()
        vi.advanceTimersByTime(LOADING_MASK_DELAY_MS)
        await nextTick()

        expect(wrapper.find(".kel-loading-mask").exists()).toBe(false)
    })

    test("removes the loading mask when a slow load ends", async () => {
        const loading = ref(true)
        const wrapper = mount(
            {setup: () => ({loading}), template: "<div v-ks-loading=\"loading\" style=\"position:relative\">content</div>"},
            {global: globalConfig},
        )
        vi.advanceTimersByTime(LOADING_MASK_DELAY_MS)
        await nextTick()
        expect(wrapper.find(".kel-loading-mask").exists()).toBe(true)

        loading.value = false
        await nextTick()
        vi.runAllTimers()
        await nextTick()
        expect(wrapper.find(".kel-loading-mask").exists()).toBe(false)
    })

    test("does not render loading mask when loading is false", () => {
        const wrapper = mount(
            {template: "<div v-ks-loading=\"false\">content</div>"},
            {global: globalConfig},
        )
        expect(wrapper.find(".kel-loading-mask").exists()).toBe(false)
    })
})

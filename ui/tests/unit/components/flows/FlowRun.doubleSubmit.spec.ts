import {describe, it, expect, vi} from "vitest"
import {shallowMount, flushPromises} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import {defineComponent, h} from "vue"

vi.mock("vue-router", () => ({
    useRouter: () => ({push: vi.fn()}),
    useRoute: () => ({query: {}, params: {}}),
}))

vi.mock("../../../../src/stores/api", () => ({
    useApiStore: () => ({posthogEvents: vi.fn()}),
}))

vi.mock("../../../../src/stores/core", () => ({
    useCoreStore: () => ({message: undefined}),
}))

vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({configs: {}}),
}))

vi.mock("../../../../src/stores/executions", () => ({
    useExecutionsStore: () => ({
        flow: {id: "my_flow", namespace: "company.team", revision: 1, inputs: [], disabled: false},
        execution: undefined,
    }),
}))

vi.mock("../../../../src/stores/playground", () => ({
    usePlaygroundStore: () => ({enabled: false}),
}))

vi.mock("../../../../src/stores/flow", () => ({
    useFlowStore: () => ({}),
    isSuccessfulFlowSaveOutcome: () => true,
}))

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({user: {hasAnyAction: () => true, isAllowed: () => true}}),
}))

vi.mock("../../../../src/utils/toast", () => ({
    useToast: () => ({success: vi.fn(), error: vi.fn(), confirm: vi.fn()}),
}))

import FlowRun from "../../../../src/components/flows/FlowRun.vue"

const i18n = createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: {en: {}}})

// KsForm stand-in whose validate() always passes, so onSubmit goes straight to the submission
const KsForm = defineComponent({
    setup(_, {slots, expose}) {
        expose({validate: (cb: (valid: boolean) => void) => cb(true)})
        return () => h("form", slots.default?.())
    },
})

function mountFlowRun(replaySubmit: () => Promise<void>) {
    return shallowMount(FlowRun, {
        props: {replaySubmit},
        global: {plugins: [i18n], stubs: {KsForm}},
    })
}

describe("FlowRun — one submission at a time", () => {
    it("ignores a second Execute click while the first submission is in flight", async () => {
        let resolve!: () => void
        const replaySubmit = vi.fn(() => new Promise<void>(r => { resolve = r }))
        const wrapper = mountFlowRun(replaySubmit)
        const vm = wrapper.vm as unknown as {submit: () => void}

        vm.submit()
        vm.submit()
        await flushPromises()
        expect(replaySubmit).toHaveBeenCalledTimes(1)

        resolve()
        await flushPromises()
        vm.submit()
        await flushPromises()
        expect(replaySubmit).toHaveBeenCalledTimes(2)
    })
})

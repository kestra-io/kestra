import {beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {setActivePinia} from "pinia"
import {evalExpression} from "@kestra-io/kestra-sdk/executions"
import {i18nMount} from "../../../../tests/unit/i18nMount"
import {routedPinia} from "../../../../tests/unit/memoryRouter"
import {useExecutionsStore, type Execution} from "../../../stores/executions"
import * as Utils from "../../../utils/utils"
import PlaygroundContext from "./PlaygroundContext.vue"

vi.mock("@kestra-io/kestra-sdk/executions", async (importOriginal) => ({
    ...(await importOriginal<typeof import("@kestra-io/kestra-sdk/executions")>()),
    evalExpression: vi.fn(),
}))

vi.mock("../../../utils/utils", async (importOriginal) => ({
    ...(await importOriginal<typeof import("../../../utils/utils")>()),
    copy: vi.fn(),
}))

const toast = vi.hoisted(() => ({success: vi.fn(), error: vi.fn()}))

vi.mock("../../../utils/toast", () => ({
    useToast: () => toast,
}))

const stubs = {
    KsJsonTree: {name: "KsJsonTree", props: ["value", "defaultExpanded"], template: "<div />"},
}

function run(id: string, current: Execution["state"]["current"]): Execution {
    return {
        id,
        namespace: "company.team",
        flowId: "context_demo",
        flowRevision: 1,
        state: {current, histories: [], startDate: "2026-01-01T00:00:00Z", duration: "PT1S"},
    } as Execution
}

function rendered(context: Record<string, unknown>) {
    return {result: JSON.stringify(context)}
}

function shownContext(wrapper: ReturnType<typeof i18nMount>) {
    return wrapper.findComponent({name: "KsJsonTree"}).props("value")
}

describe("PlaygroundContext", () => {
    beforeEach(() => {
        setActivePinia(routedPinia())
        vi.mocked(evalExpression).mockReset()
        vi.mocked(Utils.copy).mockReset()
        toast.success.mockReset()
        toast.error.mockReset()
    })

    test("reloads the context when the followed run changes state, not on every update", async () => {
        const executionsStore = useExecutionsStore()
        executionsStore.execution = run("run", "RUNNING")
        vi.mocked(evalExpression)
            .mockResolvedValueOnce(rendered({outputs: {}}))
            .mockResolvedValueOnce(rendered({outputs: {extract: {value: "rows"}}}))

        const wrapper = i18nMount(PlaygroundContext, {global: {stubs}})
        await flushPromises()
        executionsStore.execution = run("run", "RUNNING")
        await flushPromises()
        expect(evalExpression).toHaveBeenCalledTimes(1)

        executionsStore.execution = run("run", "BREAKPOINT")
        await flushPromises()

        expect(evalExpression).toHaveBeenLastCalledWith({executionId: "run", body: "{{ printContext() }}"})
        expect(shownContext(wrapper)).toEqual({outputs: {extract: {value: "rows"}}})
    })

    test("ignores the context of a previous run when its response lands after the selected run's", async () => {
        const executionsStore = useExecutionsStore()
        executionsStore.execution = run("previous", "SUCCESS")
        let answerPrevious: (response: {result: string}) => void = () => {}
        vi.mocked(evalExpression)
            .mockReturnValueOnce(new Promise((resolve) => { answerPrevious = resolve }))
            .mockResolvedValueOnce(rendered({execution: {id: "selected"}}))

        const wrapper = i18nMount(PlaygroundContext, {global: {stubs}})
        executionsStore.execution = run("selected", "SUCCESS")
        await flushPromises()
        answerPrevious(rendered({execution: {id: "previous"}}))
        await flushPromises()

        expect(shownContext(wrapper)).toEqual({execution: {id: "selected"}})
    })

    test("ignores the context of a run cleared while it loads", async () => {
        const executionsStore = useExecutionsStore()
        executionsStore.execution = run("cleared", "SUCCESS")
        let answer: (response: {result: string}) => void = () => {}
        vi.mocked(evalExpression).mockReturnValueOnce(new Promise((resolve) => { answer = resolve }))

        const wrapper = i18nMount(PlaygroundContext, {global: {stubs}})
        executionsStore.execution = undefined
        await flushPromises()
        answer(rendered({execution: {id: "cleared"}}))
        await flushPromises()

        expect(wrapper.findComponent({name: "KsJsonTree"}).exists()).toBe(false)
    })

    test("lists the roots an expression reaches for first and leaves empty ones out", async () => {
        useExecutionsStore().execution = run("run", "SUCCESS")
        vi.mocked(evalExpression).mockResolvedValueOnce(rendered({
            addSecretConsumer: {},
            tasks: {extract: {state: "SUCCESS"}},
            outputs: {"my-stats": {values: {count: 42}}},
            inputs: {customer: "acme"},
        }))

        const wrapper = i18nMount(PlaygroundContext, {global: {stubs}})
        await flushPromises()

        expect(Object.keys(shownContext(wrapper))).toEqual(["inputs", "outputs", "tasks"])
    })

    test("copies a node's Pebble expression, and its value as text or as JSON", async () => {
        useExecutionsStore().execution = run("run", "SUCCESS")
        vi.mocked(evalExpression).mockResolvedValueOnce(rendered({inputs: {customer: "acme"}}))
        const rows = [
            {path: ".outputs[\"my-stats\"].values", value: {count: 42}},
            {path: ".inputs.customer", value: "acme"},
        ]
        const KsJsonTree = {
            name: "KsJsonTree",
            props: ["value", "defaultExpanded"],
            setup: () => ({rows}),
            template: "<div><template v-for='row in rows' :key='row.path'><slot name='actions' v-bind='row' /></template></div>",
        }

        const wrapper = i18nMount(PlaygroundContext, {global: {stubs: {KsJsonTree}}})
        await flushPromises()
        const click = (test: string, index: number) => wrapper.findAll(`[data-test=${test}]`)[index].trigger("click")

        await click("playground-context-copy-expression", 0)
        await click("playground-context-copy-value", 0)
        await click("playground-context-copy-value", 1)

        expect(vi.mocked(Utils.copy).mock.calls.map(([text]) => text)).toEqual([
            "{{ outputs[\"my-stats\"].values }}",
            "{\n  \"count\": 42\n}",
            "acme",
        ])
    })

    test("reports a copy the browser refused instead of confirming it", async () => {
        useExecutionsStore().execution = run("run", "SUCCESS")
        vi.mocked(evalExpression).mockResolvedValueOnce(rendered({inputs: {customer: "acme"}}))
        vi.mocked(Utils.copy).mockRejectedValueOnce(new DOMException("Document is not focused.", "NotAllowedError"))
        const KsJsonTree = {
            name: "KsJsonTree",
            props: ["value", "defaultExpanded"],
            template: "<div><slot name='actions' path='.inputs.customer' value='acme' /></div>",
        }

        const wrapper = i18nMount(PlaygroundContext, {global: {stubs: {KsJsonTree}}})
        await flushPromises()
        await wrapper.find("[data-test=playground-context-copy-value]").trigger("click")
        await flushPromises()

        expect(toast.error).toHaveBeenCalledWith("copy_failed")
        expect(toast.success).not.toHaveBeenCalled()
    })
})

import {defineComponent, h} from "vue"
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {setActivePinia} from "pinia"

import {i18nShallowMount} from "../../../tests/unit/i18nMount"
import {memoryRouter, routedPinia} from "../../../tests/unit/memoryRouter"
import Executions from "./Executions.vue"

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({
        user: {
            isAllowed: () => true,
            hasAnyAction: () => true,
            hasAnyActionOnAnyNamespace: () => true,
            hasAny: () => true,
        },
    }),
}))

const KsDataTable = defineComponent({
    name: "KsDataTable",
    emits: ["row-click", "row-dblclick"],
    setup: () => () => h("div"),
})

const ROW = {id: "exec-1", namespace: "io.kestra", flowId: "flow"}

function mountExecutions(openRow?: (row: unknown) => void) {
    const router = memoryRouter()
    const push = vi.spyOn(router, "push").mockResolvedValue(undefined)
    const wrapper = i18nShallowMount(Executions, {
        props: {topbar: false, filter: false, visibleCharts: false, openRow},
        global: {plugins: [routedPinia(), router], stubs: {KsDataTable}},
    })
    return {table: wrapper.findComponent(KsDataTable), push}
}

const click = () => {
    const target = document.createElement("span")
    const event = new MouseEvent("click", {button: 0})
    Object.defineProperty(event, "target", {value: target})
    return event
}

describe("Executions openRow", () => {
    let originalTitle: string

    beforeEach(() => {
        originalTitle = document.title
        setActivePinia(routedPinia())
    })

    afterEach(() => {
        document.title = originalTitle
    })

    it("hands a clicked row to openRow instead of opening the execution", () => {
        const openRow = vi.fn()
        const {table, push} = mountExecutions(openRow)

        table.vm.$emit("row-click", ROW, undefined, click())
        table.vm.$emit("row-dblclick", ROW)

        expect(openRow).toHaveBeenCalledExactlyOnceWith(ROW)
        expect(push).not.toHaveBeenCalled()
    })

    it("opens the execution on a double click when openRow is not given", () => {
        const {table, push} = mountExecutions()

        table.vm.$emit("row-dblclick", ROW)

        expect(push).toHaveBeenCalledOnce()
    })
})

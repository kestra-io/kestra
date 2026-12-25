import {afterEach, describe, expect, it, vi} from "vitest"
import {defineComponent, h} from "vue"
import {mount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import {createPinia} from "pinia"

const route = vi.hoisted(() => ({name: "executions/list", query: {}}))

vi.mock("vue-router", () => ({
    useRoute: () => route,
}))

import {useTriggerFilter} from "./triggerFilter"

const i18n = createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: {en: {}}})

function setup<T>(useComposable: () => T): T {
    let api!: T
    const Comp = defineComponent({
        setup() {
            api = useComposable()
            return () => h("div")
        },
    })
    mount(Comp, {global: {plugins: [i18n, createPinia()]}})
    return api
}

describe("trigger filter keys", () => {
    afterEach(() => {
        route.name = "executions/list"
    })

    const keys = () => setup(() => useTriggerFilter()).value.keys.map(({key}) => key)

    it("offers the namespace and the flow outside a flow page", () => {
        route.name = "admin/triggers"

        expect(keys()).toEqual(expect.arrayContaining(["namespace", "flowId"]))
    })

    it("offers neither the namespace nor the flow on a flow page, which already fixes both", () => {
        route.name = "flows/update/triggers"

        expect(keys()).not.toContain("namespace")
        expect(keys()).not.toContain("flowId")
    })
})

describe("trigger time range filter", () => {
    it("uses past relative dates for the last triggered date", async () => {
        const config = setup(() => useTriggerFilter())
        const valueProvider = config.value.keys.find(({key}) => key === "timeRange")?.valueProvider

        expect(valueProvider).toBeDefined()
        const values = await valueProvider!({meta: {dateFilter: "LAST_TRIGGERED_DATE"}})
        expect(values[0]?.label).toBe("datepicker.last5minutes")
    })
})

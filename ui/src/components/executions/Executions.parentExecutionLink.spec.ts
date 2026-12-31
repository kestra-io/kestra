import {defineComponent, h} from "vue"
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises, RouterLinkStub} from "@vue/test-utils"
import {setActivePinia} from "pinia"
import {createMemoryHistory, createRouter, type RouteLocationRaw} from "vue-router"

import {i18nShallowMount} from "../../../tests/unit/i18nMount"
import {routedPinia} from "../../../tests/unit/memoryRouter"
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

let currentRow: Record<string, unknown> = {}

const KsDataTable = defineComponent({
    name: "KsDataTable",
    setup: (_, {slots}) => () => h("div", [slots.default?.()]),
})

const KsTableColumn = defineComponent({
    name: "KsTableColumn",
    props: {prop: {type: String, default: undefined}},
    setup: (props, {slots}) => () => h("div", {"data-column": props.prop}, slots.default?.({row: currentRow})),
})

async function mountExecutions(row: Record<string, unknown>) {
    currentRow = row
    const router = createRouter({
        history: createMemoryHistory(),
        routes: [
            {path: "/executions", name: "executions/list", component: {template: "<div />"}},
            {path: "/executions/:namespace/:flowId/:id", name: "executions/update", component: {template: "<div />"}},
        ],
    })
    await router.push("/executions")
    await router.isReady()

    const wrapper = i18nShallowMount(Executions, {
        props: {
            topbar: false,
            filter: false,
            visibleCharts: false,
            columnsStorageKey: "parentExecutionLinkSpec",
            defaultColumns: ["trigger.variables.executionId"],
        },
        global: {
            plugins: [routedPinia(), router],
            stubs: {KsDataTable, KsTableColumn, RouterLink: RouterLinkStub},
        },
    })
    await flushPromises()
    return {
        router,
        cell: () => wrapper.find("[data-column='trigger.variables.executionId']"),
    }
}

describe("Executions parent execution link column", () => {
    let originalTitle: string

    beforeEach(() => {
        originalTitle = document.title
        localStorage.clear()
        setActivePinia(routedPinia())
    })

    afterEach(() => {
        document.title = originalTitle
    })

    it("routes a cross-namespace and cross-flow Subflow child to the parent execution", async () => {
        const {cell, router} = await mountExecutions({
            id: "child-exec",
            namespace: "child.namespace",
            flowId: "child-flow",
            trigger: {
                type: "io.kestra.plugin.core.flow.Subflow",
                variables: {
                    executionId: "parent-exec",
                    namespace: "parent.namespace",
                    flowId: "parent-flow",
                },
            },
        })

        const link = cell().getComponent(RouterLinkStub)
        const to = link.props("to") as RouteLocationRaw
        expect(link.attributes("data-test")).toBe("executions-parent-execution-link")
        expect(to).toEqual({
            name: "executions/update",
            params: {
                namespace: "parent.namespace",
                flowId: "parent-flow",
                id: "parent-exec",
            },
        })
        expect(router.resolve(to).fullPath).toBe("/executions/parent.namespace/parent-flow/parent-exec")
    })

    it("renders the placeholder when Subflow parent metadata is incomplete", async () => {
        const {cell} = await mountExecutions({
            id: "child-exec",
            namespace: "child.namespace",
            flowId: "child-flow",
            trigger: {
                type: "io.kestra.plugin.core.flow.Subflow",
                variables: {
                    executionId: "parent-exec",
                    flowId: "parent-flow",
                },
            },
        })

        expect(cell().find("[data-test='executions-parent-execution-link']").exists()).toBe(false)
        expect(cell().text()).toBe("-")
    })
})

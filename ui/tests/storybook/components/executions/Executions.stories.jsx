import {vi} from "vitest";

// executionsStore.findExecutions() calls ExecutionsAPI.searchExecutions() directly, which goes
// through the SDK's own internal client rather than the axios instance setMockClient() swaps -
// so it has to be intercepted at the submodule level.
const mockState = vi.hoisted(() => ({data: {results: [], total: 0}}))
vi.mock("@kestra-io/kestra-sdk/executions", () => ({
    searchExecutions: async () => mockState.data,
}))

import {vueRouter} from "storybook-vue3-router";
import Executions from "../../../../src/components/executions/Executions.vue";
import {useMiscStore} from "override/stores/misc";
import {useAuthStore} from "override/stores/auth";
import fixture from "./Executions.fixture.json"
import fixtureS from "./Executions-s.fixture.json"
import {setMockClient} from "@kestra-io/kestra-sdk"
import {expect, within} from "storybook/test"

function getDecorators(data) {
    return [
        () => {
            return {
                setup () {
                    const authStore = useAuthStore()
                    const miscStore = useMiscStore()

                    authStore.user = {
                        id: "123",
                        firstName: "John",
                        lastName: "Doe",
                        email: "john.doe@example.com",
                        isAllowed: () => true,
                        hasAnyActionOnAnyNamespace: () => true,
                    }
                    miscStore.configs = {
                        hiddenLabelsPrefixes: ["system_"]
                    }
                    mockState.data = data

                    const axios = {}
                    axios.get = function() {
                        return Promise.resolve({data: []})
                    }
                    setMockClient(axios);
                },
                template: "<div style='margin:2rem'><story /></div>"
            }
        },
        vueRouter([
        {
            path: "/",
            name: "home",
            component: {template: "<div>home</div>"}
        },
          {
            path: "/flows/update/:namespace/:id?/:flowId?",
            name: "flows/update",
            component: {template: "<div>updateflows</div>"}
          },{
            path: "/executions/update/:namespace/:id?/:flowId?",
            name: "executions/update",
            component: {template: "<div>executions</div>"}
          },
          {
            path: "/executions/:id?/:flowId?",
            name: "executions/list",
            component: {template: "<div>executions</div>"}
          },
          {
            path: "/namespaces/edit/:id",
            name: "namespaces/update",
            component: {template: "<div>namespace</div>"}
          }
        ], {
            initialRoute: "/executions/123/645"
        }),
    ]
}

// Story configuration
export default {
    title: "Components/Executions",
    component: Executions,
    parameters: {
        layout: "fullscreen"
    }
};


// Stories
export const SmallData = {
    decorators: getDecorators(fixtureS),
    args: {
        hidden: [],
        statuses: [],
        isReadOnly: false,
        embed: true,
        topbar: false,
        filter: false
    }
};

export const BiggerData = {
    decorators: getDecorators(fixture),
    args: {
        hidden: [],
        statuses: [],
        topbar: false,
        filter: false
    }
};

const COLUMNS_STORAGE_KEY = "columns_displayExecutionsColumns"

export const TaskIdColumn = {
    decorators: getDecorators({
        ...fixtureS,
        results: [
            {...fixtureS.results[0], lastTaskRun: {taskId: "data_ingestion", attempts: 1}},
            {...fixtureS.results[1], lastTaskRun: {taskId: "hello", attempts: 3}},
        ],
    }),
    beforeEach: () => {
        localStorage.setItem(COLUMNS_STORAGE_KEY, "state.current,taskRunList.taskId")
        return () => localStorage.removeItem(COLUMNS_STORAGE_KEY)
    },
    args: {
        hidden: [],
        statuses: [],
        embed: true,
        topbar: false,
        filter: false
    },
    play: async ({canvasElement}) => {
        const canvas = within(canvasElement)
        const first = await canvas.findByText("data_ingestion")
        await expect(first).toBeVisible()
        await expect(first.closest("tr")).not.toHaveTextContent("(1)")
        await expect(await canvas.findByText(/hello\s*\(3\)/)).toBeVisible()
    }
};

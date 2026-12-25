import {afterAll, beforeEach, describe, expect, test, vi} from "vitest"
import {computed, shallowRef} from "vue"
import {flushPromises} from "@vue/test-utils"
import {createPinia} from "pinia"
import {
    BLOCK_SCHEMA_PATH_INJECTION_KEY,
    FULL_SCHEMA_INJECTION_KEY,
    PARENT_PATH_INJECTION_KEY,
    SCHEMA_DEFINITIONS_INJECTION_KEY,
} from "../injectionKeys"
import {taskComponentsReady} from "./tasks/useBlockComponent"

const LOG = "io.kestra.Log"
const STUB = {type: "object", $stub: true, properties: {type: {const: LOG}}, required: ["type"]}
const FULL = {type: "object", properties: {id: {type: "string"}, type: {const: LOG}, message: {type: "string"}}, required: ["id", "type"]}

const PARALLEL = "io.kestra.Parallel"
const TASKS = `shared-tasks@${PARALLEL}`

const definitions = shallowRef<Record<string, object>>({})
const loadFlowDefinitions = vi.fn()

vi.mock("../../../stores/plugins", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../../stores/plugins")>(),
    usePluginsStore: () => ({
        icons: {},
        allTypes: [],
        get flowStubTypes() {
            return new Set(Object.keys(definitions.value).filter((type) => (definitions.value[type] as {$stub?: boolean}).$stub))
        },
        loadFlowDefinitions,
        load: vi.fn(() => Promise.resolve({})),
        updateDocumentation: vi.fn(),
    }),
}))

vi.mock("../../../stores/playground", () => ({
    usePlaygroundStore: () => ({enabled: false}),
}))

vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({configs: {}}),
}))

import TaskEditor from "./TaskEditor.vue"
import {i18nMount} from "../../../../tests/unit/i18nMount"

afterAll(() => taskComponentsReady())

function completeStub() {
    definitions.value = {...definitions.value, [LOG]: FULL}
    return Promise.resolve()
}

async function mountEditor(blockSchemaPath = "#/definitions/Flow/properties/tasks/items") {
    const schema = computed(() => ({
        $ref: "#/definitions/Flow",
        definitions: {
            Flow: {type: "object", properties: {tasks: {type: "array", items: {anyOf: [{$ref: `#/definitions/${LOG}`}]}}}},
            ...definitions.value,
        },
    }))
    const wrapper = i18nMount(TaskEditor, {
        props: {modelValue: `id: hello\ntype: ${LOG}\n`},
        global: {
            plugins: [createPinia()],
            stubs: {
                PluginSelect: {template: "<div />"},
                KsEditor: {template: "<textarea />"},
            },
            provide: {
                [FULL_SCHEMA_INJECTION_KEY as symbol]: schema,
                [SCHEMA_DEFINITIONS_INJECTION_KEY as symbol]: computed(() => schema.value.definitions),
                [BLOCK_SCHEMA_PATH_INJECTION_KEY as symbol]: computed(() => blockSchemaPath),
                [PARENT_PATH_INJECTION_KEY as symbol]: "tasks",
            },
        },
    })
    await flushPromises()
    return wrapper
}

describe("TaskEditor on a stubbed type", () => {
    beforeEach(() => {
        definitions.value = {[LOG]: STUB}
        loadFlowDefinitions.mockReset()
    })

    test("loads the definition of the selected type and shows its properties", async () => {
        loadFlowDefinitions.mockImplementation(completeStub)

        const wrapper = await mountEditor()

        expect(loadFlowDefinitions).toHaveBeenCalledWith(LOG)
        expect(wrapper.find("[data-test='field-message']").exists()).toBe(true)
    })

    test("shows an error instead of an empty form when the definition cannot be loaded, and retries", async () => {
        loadFlowDefinitions.mockRejectedValueOnce(new Error("network")).mockImplementation(completeStub)

        const wrapper = await mountEditor()

        expect(wrapper.find("[data-test='task-editor-definition-error']").exists()).toBe(true)
        expect(wrapper.find("[data-test='field-id']").exists()).toBe(false)

        await wrapper.find("[data-test='task-editor-definition-retry']").trigger("click")
        await flushPromises()

        expect(wrapper.find("[data-test='task-editor-definition-error']").exists()).toBe(false)
        expect(wrapper.find("[data-test='field-message']").exists()).toBe(true)
    })

    test.each([`${PARALLEL}/properties/tasks/items`, `${TASKS}/items`])("loads the parent definition a nested task is described by, at %s", async (path) => {
        definitions.value = {[LOG]: FULL, [PARALLEL]: {...STUB, properties: {type: {const: PARALLEL}}}}
        let completeParent = () => {}
        loadFlowDefinitions.mockImplementation(() => new Promise<void>((resolve) => {
            completeParent = () => {
                const tasks = {type: "array", items: {anyOf: [{$ref: `#/definitions/${LOG}`}]}}
                definitions.value = {...definitions.value, [PARALLEL]: {type: "object", properties: {type: {const: PARALLEL}, tasks}}, [TASKS]: tasks}
                resolve()
            }
        }))

        const wrapper = await mountEditor(`#/definitions/${path}`)

        expect(loadFlowDefinitions).toHaveBeenCalledExactlyOnceWith(PARALLEL)
        expect(wrapper.find("[data-test='task-editor-definition-skeleton']").exists()).toBe(true)

        completeParent()
        await flushPromises()

        expect(wrapper.find("[data-test='task-editor-definition-skeleton']").exists()).toBe(false)
        expect(wrapper.find("[data-test='field-message']").exists()).toBe(true)
    })
})

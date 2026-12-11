import {describe, test, expect, afterEach} from "vitest"
import {defineComponent, ref, reactive} from "vue"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../tests/unit/i18nMount"

import {useInputsWizard} from "./useInputsWizard"
import {executeFormValuesStorageKey} from "../utils/inputs"
import type {InputMetaData} from "../stores/executions"
import type {Flow} from "../stores/flow"

const FLOW = {namespace: "company.team", id: "my-flow"}

// A flow with one FORM (env.region) + one ungrouped input (name) -> steps: [form, plain, recap].
const FORM_INPUTS = [
    {id: "env", type: "FORM", displayName: "Environment", inputs: [{id: "region", type: "STRING"}]},
    {id: "name", type: "STRING"},
] as unknown as InputMetaData[]

function mountWizard(meta: InputMetaData[], flow?: {tenantId?: string; namespace: string; id: string; revision?: number}, mode: "wizard" | "sections" = "wizard", initialInputs = FORM_INPUTS) {
    let api!: ReturnType<typeof useInputsWizard>
    const inputsValues = reactive<Record<string, unknown>>({})
    const inputsMetaData = ref<InputMetaData[]>(meta)
    const Comp = defineComponent({
        setup() {
            api = useInputsWizard({
                props: {initialInputs, mode, flow: flow as Flow},
                inputsMetaData,
                inputsValues,
                multiSelectInputs: reactive({}),
                inputsValidated: ref(new Set<string>()),
                validateInputs: async () => {},
                onRecapChange: () => {},
            })
            return () => null
        },
    })
    i18nMount(Comp)
    return {api, inputsValues, inputsMetaData}
}

describe("useInputsWizard visited / stepStatus", () => {
    test("active step is process, others wait; no step filled initially", () => {
        const {api} = mountWizard([
            {id: "env.region", type: "STRING", required: true} as InputMetaData,
            {id: "name", type: "STRING", required: true} as InputMetaData,
        ])
        expect(api.isWizard.value).toBe(true)
        expect(api.stepStatus(0)).toBe("process") // currentStep = 0
        expect(api.stepStatus(1)).toBe("wait")
        expect(api.visited.value.size).toBe(0)
    })

    test("goNext marks the passed step visited (filled) and advances active", async () => {
        const {api, inputsValues} = mountWizard([
            {id: "env.region", type: "STRING", required: true} as InputMetaData,
            {id: "name", type: "STRING", required: true} as InputMetaData,
        ])
        inputsValues["env.region"] = "us-east" // make step 0 valid so goNext advances
        await api.goNext()
        await flushPromises()
        expect(api.currentStep.value).toBe(1)
        expect(api.visited.value.has(0)).toBe(true)
        expect(api.stepStatus(0)).toBe("success") // visited + not active
        expect(api.stepStatus(1)).toBe("process") // now active
    })

    test("goNext does NOT advance or mark visited when the step is invalid", async () => {
        const {api} = mountWizard([
            {id: "env.region", type: "STRING", required: true} as InputMetaData,
            {id: "name", type: "STRING", required: true} as InputMetaData,
        ])
        // env.region has no value -> stepIsValid false
        await api.goNext()
        await flushPromises()
        expect(api.currentStep.value).toBe(0)
        expect(api.visited.value.size).toBe(0)
    })
})

describe("useInputsWizard persistValues / restorePersistedValues", () => {
    const storageKey = executeFormValuesStorageKey(FLOW)!

    afterEach(() => localStorage.removeItem(storageKey))

    test("persistValues never writes SECRET values to localStorage", () => {
        const {api, inputsValues} = mountWizard(
            [
                {id: "env.region", type: "STRING", required: true} as InputMetaData,
                {id: "name", type: "SECRET", required: true} as InputMetaData,
            ],
            FLOW,
        )
        inputsValues["env.region"] = "us-east"
        inputsValues["name"] = "s3cr3t-token"

        api.persistValues()

        const stored = JSON.parse(localStorage.getItem(storageKey)!)
        expect(stored).toEqual({"env.region": "us-east"})
        expect(JSON.stringify(stored)).not.toContain("s3cr3t-token")
    })

    test("restorePersistedValues leaves SECRET fields unset after a reload", () => {
        localStorage.setItem(storageKey, JSON.stringify({"env.region": "us-east"}))
        const {api, inputsValues} = mountWizard(
            [
                {id: "env.region", type: "STRING", required: true} as InputMetaData,
                {id: "name", type: "SECRET", required: true} as InputMetaData,
            ],
            FLOW,
        )

        api.restorePersistedValues()

        expect(inputsValues["env.region"]).toBe("us-east")
        expect(inputsValues["name"]).toBeUndefined()
    })

    test("restorePersistedValues ignores keys that are not declared inputs (mass-assignment guard)", () => {
        localStorage.setItem(storageKey, JSON.stringify({
            "env.region": "us-east",
            "__proto__": {polluted: "yes"},
            "notAnInput": "should be dropped",
        }))
        const {api, inputsValues} = mountWizard(
            [{id: "env.region", type: "STRING", required: true} as InputMetaData],
            FLOW,
        )

        api.restorePersistedValues()

        expect(inputsValues["env.region"]).toBe("us-east")
        expect(inputsValues["notAnInput"]).toBeUndefined()
        expect(({} as Record<string, unknown>).polluted).toBeUndefined()
    })
})

describe("useInputsWizard sections", () => {
    test("keeps every input on one page and heads a FORM at the first of its inputs the form shows", () => {
        const {api, inputsMetaData} = mountWizard([
            {id: "env.region", type: "STRING"} as InputMetaData,
            {id: "name", type: "STRING"} as InputMetaData,
        ], undefined, "sections")

        expect(api.isWizard.value).toBe(false)
        expect(api.visibleInputs.value.map(input => input.id)).toEqual(["env.region", "name"])
        expect([...api.sectionStarts.value].map(([id, [section]]) => [id, section.kind, section.displayName])).toEqual([
            ["env.region", "form", "Environment"],
            ["name", "plain", undefined],
        ])

        inputsMetaData.value = [{id: "name", type: "STRING"} as InputMetaData]
        expect(api.sectionStarts.value.size).toBe(0)
    })

    test("ends a section before ungrouped inputs even when the FORM right before them shows nothing", () => {
        const inputs = [
            {id: "env", type: "FORM", displayName: "Environment", inputs: [{id: "region", type: "STRING"}]},
            {id: "owner", type: "FORM", displayName: "Owner", inputs: [{id: "team", type: "STRING"}]},
            {id: "name", type: "STRING"},
        ] as unknown as InputMetaData[]
        const {api} = mountWizard([
            {id: "env.region", type: "STRING"} as InputMetaData,
            {id: "name", type: "STRING"} as InputMetaData,
        ], undefined, "sections", inputs)

        expect([...api.sectionStarts.value].map(([id, [section]]) => [id, section.kind])).toEqual([["env.region", "form"], ["name", "plain"]])
    })

    test("heads nothing in the wizard, which titles its steps itself", () => {
        const {api} = mountWizard([{id: "env.region", type: "STRING"} as InputMetaData])

        expect(api.sectionStarts.value.size).toBe(0)
    })
})

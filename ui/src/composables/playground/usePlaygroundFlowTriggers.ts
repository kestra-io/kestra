import {computed, ref, toValue, watch, type MaybeRefOrGetter} from "vue"
import {State} from "@kestra-io/design-system"
import {useClient} from "@kestra-io/kestra-sdk"
import {apiUrl} from "override/utils/route"
import type {Execution} from "../../stores/executions"

export type FlowTriggerOutcome = "WOULD_START" | "MAY_START" | "WOULD_FAIL"

export interface FlowTriggerPreviewInput {
    id: string
    type?: string
    value?: unknown
    source: "TRIGGER" | "DEFAULT" | "NONE"
    expression?: string
    error?: string
}

export interface FlowTriggerPreviewFlow {
    namespace: string
    flowId: string
    triggerId: string
    outcome: FlowTriggerOutcome
    waitsFor: {namespace?: string, flowId?: string}[]
    inputs: FlowTriggerPreviewInput[]
}

export interface FlowTriggerPreview {
    evaluated: boolean
    listeners: number
    flows: FlowTriggerPreviewFlow[]
}

// A killed run shows nothing, and every other state is one the run is still moving through.
const PREVIEWED_STATES: string[] = [State.SUCCESS, State.WARNING, State.FAILED, State.PAUSED, State.BREAKPOINT]

/** The flows a normal execution would have started for the given Playground run, reloaded each time the run settles. */
export function usePlaygroundFlowTriggers(execution: MaybeRefOrGetter<Execution | undefined>) {
    const axios = useClient()
    const preview = ref<FlowTriggerPreview>()
    const failed = ref(false)
    let sequence = 0

    const settledRun = computed(() => {
        const current = toValue(execution)
        return current?.kind === "PLAYGROUND" && PREVIEWED_STATES.includes(current.state.current)
            ? `${current.id}:${current.state.current}`
            : undefined
    })

    async function load() {
        const run = ++sequence
        const executionId = settledRun.value?.split(":")[0]
        preview.value = undefined
        failed.value = false
        if (!executionId) return

        try {
            const {data} = await axios.get<FlowTriggerPreview>(`${apiUrl()}/executions/${executionId}/flow-triggers`)
            if (run === sequence) preview.value = data
        } catch {
            if (run === sequence) failed.value = true
        }
    }

    watch(settledRun, load, {immediate: true})

    return {preview, failed, reload: load}
}

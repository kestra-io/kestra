import {computed, ref, watch} from "vue"
import {defineStore} from "pinia"

import {TOUR_FLOW_ID, TOUR_NAMESPACE, TOUR_REPORT_FLOW_ID, type TourTaskRunner} from "../components/onboarding/tour/tourFlows"

export type ProductTourStatus = "not_started" | "in_progress" | "completed" | "skipped";
export type ProductTourMode = "guided" | null;

export interface TourProgress {
    namespace: string;
    flowId: string;
    reportFlowId: string;
    introSeen: boolean;
    minimized: boolean;
    menuDismissed: boolean;
    blueprintsNudgeDismissed: boolean;
    webhookKey: string | null;
    eventWatchSince: string | null;
    reportFlowCreated: boolean;
    editorPanelsBackup: string | null;
    editorPanelsRemembered: boolean;
    lastExecutionId: string | null;
    failedExecutionId: string | null;
    restartedExecutionId: string | null;
    eventExecutionId: string | null;
    rejectedExecutionId: string | null;
    taskRunner: TourTaskRunner;
    generatedFlowYaml: string | null;
}

interface ProductTourState {
    status: ProductTourStatus;
    mode: ProductTourMode;
    scope: string | null;
    guideId: string | null;
    currentStepId: string | null;
    startedAt: string | null;
    completedAt: string | null;
    tour: TourProgress;
    /** Free-form progress owned by the active variant, which knows its own shape. */
    data: Record<string, unknown>;
}

const STORAGE_KEY = "kestra.productTour.state"

const defaultTourState = (): TourProgress => ({
    namespace: TOUR_NAMESPACE,
    flowId: TOUR_FLOW_ID,
    reportFlowId: TOUR_REPORT_FLOW_ID,
    introSeen: false,
    minimized: false,
    menuDismissed: false,
    blueprintsNudgeDismissed: false,
    webhookKey: null,
    eventWatchSince: null,
    reportFlowCreated: false,
    editorPanelsBackup: null,
    editorPanelsRemembered: false,
    lastExecutionId: null,
    failedExecutionId: null,
    restartedExecutionId: null,
    eventExecutionId: null,
    rejectedExecutionId: null,
    taskRunner: "docker",
    generatedFlowYaml: null,
})

const defaultState = (): ProductTourState => ({
    status: "not_started",
    mode: null,
    scope: null,
    guideId: null,
    currentStepId: null,
    startedAt: null,
    completedAt: null,
    tour: defaultTourState(),
    data: {},
})

export const useProductTourStore = defineStore("productTour", () => {
    const state = ref<ProductTourState>(defaultState())

    const isGuidedActive = computed(
        () => state.value.mode === "guided" && state.value.status === "in_progress",
    )

    const isDismissed = computed(
        () => state.value.status === "completed" || state.value.tour.menuDismissed,
    )

    const canAutoStart = computed(
        () => state.value.status === "not_started" && !isDismissed.value,
    )

    const dismissMenuEntry = () => {
        state.value.tour = {...state.value.tour, menuDismissed: true}
    }

    const dismissBlueprintsNudge = () => {
        state.value.tour = {...state.value.tour, blueprintsNudgeDismissed: true}
    }

    /**
     * There is a single persisted state, so a scope change resets it rather than resuming someone
     * else's tour halfway through. A null scope adopts the new one, so an upgrade keeps live progress.
     */
    const syncScope = (scope?: string | null) => {
        if (!scope) {
            return
        }
        if (state.value.scope && state.value.scope !== scope) {
            state.value = defaultState()
        }
        state.value.scope = scope
    }

    const load = () => {
        const persisted = localStorage.getItem(STORAGE_KEY)
        if (!persisted) {
            return
        }
        try {
            const parsed = JSON.parse(persisted)
            state.value = {
                ...defaultState(),
                ...parsed,
                tour: {...defaultTourState(), ...(parsed?.tour ?? {})},
                data: {...(parsed?.data ?? {})},
            }
        } catch {
            state.value = defaultState()
        }
    }

    const persist = () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(state.value))
    }

    const reset = () => {
        state.value = defaultState()
    }

    const startGuided = (variant: {id: string; scenes: {id: string}[]}) => {
        const {menuDismissed, blueprintsNudgeDismissed} = state.value.tour
        state.value = {
            ...defaultState(),
            scope: state.value.scope,
            status: "in_progress",
            mode: "guided",
            guideId: variant.id,
            currentStepId: variant.scenes[0]?.id ?? null,
            startedAt: new Date().toISOString(),
            tour: {...defaultTourState(), menuDismissed, blueprintsNudgeDismissed},
        }
    }

    const resumeGuided = (variant: {id: string; scenes: {id: string}[]}) => {
        if (state.value.status === "completed") {
            return false
        }
        if (state.value.status === "in_progress" && state.value.mode === "guided" && state.value.guideId === variant.id) {
            return false
        }
        const hasSavedStep = state.value.status === "skipped"
            && (state.value.guideId === null || state.value.guideId === variant.id)
            && variant.scenes.some((scene) => scene.id === state.value.currentStepId)
        if (!hasSavedStep) {
            startGuided(variant)
            return true
        }
        state.value.status = "in_progress"
        state.value.mode = "guided"
        state.value.guideId = variant.id
        state.value.completedAt = null
        return true
    }

    const skip = () => {
        state.value.status = "skipped"
        state.value.completedAt = new Date().toISOString()
    }

    const complete = () => {
        state.value.status = "completed"
        state.value.completedAt = new Date().toISOString()
    }

    const setStep = (stepId: string) => {
        state.value.currentStepId = stepId
    }

    const setTourState = (patch: Partial<TourProgress>) => {
        state.value.tour = {...state.value.tour, ...patch}
    }

    const setData = (patch: Record<string, unknown>) => {
        state.value.data = {...state.value.data, ...patch}
    }

    load()
    watch(state, persist, {deep: true})

    return {
        state,
        isGuidedActive,
        isDismissed,
        canAutoStart,
        reset,
        startGuided,
        resumeGuided,
        skip,
        complete,
        setStep,
        setTourState,
        setData,
        syncScope,
        dismissMenuEntry,
        dismissBlueprintsNudge,
    }
})

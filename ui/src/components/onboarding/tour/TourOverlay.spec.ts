import {afterAll, afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises, type VueWrapper} from "@vue/test-utils"
import {createMemoryHistory, createRouter, type Router} from "vue-router"
import {createPinia, setActivePinia} from "pinia"
import {defineComponent, h} from "vue"

import {i18nMount} from "../../../../tests/unit/i18nMount"
import {TOUR_FLOW_ID, TOUR_NAMESPACE, tourFlowSource} from "./tourFlows"
import {TOUR_SCENES} from "./tourScenes"

const mocks = vi.hoisted(() => ({
    actions: {} as Record<string, ReturnType<typeof vi.fn>>,
    trackOnboarding: vi.fn(),
    eligible: vi.fn(),
    autoStartEligible: undefined as ReturnType<typeof vi.fn> | undefined,
    miscStore: undefined as {
        configs: Record<string, unknown>;
        copilotPromptReadonly: boolean;
        copilotTurnRunning: boolean;
        copilotTurnResult: {draftYaml?: string; draftId?: string; error?: boolean} | null;
    } | undefined,
}))

vi.mock("override/components/onboarding/tour/useTourVariant", async () => {
    const {TOUR_SCENES: scenes} = await import("./tourScenes")
    const {defineComponent: define, h: render} = await import("vue")
    return {
        useTourVariant: () => ({
            id: "product_tour",
            i18nPrefix: "onboarding.tour",
            scenes,
            finale: define({setup: () => () => render("div")}),
            autoStartRoute: "ai",
            eligible: mocks.eligible,
            ...(mocks.autoStartEligible ? {autoStartEligible: mocks.autoStartEligible} : {}),
            useActions: () => mocks.actions,
        }),
    }
})
vi.mock("override/stores/misc", async () => {
    const {reactive} = await import("vue")
    mocks.miscStore = reactive({
        configs: {},
        copilotPromptReadonly: false,
        copilotTurnRunning: false,
        copilotTurnResult: null,
    })
    return {useMiscStore: () => mocks.miscStore}
})
vi.mock("../../../composables/useOnboardingAnalytics", () => ({
    useOnboardingAnalytics: () => ({trackOnboarding: mocks.trackOnboarding}),
}))
vi.mock("../../../utils/toast", () => ({useToast: () => ({success: vi.fn()})}))

import TourOverlay from "./TourOverlay.vue"
import {useProductTourStore} from "../../../stores/productTour"

const Page = defineComponent({setup: () => () => h("div")})

const executionPath = (id: string, tab: string) => `/executions/${TOUR_NAMESPACE}/${TOUR_FLOW_ID}/${id}/${tab}`

const createTestRouter = () => createRouter({
    history: createMemoryHistory(),
    routes: [
        {path: "/", name: "home", component: Page},
        {path: "/ai", name: "ai", component: Page},
        {path: "/executions/:namespace/:flowId/:id/gantt", name: "executions/update/gantt", component: Page},
        {path: "/executions/:namespace/:flowId/:id/logs", name: "executions/update/logs", component: Page},
        {path: "/executions/:namespace/:flowId/:id/outputs", name: "executions/update/outputs", component: Page},
    ],
})

const execution = (id: string, state: string) => ({id, state: {current: state}})

const installLocalStorage = () => {
    const entries = new Map<string, string>()
    vi.stubGlobal("localStorage", {
        getItem: (key: string) => entries.get(key) ?? null,
        setItem: (key: string, value: string) => void entries.set(key, value),
        removeItem: (key: string) => void entries.delete(key),
        clear: () => entries.clear(),
    })
}

describe("TourOverlay", () => {
    let router: Router
    let wrapper: VueWrapper | undefined

    beforeEach(async () => {
        installLocalStorage()
        vi.stubGlobal("matchMedia", () => ({matches: true}))
        setActivePinia(createPinia())

        Object.assign(mocks.actions, {
            tourFlowExists: vi.fn().mockResolvedValue(false),
            removeReportFlow: vi.fn().mockResolvedValue(undefined),
            applySource: vi.fn().mockResolvedValue(undefined),
            executeFlow: vi.fn(),
            waitForExecution: vi.fn(),
            dockerUnavailable: vi.fn().mockResolvedValue(false),
            openExecution: vi.fn().mockResolvedValue(undefined),
            restoreEditorPanels: vi.fn(),
            showDocsPanel: vi.fn(),
            openEditorWith: vi.fn().mockResolvedValue(undefined),
            clearCopilotPromptLock: vi.fn(),
            openCopilotDock: vi.fn(),
            closeContextDrawer: vi.fn(),
            canUseCopilot: vi.fn().mockResolvedValue(false),
            prepareCopilotPrompt: vi.fn(() => {
                if (mocks.miscStore) mocks.miscStore.copilotPromptReadonly = true
            }),
            openCopilot: vi.fn().mockResolvedValue(undefined),
            generateFlow: vi.fn().mockResolvedValue(undefined),
            sendAndAwaitCopilotTurn: vi.fn().mockResolvedValue(null),
        })
        if (mocks.miscStore) {
            mocks.miscStore.copilotPromptReadonly = false
            mocks.miscStore.copilotTurnRunning = false
            mocks.miscStore.copilotTurnResult = null
        }
        mocks.trackOnboarding.mockReset()
        mocks.eligible.mockReset().mockResolvedValue(true)
        mocks.autoStartEligible = undefined

        router = createTestRouter()
        await router.push("/")
        await router.isReady()
    })

    afterEach(() => {
        wrapper?.unmount()
        wrapper = undefined
    })

    afterAll(() => {
        vi.unstubAllGlobals()
    })

    const mountOnFlowGenerated = async () => {
        const store = useProductTourStore()
        store.startGuided({id: "product_tour", scenes: TOUR_SCENES})
        store.setTourState({introSeen: true})
        store.setStep("flow_generated")

        wrapper = i18nMount(TourOverlay, {global: {plugins: [router]}, attachTo: document.body})
        await flushPromises()
        return store
    }

    const find = (selector: string) => document.body.querySelector<HTMLElement>(selector)
    const click = async (selector: string) => {
        find(selector)?.click()
        await flushPromises()
    }
    const goTo = async (path: string) => {
        await router.push(path)
        await flushPromises()
    }

    it("does not advance when the user opens the tabs of a failed execution", async () => {
        mocks.actions.waitForExecution.mockResolvedValue(execution("exec-1", "FAILED"))
        const store = await mountOnFlowGenerated()

        await goTo(executionPath("exec-1", "gantt"))
        await goTo(executionPath("exec-1", "logs"))
        await goTo(executionPath("exec-1", "outputs"))

        expect(store.state.currentStepId).toBe("flow_generated")
        expect(mocks.actions.waitForExecution).toHaveBeenCalledTimes(1)
        expect(find("[data-test=tour-error-recovery]")).toBeNull()
        expect(document.body.textContent).toContain("onboarding.tour.errors.first_execution")
    })

    it("advances when the execution the user started succeeds", async () => {
        mocks.actions.waitForExecution.mockResolvedValue(execution("exec-1", "SUCCESS"))
        const store = await mountOnFlowGenerated()

        await goTo(executionPath("exec-1", "gantt"))

        expect(store.state.currentStepId).toBe("first_execution")
        expect(store.state.tour.lastExecutionId).toBe("exec-1")
    })

    it("verifies a new execution after a failed one", async () => {
        mocks.actions.waitForExecution
            .mockResolvedValueOnce(execution("exec-1", "FAILED"))
            .mockResolvedValueOnce(execution("exec-2", "SUCCESS"))
        const store = await mountOnFlowGenerated()

        await goTo(executionPath("exec-1", "gantt"))
        await goTo(executionPath("exec-2", "gantt"))

        expect(store.state.currentStepId).toBe("first_execution")
    })

    it("offers to run without Docker, then runs the example on the Process runner", async () => {
        mocks.actions.dockerUnavailable.mockResolvedValue(true)
        mocks.actions.executeFlow
            .mockResolvedValueOnce(execution("exec-1", "FAILED"))
            .mockResolvedValueOnce(execution("exec-2", "SUCCESS"))
        const store = await mountOnFlowGenerated()

        await click("[data-test=tour-next]")

        expect(document.body.textContent).toContain("onboarding.tour.errors.docker_unavailable")
        expect(find("[data-test=tour-error-help]")?.getAttribute("href"))
            .toContain("https://kestra.io/docs/installation/docker")
        expect(mocks.actions.applySource.mock.calls[0][0]).not.toContain("taskRunner")

        await click("[data-test=tour-error-recovery]")

        expect(store.state.tour.taskRunner).toBe("process")
        expect(mocks.actions.applySource.mock.calls[1][0]).toContain("type: io.kestra.plugin.core.runner.Process")
        expect(store.state.currentStepId).toBe("first_execution")
        expect(mocks.trackOnboarding).toHaveBeenCalledWith(expect.objectContaining({event: "tour_docker_unavailable"}))
        expect(mocks.trackOnboarding).toHaveBeenCalledWith(expect.objectContaining({event: "tour_docker_fallback"}))
    })

    it("says the execution is still running, blocks a second run, and stops waiting on skip", async () => {
        let signal: AbortSignal | undefined
        mocks.actions.executeFlow.mockImplementation((_flowId: string, options: {signal: AbortSignal; onStillRunning: () => void}) => {
            signal = options.signal
            options.onStillRunning()
            return new Promise((_resolve, reject) => {
                options.signal.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")))
            })
        })
        const store = await mountOnFlowGenerated()

        await click("[data-test=tour-next]")

        expect(find("[data-test=tour-notice]")?.textContent).toContain("onboarding.tour.notices.still_running")
        expect(find("[data-test=tour-next]")?.hasAttribute("disabled")).toBe(true)
        expect(mocks.actions.executeFlow).toHaveBeenCalledTimes(1)

        await click("[data-test=tour-skip]")

        expect(signal?.aborted).toBe(true)
        expect(store.state.status).toBe("skipped")
        expect(find("[data-test=tour-notice]")).toBeNull()
    })

    it("verifies an execution the user starts while another one is still being verified", async () => {
        let finishFirst: (value: unknown) => void = () => {}
        mocks.actions.waitForExecution
            .mockReturnValueOnce(new Promise((resolve) => (finishFirst = resolve)))
            .mockResolvedValueOnce(execution("exec-2", "SUCCESS"))
        const store = await mountOnFlowGenerated()

        await goTo(executionPath("exec-1", "gantt"))
        await goTo(executionPath("exec-2", "gantt"))
        finishFirst(execution("exec-1", "FAILED"))
        await flushPromises()

        expect(mocks.actions.waitForExecution).toHaveBeenCalledTimes(2)
        expect(store.state.currentStepId).toBe("first_execution")
    })

    it("leaves no error behind when the tour is skipped while an execution is being verified", async () => {
        let signal: AbortSignal | undefined
        mocks.actions.waitForExecution.mockImplementation((_id: string, options: {signal: AbortSignal}) => {
            signal = options.signal
            return new Promise((_resolve, reject) => {
                options.signal.addEventListener("abort", () => reject(new DOMException("The wait was aborted.", "AbortError")))
            })
        })
        const store = await mountOnFlowGenerated()

        await goTo(executionPath("exec-1", "gantt"))
        await click("[data-test=tour-skip]")
        store.state.status = "in_progress"
        await flushPromises()

        expect(signal?.aborted).toBe(true)
        expect(mocks.actions.waitForExecution).toHaveBeenCalledTimes(1)
        expect(document.body.textContent).not.toContain("The wait was aborted.")
    })

    it("resumes a skipped tour at the stopped scene without deleting the report flow", async () => {
        const store = useProductTourStore()
        store.startGuided({id: "product_tour", scenes: TOUR_SCENES})
        store.setTourState({introSeen: true})
        store.setStep("add_task")
        store.skip()

        wrapper = i18nMount(TourOverlay, {global: {plugins: [router]}, attachTo: document.body})
        await flushPromises()

        await goTo("/?tour=resume")

        expect(router.currentRoute.value.query.tour).toBeUndefined()
        expect(store.isGuidedActive).toBe(true)
        expect(store.state.currentStepId).toBe("add_task")
        expect(mocks.actions.removeReportFlow).not.toHaveBeenCalled()
        expect(mocks.actions.openEditorWith).toHaveBeenCalledTimes(1)
    })

    it("waits for a click before running the saved step of a tour resumed from a link", async () => {
        const store = useProductTourStore()
        store.startGuided({id: "product_tour", scenes: TOUR_SCENES})
        store.setTourState({introSeen: true})
        store.skip()
        await router.push("/?tour=resume")

        wrapper = i18nMount(TourOverlay, {global: {plugins: [router]}, attachTo: document.body})
        await flushPromises()

        expect(store.isGuidedActive).toBe(true)
        expect(store.state.currentStepId).toBe("copilot")
        expect(mocks.actions.removeReportFlow).not.toHaveBeenCalled()
    })

    it("starts fresh from the intro when ?tour=start is navigated to after skipping", async () => {
        const store = useProductTourStore()
        store.startGuided({id: "product_tour", scenes: TOUR_SCENES})
        store.setTourState({introSeen: true})
        store.setStep("add_task")
        store.skip()

        wrapper = i18nMount(TourOverlay, {global: {plugins: [router]}, attachTo: document.body})
        await flushPromises()

        await goTo("/?tour=start")

        expect(store.isGuidedActive).toBe(true)
        expect(store.state.currentStepId).toBe("copilot")
        expect(store.state.tour.introSeen).toBe(false)
    })

    it("does not reopen a completed tour on ?tour=resume", async () => {
        const store = useProductTourStore()
        store.startGuided({id: "product_tour", scenes: TOUR_SCENES})
        store.setTourState({introSeen: true})
        store.complete()

        wrapper = i18nMount(TourOverlay, {global: {plugins: [router]}, attachTo: document.body})
        await flushPromises()

        await goTo("/?tour=resume")

        expect(store.state.status).toBe("completed")
        expect(store.isGuidedActive).toBe(false)
        expect(mocks.actions.removeReportFlow).not.toHaveBeenCalled()
    })

    describe("on the auto-start route", () => {
        const landOnAutoStartRoute = async () => {
            await router.push("/ai")
            wrapper = i18nMount(TourOverlay, {global: {plugins: [router]}, attachTo: document.body})
            await flushPromises()
            return useProductTourStore()
        }

        it("does not start the tour when the variant's auto-start check answers false, even while it is eligible", async () => {
            mocks.autoStartEligible = vi.fn().mockResolvedValue(false)

            const store = await landOnAutoStartRoute()

            expect(store.state.status).toBe("not_started")
            expect(mocks.eligible).not.toHaveBeenCalled()
        })

        it("starts the tour when the variant's auto-start check answers true", async () => {
            mocks.autoStartEligible = vi.fn().mockResolvedValue(true)

            const store = await landOnAutoStartRoute()

            expect(store.isGuidedActive).toBe(true)
        })

        it("does not start the tour when the variant's auto-start check fails", async () => {
            mocks.autoStartEligible = vi.fn().mockRejectedValue(new Error("The check failed."))

            const store = await landOnAutoStartRoute()

            expect(store.state.status).toBe("not_started")
        })

        it("reads eligible when the variant has no auto-start check", async () => {
            const store = await landOnAutoStartRoute()

            expect(mocks.eligible).toHaveBeenCalledTimes(1)
            expect(store.isGuidedActive).toBe(true)
        })
    })

    describe("from a tour link", () => {
        const openLink = async (mode: string) => {
            await router.push(`/?tour=${mode}`)
            wrapper = i18nMount(TourOverlay, {global: {plugins: [router]}, attachTo: document.body})
            await flushPromises()
            return useProductTourStore()
        }

        it("does not start the tour from an auto link when the variant's auto-start check answers false, and drops the query", async () => {
            mocks.autoStartEligible = vi.fn().mockResolvedValue(false)

            const store = await openLink("auto")

            expect(store.state.status).toBe("not_started")
            expect(router.currentRoute.value.query.tour).toBeUndefined()
        })

        it("does not start the tour from an auto link when the variant's auto-start check fails", async () => {
            mocks.autoStartEligible = vi.fn().mockRejectedValue(new Error("The check failed."))

            const store = await openLink("auto")

            expect(store.state.status).toBe("not_started")
        })

        it("starts the tour from an auto link when the variant's auto-start check answers true", async () => {
            mocks.autoStartEligible = vi.fn().mockResolvedValue(true)

            const store = await openLink("auto")

            expect(store.isGuidedActive).toBe(true)
        })

        it("starts the tour from an auto link without reading eligible when the variant has no auto-start check", async () => {
            const store = await openLink("auto")

            expect(store.isGuidedActive).toBe(true)
            expect(mocks.eligible).not.toHaveBeenCalled()
        })

        it("starts the tour from a start link whatever the variant's auto-start check answers", async () => {
            mocks.autoStartEligible = vi.fn().mockResolvedValue(false)

            const store = await openLink("start")

            expect(store.isGuidedActive).toBe(true)
            expect(mocks.autoStartEligible).not.toHaveBeenCalled()
        })
    })

    describe("copilot scenes", () => {
        const mountOnScene = async (stepId: "copilot" | "flow_generated" | "add_task") => {
            const store = useProductTourStore()
            store.startGuided({id: "product_tour", scenes: TOUR_SCENES})
            store.setTourState({introSeen: true})
            store.setStep(stepId)

            wrapper = i18nMount(TourOverlay, {global: {plugins: [router]}, attachTo: document.body})
            await flushPromises()
            return store
        }

        it("renders fallback copy when AI Copilot is unavailable", async () => {
            mocks.actions.canUseCopilot.mockResolvedValue(false)
            await mountOnScene("copilot")

            expect(document.body.textContent).toContain("onboarding.tour.scenes.copilot.fallback.body")
            expect(document.body.textContent).toContain("onboarding.tour.scenes.copilot.fallback.next")
        })

        it("falls back to the ready-made flow when Copilot returns an invalid draft", async () => {
            mocks.actions.canUseCopilot.mockResolvedValue(true)
            mocks.actions.sendAndAwaitCopilotTurn.mockResolvedValue({draftYaml: "id: other"})
            const store = await mountOnScene("copilot")

            expect(document.body.textContent).toContain("onboarding.tour.scenes.copilot.body")
            await click("[data-test=tour-next]")

            expect(mocks.actions.generateFlow).toHaveBeenCalledWith(undefined)
            expect(store.state.currentStepId).toBe("flow_generated")
        })

        it("uses the Copilot-generated flow when it matches what the tour needs", async () => {
            const generated = tourFlowSource.generated("docker")
            mocks.actions.canUseCopilot.mockResolvedValue(true)
            mocks.actions.sendAndAwaitCopilotTurn.mockResolvedValue({draftYaml: generated})
            const store = await mountOnScene("copilot")

            await click("[data-test=tour-next]")

            expect(mocks.actions.generateFlow).toHaveBeenCalledWith(generated)
            expect(store.state.currentStepId).toBe("flow_generated")
        })

        it("injects the typo into a valid add_task Copilot draft and falls back on an invalid one", async () => {
            const fixed = tourFlowSource.withFixedNotify("docker")
            mocks.actions.canUseCopilot.mockResolvedValue(true)
            mocks.actions.sendAndAwaitCopilotTurn.mockResolvedValue({draftYaml: fixed})
            const store = await mountOnScene("add_task")

            await click("[data-test=tour-next]")

            expect(mocks.actions.openEditorWith).toHaveBeenLastCalledWith(
                expect.stringContaining("vars.revenu }}"),
            )
            expect(store.state.currentStepId).toBe("editor_help")

            store.setStep("add_task")
            await flushPromises()
            mocks.actions.openEditorWith.mockClear()
            mocks.actions.sendAndAwaitCopilotTurn.mockResolvedValue({draftYaml: "id: wrong"})

            await click("[data-test=tour-next]")

            expect(mocks.actions.openEditorWith).toHaveBeenLastCalledWith(
                tourFlowSource.withBrokenNotify("docker"),
            )
        })

        it("does not generate the flow or advance if the tour is skipped during a Copilot turn", async () => {
            let resolveTurn!: (value: {draftYaml: string}) => void
            mocks.actions.canUseCopilot.mockResolvedValue(true)
            mocks.actions.sendAndAwaitCopilotTurn.mockReturnValue(new Promise((resolve) => {
                resolveTurn = resolve
            }))
            const store = await mountOnScene("copilot")

            await click("[data-test=tour-next]")
            await click("[data-test=tour-skip]")
            expect(store.state.status).toBe("skipped")

            resolveTurn({draftYaml: tourFlowSource.generated("docker")})
            await flushPromises()

            expect(mocks.actions.generateFlow).not.toHaveBeenCalled()
            expect(store.state.currentStepId).toBe("copilot")
        })

        it("ignores a late copilotTurnResult once the prompt lock has been cleared", async () => {
            const store = await mountOnScene("flow_generated")
            if (mocks.miscStore) {
                mocks.miscStore.copilotPromptReadonly = false
                mocks.miscStore.copilotTurnResult = {draftYaml: tourFlowSource.generated("docker")}
            }
            await flushPromises()

            expect(mocks.actions.applySource).not.toHaveBeenCalled()
            expect(store.state.currentStepId).toBe("flow_generated")
        })
    })
})

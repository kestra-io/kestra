import {vi} from "vitest"
import {flushPromises, type VueWrapper} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {createMemoryHistory, createRouter, type Router} from "vue-router"
import {KsNotification} from "@kestra-io/design-system"
import TriggerFlow from "../../src/components/flows/TriggerFlow.vue"
import {i18nMount} from "./i18nMount"
import en from "../../src/translations/en.json"
import installUnsavedGuard from "../../src/utils/unsavedChange"
import {EXECUTION_TAB_ROUTES} from "../../src/components/executions/executionTabs"
import {executeFlowBehaviours, storageKeys} from "../../src/utils/constants"
import {useExecutionsStore} from "../../src/stores/executions"
import {useFlowStore} from "../../src/stores/flow"
import {useUnsavedChangesStore} from "../../src/stores/unsavedChanges"

export const NAMESPACE = "company.team"
export const FLOW_ID = "daily_report"
export const EDITOR_PATH = `/main/flows/edit/${NAMESPACE}/${FLOW_ID}`
export const EXECUTION_PATH = `/main/executions/${NAMESPACE}/${FLOW_ID}/execution_1`
export const SAVED_SOURCE = `id: ${FLOW_ID}\nnamespace: ${NAMESPACE}\ntasks:\n  - id: hello\n    type: io.kestra.plugin.core.log.Log\n    message: Hello\n`
export const EDITED_SOURCE = SAVED_SOURCE.replace("message: Hello", "message: Hello, edited")

const Empty = {render: () => null}

export interface Scenario {
    edited: boolean
    revision?: number
    draft?: boolean
    newTab?: boolean
    errors?: boolean
    readOnly?: boolean
    withoutInputs?: boolean
    editorActions?: boolean
    saveSucceeds?: boolean
    editingAnotherFlow?: boolean
    abandoned?: boolean
}

let wrapper: VueWrapper | undefined

export async function cleanup() {
    wrapper?.unmount()
    wrapper = undefined
    KsNotification.closeAll()
    await flushPromises()
    vi.restoreAllMocks()
    localStorage.removeItem(storageKeys.EXECUTE_FLOW_BEHAVIOUR)
    document.body.innerHTML = ""
    document.body.className = ""
}

function buildRouter(): Router {
    return createRouter({
        history: createMemoryHistory(),
        routes: [
            {path: "/:tenant/flows/edit/:namespace/:id/:tab?", name: "flows/update", component: Empty},
            {
                path: "/:tenant/executions/:namespace/:flowId/:id",
                name: "executions/update",
                component: Empty,
                children: EXECUTION_TAB_ROUTES.map(route => ({name: route.name, path: route.path, component: Empty})),
            },
        ],
    })
}

export async function settle() {
    await flushPromises()
    await new Promise(resolve => setTimeout(resolve, 20))
    await flushPromises()
}

export function isClosed(dialog: HTMLElement | null) {
    return !dialog || dialog.closest<HTMLElement>("[style*=\"display: none\"]") !== null
}

export async function openExecuteModal({
    edited,
    revision = 12,
    draft = false,
    newTab = false,
    errors = false,
    readOnly = false,
    withoutInputs = false,
    editorActions = false,
    saveSucceeds = true,
    editingAnotherFlow = false,
    abandoned = false,
}: Scenario) {
    if (newTab) {
        localStorage.setItem(storageKeys.EXECUTE_FLOW_BEHAVIOUR, executeFlowBehaviours.NEW_TAB)
    }
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = buildRouter()
    installUnsavedGuard({config: {globalProperties: {$t: (key: string) => key}}}, router)
    await router.push(EDITOR_PATH)

    const flowStore = useFlowStore()
    const executionsStore = useExecutionsStore()
    const unsavedChangesStore = useUnsavedChangesStore()
    let latestRevision = revision
    const latestFlow = () => ({
        id: FLOW_ID,
        namespace: NAMESPACE,
        revision: latestRevision,
        disabled: false,
        draft,
        deleted: false,
        inputs: withoutInputs ? [] : [{id: "environment", type: "STRING", defaults: "production"}],
        tasks: [{id: "hello", type: "io.kestra.plugin.core.log.Log"}],
        triggers: [],
    })
    const readOnlyLabels = readOnly ? [{key: "system.readOnly", value: "true"}] : []
    flowStore.flow = {...latestFlow(), id: editingAnotherFlow ? "other_flow" : FLOW_ID, labels: readOnlyLabels, source: SAVED_SOURCE} as never
    flowStore.flowYamlOrigin = SAVED_SOURCE
    flowStore.flowYaml = edited ? EDITED_SOURCE : SAVED_SOURCE
    if (errors) {
        flowStore.flowValidation = {errors: [{path: "tasks[0].message", detail: "must not be null"}]} as never
    }
    await flushPromises()
    if (abandoned) {
        unsavedChangesStore.unsavedChange = false
    }

    executionsStore.loadFlowForExecution = vi.fn(async () => {
        const flow = latestFlow()
        executionsStore.flow = flow as never
        return flow
    }) as never
    executionsStore.validateExecution = vi.fn(async () => ({checks: [], inputs: []})) as never
    const triggerExecution = vi.fn(async (options: {id: string; namespace: string; revision?: number}) => ({
        id: "execution_1",
        namespace: options.namespace,
        flowId: options.id,
        flowRevision: options.revision,
        state: {current: "CREATED", histories: []},
    }))
    executionsStore.triggerExecution = triggerExecution as never
    const leaveDialog = vi.spyOn(unsavedChangesStore, "showDialog")
    const windowOpen = vi.spyOn(window, "open").mockImplementation(() => null)

    const saveDraft = vi.fn(async () => {
        if (!saveSucceeds) return false
        latestRevision++
        return true
    })
    const publish = vi.fn(async () => true)
    wrapper = i18nMount(TriggerFlow, {
        props: {flowId: FLOW_ID, namespace: NAMESPACE, ...(editorActions ? {answersExecuteRequest: true, saveDraft, publish} : {})},
        locales: en,
        attachTo: document.body,
        global: {
            plugins: [pinia, router],
            stubs: {KsEditor: {template: "<div />"}, KsMarkdown: {template: "<div />"}},
        },
    }) as VueWrapper
    await settle()
    await wrapper.find("#execute-button").trigger("click")
    await settle()

    const alertButton = () => document.querySelector<HTMLButtonElement>("[data-test=\"unsaved-publish-and-execute\"]")
    const alertText = () => document.querySelector<HTMLElement>("[data-test=\"unsaved-changes-alert\"]")?.textContent ?? ""
    const draftAlertShown = () => document.body.textContent?.includes(en.en.draft_flow_warning) ?? false
    const execute = async () => {
        document.querySelector<HTMLElement>("[data-test=\"execute-dialog-button\"]")!.click()
        await settle()
    }
    const dialog = () => document.querySelector<HTMLElement>("#execute-flow-dialog")
    const toastAction = () => Array.from(document.querySelectorAll<HTMLElement>("button"))
        .find(button => button.textContent?.trim() === "View execution")

    return {saveDraft, publish, router, flowStore, unsavedChangesStore, triggerExecution, leaveDialog, windowOpen, alertButton, alertText, draftAlertShown, execute, dialog, toastAction}
}

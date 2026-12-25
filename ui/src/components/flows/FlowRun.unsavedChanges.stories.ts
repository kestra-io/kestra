import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {useRouter} from "vue-router"
import {expect, spyOn, userEvent, waitFor} from "storybook/test"
import TriggerFlow from "./TriggerFlow.vue"
import {useExecutionsStore} from "../../stores/executions"
import {useFlowStore} from "../../stores/flow"
import {mockStoryApiRoutes} from "../../../.storybook/apiMock"

const NAMESPACE = "company.team"
const FLOW_ID = "daily_report"
const SAVED_SOURCE = `id: ${FLOW_ID}\nnamespace: ${NAMESPACE}\ntasks:\n  - id: hello\n    type: io.kestra.plugin.core.log.Log\n    message: Hello\n`

const meta: Meta<typeof TriggerFlow> = {
    title: "Components/Flows/FlowRun/Unsaved changes",
    component: TriggerFlow,
}

export default meta
type Story = StoryObj<typeof meta>

function editorErrors(count: number) {
    return Array.from({length: count}, (_, index) => ({path: `tasks[0].property${index}`, detail: `property${index} must not be null`}))
}

function unsavedEditorRender(errorCount: number) {
    return () => ({
        components: {TriggerFlow},
        setup() {
            const executionsStore = useExecutionsStore()
            const flowStore = useFlowStore()
            useRouter().addRoute({name: "executions/update/gantt", path: "/executions/:namespace/:flowId/:id/gantt", component: {render: () => null}})
            const flow = {
                id: FLOW_ID,
                namespace: NAMESPACE,
                revision: 12,
                disabled: false,
                draft: false,
                deleted: false,
                inputs: [],
                tasks: [{id: "hello", type: "io.kestra.plugin.core.log.Log"}],
                triggers: [],
            }
            executionsStore.execution = undefined
            executionsStore.flow = flow
            flowStore.flow = {...flow, source: SAVED_SOURCE} as never
            flowStore.flowYamlOrigin = SAVED_SOURCE
            flowStore.flowYaml = `${SAVED_SOURCE}# edited\n`
            flowStore.flowValidation = errorCount ? {errors: editorErrors(errorCount)} as never : undefined
            mockStoryApiRoutes({
                "GET /executions/flows/:namespace/:flowId": flow,
                "POST /executions/:namespace/:flowId/validate": {inputs: []},
                "POST /executions/:namespace/:flowId": {
                    id: "execution_1",
                    namespace: NAMESPACE,
                    flowId: FLOW_ID,
                    flowRevision: 12,
                    state: {current: "CREATED", histories: []},
                },
            })
        },
        template: `<TriggerFlow flowId="${FLOW_ID}" namespace="${NAMESPACE}" />`,
    })
}

async function findByDataTest(canvasElement: HTMLElement, name: string) {
    return waitFor(() => {
        const found = canvasElement.ownerDocument.querySelector<HTMLElement>(`[data-test='${name}']`)
        expect(found).not.toBeNull()
        return found!
    }, {timeout: 15000})
}

async function openExecuteModal(canvasElement: HTMLElement) {
    const trigger = await waitFor(() => {
        const found = canvasElement.ownerDocument.querySelector<HTMLButtonElement>("#execute-button")
        expect(found).not.toBeNull()
        return found!
    })
    await userEvent.click(trigger)
    return findByDataTest(canvasElement, "unsaved-changes-alert")
}

function footerExecute(canvasElement: HTMLElement) {
    return findByDataTest(canvasElement, "execute-dialog-button")
}

async function expectAlertLayout(canvasElement: HTMLElement) {
    const alert = await openExecuteModal(canvasElement)
    const button = await findByDataTest(canvasElement, "unsaved-publish-and-execute")
    const execute = await footerExecute(canvasElement)
    const title = alert.querySelector("strong")!

    expect(alert.querySelector("svg")).not.toBeNull()
    expect(alert.querySelector("button[aria-label='Close'], .kel-alert__close-btn")).toBeNull()
    expect(title).toHaveTextContent("Unsaved Changes")
    expect(button).toHaveTextContent("Publish & Execute")
    expect(button.querySelector("svg")).not.toBeNull()
    expect(button.getBoundingClientRect().top).toBeGreaterThanOrEqual(title.getBoundingClientRect().bottom)
    expect(button.getBoundingClientRect().height).toBeLessThan(execute.getBoundingClientRect().height)
    expect(getComputedStyle(button).backgroundColor).toBe(getComputedStyle(execute).backgroundColor)
    expect(alert.compareDocumentPosition(execute) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    return {alert, button, execute}
}

export const UnsavedChangesAlert: Story = {
    render: unsavedEditorRender(0),
    async play({canvasElement}) {
        const {alert, button} = await expectAlertLayout(canvasElement)
        expect(alert).toHaveTextContent("revision 12")
        expect(alert).toHaveTextContent("not your edits")
        expect(alert).toHaveTextContent("playground")
        expect(button).toBeEnabled()
    },
}

export const UnsavedChangesAlertDark: Story = {
    ...UnsavedChangesAlert,
    parameters: {themes: {themeOverride: "dark"}},
}

export const UnsavedChangesAlertWithErrors: Story = {
    render: unsavedEditorRender(2),
    async play({canvasElement}) {
        const alert = await openExecuteModal(canvasElement)
        const button = await findByDataTest(canvasElement, "unsaved-publish-and-execute")
        const explanation = await findByDataTest(canvasElement, "unsaved-errors")
        const body = alert.ownerDocument.body

        expect(button).toBeDisabled()
        expect(explanation).toContainElement(explanation.querySelector("svg"))
        expect(explanation).toHaveTextContent("Error(s) detected.")
        expect(explanation).toHaveTextContent("2 Error(s)")
        expect(explanation).toHaveTextContent("property0 must not be null")
        expect(explanation).toHaveTextContent("property1 must not be null")
        expect(await findByDataTest(canvasElement, "unsaved-errors-blocked")).toHaveTextContent("disabled until the flow is valid")
        expect(button.getAttribute("aria-describedby")).toBe(explanation.id)
        expect(explanation.getBoundingClientRect().top).toBeGreaterThan(alert.querySelector("strong")!.getBoundingClientRect().bottom)
        expect(explanation.getBoundingClientRect().bottom).toBeLessThanOrEqual(button.getBoundingClientRect().top)

        const anchor = button.parentElement!
        await userEvent.hover(anchor)
        await waitFor(() => expect(body).toHaveTextContent("Fix the errors before publishing and executing."))
        await userEvent.unhover(anchor)
        anchor.focus()
        await waitFor(() => expect(anchor).toHaveFocus())
        await waitFor(() => expect(body).toHaveTextContent("Fix the errors before publishing and executing."))

        const execute = await footerExecute(canvasElement)
        expect(execute).toBeEnabled()
    },
}

export const UnsavedChangesAlertWithManyErrors: Story = {
    render: unsavedEditorRender(5),
    async play({canvasElement}) {
        await openExecuteModal(canvasElement)
        const lines = () => canvasElement.ownerDocument.querySelectorAll("[data-test='unsaved-error-line']")
        const toggle = await findByDataTest(canvasElement, "unsaved-errors-toggle")

        expect(lines()).toHaveLength(3)
        expect(toggle).toHaveTextContent("Expand")
        expect(toggle).toHaveAttribute("aria-expanded", "false")

        await userEvent.click(toggle)
        await waitFor(() => expect(lines()).toHaveLength(5))
        expect(toggle).toHaveTextContent("Collapse")
        expect(toggle).toHaveAttribute("aria-expanded", "true")

        await userEvent.click(toggle)
        await waitFor(() => expect(lines()).toHaveLength(3))
    },
}

export const UnsavedChangesAlertKeyboard: Story = {
    render: unsavedEditorRender(0),
    async play({canvasElement}) {
        await openExecuteModal(canvasElement)
        const button = await findByDataTest(canvasElement, "unsaved-publish-and-execute")
        const execute = await footerExecute(canvasElement)

        const focusOrder: Element[] = []
        for (let step = 0; step < 20 && !focusOrder.includes(button); step++) {
            await userEvent.tab()
            const active = canvasElement.ownerDocument.activeElement
            if (active) focusOrder.push(active)
        }
        expect(focusOrder).toContain(button)
        expect(focusOrder).not.toContain(execute)

        await userEvent.keyboard("{Enter}")
        await waitFor(() => expect(useFlowStore().executeFlow).toBeTruthy())
    },
}

export const ToastLinkAfterExecute: Story = {
    render: unsavedEditorRender(0),
    async play({canvasElement}) {
        const windowOpen = spyOn(window, "open").mockImplementation(() => null)
        await openExecuteModal(canvasElement)
        await userEvent.click(await footerExecute(canvasElement))

        const link = await waitFor(() => {
            const found = Array.from(canvasElement.ownerDocument.querySelectorAll<HTMLButtonElement>("button"))
                .find(candidate => candidate.textContent?.trim() === "View execution")
            expect(found).toBeDefined()
            return found!
        }, {timeout: 15000})

        link.focus()
        expect(link).toHaveFocus()
        await userEvent.keyboard("{Enter}")
        await waitFor(() => expect(windowOpen).toHaveBeenCalledOnce())
        expect(String(windowOpen.mock.calls[0][0])).toContain(`/executions/${NAMESPACE}/${FLOW_ID}/execution_1`)
        expect(windowOpen.mock.calls[0][1]).toBe("_blank")
        windowOpen.mockRestore()
    },
}

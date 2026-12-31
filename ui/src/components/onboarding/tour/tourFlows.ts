import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
import {TUTORIAL_NAMESPACE} from "../../../utils/constants"

export const TOUR_NAMESPACE = TUTORIAL_NAMESPACE
export const TOUR_FLOW_ID = "order_summary"
export const TOUR_REPORT_FLOW_ID = "daily_report"
export const TOUR_WEBHOOK_TRIGGER_ID = "new_order"
export const TOUR_WEBHOOK_TRIGGER_TYPE = "io.kestra.plugin.core.trigger.Webhook"
export const TOUR_SUMMARIZE_TASK_ID = "summarize"

// A flow variable, not inline: `url` is a secret property and a plain value there warns in the editor.
export const TOUR_SLACK_VARIABLE = "slack_webhook"
export const TOUR_SLACK_MOCK_URL = "https://kestra.io/api/mock"

const TOUR_FLOW_HEADER = `id: ${TOUR_FLOW_ID}
namespace: ${TOUR_NAMESPACE}`

export type TourTaskRunner = "docker" | "process"

const TOUR_PROCESS_RUNNER_TYPE = "io.kestra.plugin.core.runner.Process"

const SUMMARIZE_TASK_RUNNER: Record<TourTaskRunner, string> = {
    docker: "",
    process: `
    taskRunner:
      type: ${TOUR_PROCESS_RUNNER_TYPE}`,
}

const baseTasks = (runner: TourTaskRunner) => `

tasks:
  - id: fetch_orders
    type: io.kestra.plugin.core.http.Download
    uri: https://dummyjson.com/carts

  - id: ${TOUR_SUMMARIZE_TASK_ID}
    type: io.kestra.plugin.scripts.python.Script${SUMMARIZE_TASK_RUNNER[runner] ?? ""}
    dependencies:
      - kestra
    script: |
      import json
      from kestra import Kestra

      data = json.load(open('{{ outputs.fetch_orders.uri }}'))
      revenue = round(sum(cart['total'] for cart in data['carts']), 2)

      print(f"Revenue today: \${revenue:,}")
      Kestra.outputs({'revenue': revenue})`

export const TOUR_FLOW_BASE = TOUR_FLOW_HEADER + baseTasks("docker")

export const TOUR_NOTIFY_TASK_TYPE = "io.kestra.plugin.slack.notifications.SlackIncomingWebhook"

export const TOUR_SLACK_VARIABLES = `

variables:
  # A mock endpoint for this tour. In production: {{ secret('SLACK_WEBHOOK') }}
  ${TOUR_SLACK_VARIABLE}: ${TOUR_SLACK_MOCK_URL}`

// `revenu` is missing its final `e` on purpose: the notify task must fail while the two before it
// succeed. Do not "fix" it.
export const TOUR_NOTIFY_TASK_BROKEN = `

  - id: notify
    type: ${TOUR_NOTIFY_TASK_TYPE}
    url: "{{ vars.${TOUR_SLACK_VARIABLE} }}"
    messageText: "Revenue today: \${{ outputs.${TOUR_SUMMARIZE_TASK_ID}.vars.revenu }}"`

export const TOUR_NOTIFY_TASK_FIXED = TOUR_NOTIFY_TASK_BROKEN.replace(
    "vars.revenu }}",
    "vars.revenue }}",
)

export const TOUR_FIXED_EXPRESSION = "vars.revenue }}"

export const tourWebhookTrigger = (key: string) => `

triggers:
  - id: ${TOUR_WEBHOOK_TRIGGER_ID}
    type: ${TOUR_WEBHOOK_TRIGGER_TYPE}
    key: ${key}
    labels:
      started_by: webhook event`

export const TOUR_REPORT_FLOW = `id: ${TOUR_REPORT_FLOW_ID}
namespace: ${TOUR_NAMESPACE}

tasks:
  - id: build_report
    type: io.kestra.plugin.core.log.Log
    message: "Building the report after {{ trigger.flowId }} execution {{ trigger.executionId }}"

triggers:
  - id: after_orders
    type: io.kestra.plugin.core.trigger.Flow
    labels:
      started_by: flow trigger
    dependsOn:
      - namespace: ${TOUR_NAMESPACE}
        flowId: ${TOUR_FLOW_ID}
        states:
          - SUCCESS`

export const tourFlowSource = {
    generated: (runner: TourTaskRunner) => TOUR_FLOW_HEADER + baseTasks(runner),
    withBrokenNotify: (runner: TourTaskRunner) =>
        TOUR_FLOW_HEADER + TOUR_SLACK_VARIABLES + baseTasks(runner) + TOUR_NOTIFY_TASK_BROKEN,
    withFixedNotify: (runner: TourTaskRunner) =>
        TOUR_FLOW_HEADER + TOUR_SLACK_VARIABLES + baseTasks(runner) + TOUR_NOTIFY_TASK_FIXED,
    withWebhook: (key: string, runner: TourTaskRunner) =>
        TOUR_FLOW_HEADER + TOUR_SLACK_VARIABLES + baseTasks(runner) + TOUR_NOTIFY_TASK_FIXED
        + tourWebhookTrigger(key),
}

export const TOUR_MANUAL_LABEL = "started_by:you"

export const TOUR_COPILOT_PROMPT_CREATE =
    `Create a flow with id "${TOUR_FLOW_ID}" in namespace "${TOUR_NAMESPACE}" containing two tasks: `
    + "1) \"fetch_orders\" (type io.kestra.plugin.core.http.Download) with uri \"https://dummyjson.com/carts\", and "
    + "2) \"summarize\" (type io.kestra.plugin.scripts.python.Script) with dependencies [\"kestra\"] that reads \"{{ outputs.fetch_orders.uri }}\", sums the cart totals into a rounded revenue variable, prints it, and calls Kestra.outputs({'revenue': revenue})."

export const TOUR_COPILOT_PROMPT_ADD_NOTIFY =
    `Add a flow variable "${TOUR_SLACK_VARIABLE}" set to "${TOUR_SLACK_MOCK_URL}" and add a "notify" task (type ${TOUR_NOTIFY_TASK_TYPE}) at the end of the flow with url "{{ vars.${TOUR_SLACK_VARIABLE} }}" and messageText "Revenue today: \${{ outputs.summarize.vars.revenue }}".`

interface ParsedTask {
    id?: unknown;
    type?: unknown;
}

interface ParsedFlow {
    id?: unknown;
    namespace?: unknown;
    tasks?: unknown;
    triggers?: unknown;
}

const parseFlowObject = (yaml: string): ParsedFlow | null => {
    try {
        const parsed = YAML_UTILS.parse(yaml)
        return parsed && typeof parsed === "object" && !Array.isArray(parsed)
            ? parsed as ParsedFlow
            : null
    } catch {
        return null
    }
}

const hasTask = (tasks: unknown, id: string, type?: string): boolean =>
    Array.isArray(tasks) && tasks.some((task) => {
        if (!task || typeof task !== "object") return false
        const candidate = task as ParsedTask
        return candidate.id === id && (!type || candidate.type === type)
    })

export const isValidTourBaseFlow = (yaml: string): boolean => {
    const parsed = parseFlowObject(yaml)
    if (!parsed) return false
    return parsed.id === TOUR_FLOW_ID
        && parsed.namespace === TOUR_NAMESPACE
        && hasTask(parsed.tasks, "fetch_orders", "io.kestra.plugin.core.http.Download")
        && hasTask(parsed.tasks, "summarize", "io.kestra.plugin.scripts.python.Script")
        && yaml.includes("revenue")
}

export const isValidTourNotifyFlow = (yaml: string): boolean => {
    const parsed = parseFlowObject(yaml)
    if (!parsed || !isValidTourBaseFlow(yaml)) return false
    return hasTask(parsed.tasks, "notify", TOUR_NOTIFY_TASK_TYPE)
        && yaml.includes("vars.revenue")
}

export const injectTourTypo = (yaml: string): string | null => {
    if (!isValidTourNotifyFlow(yaml)) return null
    const broken = yaml.replace(/vars\.revenue(?=\s*}})/, "vars.revenu")
    return broken !== yaml ? broken : null
}

export const fixTourTypo = (yaml: string, runner: TourTaskRunner = "docker"): string => {
    const fixed = yaml.replace(/vars\.revenu(?=\s*}})/, "vars.revenue")
    return fixed !== yaml ? fixed : tourFlowSource.withFixedNotify(runner)
}

export const appendWebhookTrigger = (yaml: string, key: string, runner: TourTaskRunner = "docker"): string => {
    const parsed = parseFlowObject(yaml)
    if (!parsed || parsed.triggers) return tourFlowSource.withWebhook(key, runner)
    return `${yaml.trimEnd()}${tourWebhookTrigger(key)}`
}

export {SAMPLE_TEST_EVENT_PAYLOAD as TOUR_TEST_EVENT_PAYLOAD} from "../../flows/testEvent"

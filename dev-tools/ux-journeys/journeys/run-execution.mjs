import {settle} from "../lib.mjs"

export const journey = {
    id: "run-execution",
    title: "Run a flow with inputs",
    summary: "From a flow page, the user starts an execution through the inputs dialog, follows its progress live in the Gantt, then checks the topology, logs and outputs. A branch shows the same execution forced to fail.",
    category: "Run",
    area: "Executions",
    tags: ["execute", "inputs", "gantt", "logs", "outputs", "failure"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Flow overview",
            caption: "The process_orders Overview page shows KPIs (Success Ratio, Failed Ratio, In Progress, Pending), the description, a donut of executions by status and a chart over time. The user clicks \"Execute\".",
            screen: "Flow › Overview",
            url: "/ui/main/flows/edit/company.data/process_orders/overview",
            elements: ["Chart", "Card", "Filter bar", "Tabs", "Breadcrumb", "Button"],
            observation: ""
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Inputs dialog",
            caption: "The \"Execute the flow process_orders\" modal offers Inputs, Other properties and cURL command tabs. batch_size is a numeric field (120) and simulate_failure a toggle, each with its description.",
            screen: "Dialog › Execute",
            url: "/ui/main/flows/edit/company.data/process_orders/overview",
            elements: ["Modal", "Form", "Tabs", "Button"],
            observation: "The boolean toggle has no on/off label: only its visual state shows the value. The cURL tab is a good bridge to the API."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Running execution (Gantt)",
            caption: "After submitting, the execution opens on the Gantt tab: \"Running\" status, an \"Execution progress\" bar with estimated time remaining, and the extract_orders, quality_checks and validate_schema tasks in progress.",
            screen: "Execution › Gantt",
            url: "/ui/main/executions/company.data/process_orders/<id>/gantt",
            elements: ["Gantt", "Status badge", "Filter bar", "Tabs", "Breadcrumb", "Button"],
            observation: "Live tracking with an estimate of the time remaining; the header button becomes \"Pause\" while the execution runs."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Successful execution topology",
            caption: "The Overview tab shows the \"Success\" status, labels, duration, 7/7 tasks and the topology graph with Parallel and If blocks, followed by Previous / Next execution links.",
            screen: "Execution › Topology",
            url: "/ui/main/executions/company.data/process_orders/<id>/overview",
            elements: ["Topology graph", "Status badge", "Tag", "Tabs", "Button"],
            observation: "The graph is rendered very small in the available space: task names are unreadable without zooming."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Execution logs",
            caption: "The Logs tab groups lines by task (extract_orders, quality_checks, validate_schema…) with level, timestamp, status and the attempt selector. Buttons collapse everything or switch to \"Temporal view\".",
            screen: "Execution › Logs",
            url: "/ui/main/executions/company.data/process_orders/<id>/logs",
            elements: ["Logs", "Filter bar", "Status badge", "Tabs", "Button"],
            observation: ""
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "Inputs and outputs",
            caption: "The Input/Output tab lists the flow inputs and the task outputs. Selecting summarize shows its values as JSON (processed_orders, rejected_orders, status) and prefills the {{ outputs.summarize.values }} expression in the \"Debug Expression\" panel.",
            screen: "Execution › Outputs",
            url: "/ui/main/executions/company.data/process_orders/<id>/outputs",
            elements: ["Split view", "Code editor", "Search", "Card", "Button"],
            observation: "The Pebble expression for the selected output is generated automatically, which helps reuse it in the flow."
        },
        {
            key: "s7",
            file: "07.jpg",
            title: "Rerun with simulated failure",
            caption: "Back on the flow, the dialog is opened again: the simulate_failure toggle is switched on before clicking \"Execute\".",
            screen: "Dialog › Execute",
            url: "/ui/main/flows/edit/company.data/process_orders/overview",
            elements: ["Modal", "Form", "Button"],
            observation: ""
        },
        {
            key: "s8",
            file: "08.jpg",
            title: "Failed execution (Gantt)",
            caption: "The execution moves to \"Failed\": validation_gate and reject_batch are red. The Gantt offers \"Go to first failure\", a \"Failed only\" filter and a \"Fix with AI\" button; the header shows \"Restart\".",
            screen: "Execution › Gantt",
            url: "/ui/main/executions/company.data/process_orders/<id>/gantt",
            elements: ["Gantt", "Status badge", "Filter bar", "Button", "Tabs"],
            observation: "Well-placed diagnostic shortcuts: \"Go to first failure\" and \"Failed only\" save hunting for the failing task."
        },
        {
            key: "s9",
            file: "09.jpg",
            title: "Failure topology",
            caption: "The Overview tab shows an \"Execution failed!\" alert with the last error message (\"Validation failed: 3 orders have a negative amount\") above the topology, where the If block is marked as failed.",
            screen: "Execution › Topology",
            url: "/ui/main/executions/company.data/process_orders/<id>/overview",
            elements: ["Alert", "Topology graph", "Status badge", "Button"],
            observation: "The error message is surfaced at the top of the page, with no need to open the logs."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Click \"Execute\""},
        {from: "s2", to: "s3", label: "Click \"Execute\" (success)"},
        {from: "s3", to: "s4", label: "Tab \"Overview\" once finished"},
        {from: "s4", to: "s5", label: "Tab \"Logs\""},
        {from: "s5", to: "s6", label: "Tab \"Input/Output\", then click summarize"},
        {from: "s1", to: "s7", label: "New \"Execute\" with simulate_failure on"},
        {from: "s7", to: "s8", label: "Click \"Execute\" (failure)"},
        {from: "s8", to: "s9", label: "Tab \"Overview\""}
    ]
}

const FLOW_PAGE = "/ui/main/flows/edit/company.data/process_orders/overview"

async function openExecutionTab(page, tab) {
    await page.locator(`a[href*="/executions/"][href*="/${tab}"]`).first().click()
}

export async function capture({page, shot}) {
    await page.goto(FLOW_PAGE)
    await shot("s1", {wait: 1500})

    await page.getByRole("button", {name: "Execute"}).first().click()
    await shot("s2", {wait: 1200})

    await page.locator("[data-test=execute-dialog-button]").click()
    await page.waitForURL(/executions\//)
    await page.waitForTimeout(1500)
    await shot("s3", {instant: true})

    await page.waitForTimeout(5000)
    await openExecutionTab(page, "overview")
    await shot("s4", {wait: 1500})

    await openExecutionTab(page, "logs")
    await shot("s5", {wait: 1500})

    await openExecutionTab(page, "outputs")
    await settle(page, 1200)
    await page.getByText("summarize", {exact: true}).first().click()
    await shot("s6", {wait: 1200})

    await page.goto(FLOW_PAGE)
    await settle(page, 1000)
    await page.getByRole("button", {name: "Execute"}).first().click()
    await settle(page, 1000)
    await page.locator("[data-testid=input-form-simulate_failure]").click()
    await shot("s7", {wait: 600})

    await page.locator("[data-test=execute-dialog-button]").click()
    await page.waitForURL(/executions\//)
    await page.waitForTimeout(6000)
    await shot("s8", {wait: 1000})

    await openExecutionTab(page, "overview")
    await shot("s9", {wait: 1500})
}

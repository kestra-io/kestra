import {visibleDropdownItems} from "../lib.mjs"

export const journey = {
    id: "logs-search",
    title: "Search global logs",
    summary: "Starting from the global Logs page, the user narrows the level to ERROR, then searches for \"503\" to find an API error. Every log value (namespace, flow, execution) is actionable and leads to the related execution.",
    category: "Search & filters",
    area: "Logs",
    tags: ["logs", "level", "text search", "navigation"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Global Logs page",
            caption: "The Logs page shows the \"Log Level at or above INFO\" and \"Interval Last 24 hours\" filters, a histogram by level (Info 68, Error 12, Warn 4), per-level counters and the list of lines with namespace, flowId, taskId and executionId.",
            screen: "Logs",
            url: "/ui/main/logs",
            elements: ["Logs", "Filter bar", "Chart", "Search", "Tag"],
            observation: "The \"(12) DEBUG\" counter is shown even though the filter excludes that level and the chart does not show it."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Log Level panel",
            caption: "Clicking the Log Level chip opens a panel with an \"At or Above\" operator and a level dropdown (INFO).",
            screen: "Logs",
            url: "/ui/main/logs",
            elements: ["Filter bar", "Dropdown", "Logs"],
            observation: ""
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Level selection",
            caption: "The list offers TRACE, DEBUG, INFO, WARN and ERROR, each with its color dot; INFO is checked.",
            screen: "Logs",
            url: "/ui/main/logs",
            elements: ["Filter bar", "Dropdown"],
            observation: ""
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "ERROR logs only",
            caption: "With \"at or above ERROR\", the chart shows only 12 errors and the list contains only ERROR lines (campaign_sync, newsletter_dispatch).",
            screen: "Logs",
            url: "/ui/main/logs?filters[level][GREATER_THAN_OR_EQUAL_TO]=ERROR",
            elements: ["Logs", "Chart", "Filter bar"],
            observation: ""
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Search for \"503\"",
            caption: "Typing 503 in \"Search logs\" narrows the list to 3 lines, with the match highlighted in the message \"API returned HTTP 503 Service Unavailable\".",
            screen: "Logs",
            url: "/ui/main/logs?filters[q][EQUALS]=503",
            elements: ["Search", "Logs", "Chart", "Filter bar"],
            observation: "The chart ignores the text search: it still shows Error (12) while the list shows only 3."
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "Value menu",
            caption: "Clicking a line's executionId opens a small \"Copy value\" / \"Open page\" menu.",
            screen: "Logs",
            url: "/ui/main/logs?filters[q][EQUALS]=503",
            elements: ["Dropdown", "Logs"],
            observation: "Every log metadata field is a navigation point, without cluttering the line with buttons."
        },
        {
            key: "s7",
            file: "07.jpg",
            title: "Opened execution",
            caption: "\"Open page\" leads to the Gantt of the related campaign_sync execution, in the same tab; the level filter resets to INFO.",
            screen: "Execution › Gantt",
            url: "/ui/main/executions/company.marketing/campaign_sync/<id>/gantt",
            elements: ["Gantt", "Status badge", "Filter bar", "Breadcrumb"],
            observation: "The \"503\" search and the ERROR level are not carried over to the opened execution."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Click the \"Log Level\" chip"},
        {from: "s2", to: "s3", label: "Open the list"},
        {from: "s3", to: "s4", label: "Select \"ERROR\""},
        {from: "s4", to: "s5", label: "Type \"503\""},
        {from: "s5", to: "s6", label: "Click the executionId"},
        {from: "s6", to: "s7", label: "Click \"Open page\""}
    ]
}

function firstExecutionIdValue(page) {
    return page.locator(".log-meta").filter({hasText: "executionId"}).first().getByRole("button")
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/logs")
    await shot("s1", {wait: 1500})

    await page.locator(".filter-chip").filter({hasText: "Log Level"}).first().click()
    await page.waitForTimeout(900)
    const levelPanel = page.locator(".edit-popper").first()
    await shot("s2", {instant: true})

    await levelPanel.locator(".kel-select").first().click()
    await page.waitForTimeout(700)
    await shot("s3", {instant: true})

    await visibleDropdownItems(page).filter({hasText: /^\s*ERROR\s*$/}).first().click()
    await page.waitForTimeout(600)
    await levelPanel.locator("button[aria-label=Close]").first().click()
    await shot("s4", {wait: 1500})

    await page.getByPlaceholder("Search logs").fill("503")
    await page.keyboard.press("Enter")
    await shot("s5", {wait: 1800})

    await firstExecutionIdValue(page).click()
    await page.waitForTimeout(2000)
    await shot("s6", {wait: 1500})

    await page.getByText("Open page", {exact: true}).filter({visible: true}).first().click()
    await page.waitForTimeout(1500)
    await shot("s7", {wait: 1500})
}

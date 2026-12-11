export const journey = {
    id: "debug-failed-execution",
    title: "Debug a failed execution",
    summary: "The user filters failed executions, opens the campaign_sync one, reads the error in the logs, then tries a restart. Since the error persists, they open the failing task's menu to replay it from a chosen revision.",
    category: "Debug",
    area: "Executions",
    tags: ["failed", "logs", "restart", "replay", "error"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Executions filtered on FAILED",
            caption: "The execution list is filtered with the \"State in FAILED\" chip over the last 24 h: the histogram shows only red bars and the table lists five campaign_sync and process_orders executions. The user clicks the id of a campaign_sync execution.",
            screen: "Executions › List",
            url: "/ui/main/executions?filters[state][IN]=FAILED",
            elements: ["Filter bar", "Chart", "Table", "Status badge", "Tag", "Button"],
            observation: "The chart groups all executions into a single hourly bar when they are close together, which makes it uninformative."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Gantt of the failed execution",
            caption: "The execution opens on the Gantt: fetch_metrics in Success, check_api in Failed. The header shows labels, revision, duration and attempts, with \"Fix with AI\" and \"Go to first failure\".",
            screen: "Execution › Gantt",
            url: "/ui/main/executions/company.marketing/campaign_sync/<id>/gantt",
            elements: ["Gantt", "Status badge", "Tag", "Filter bar", "Tabs", "Breadcrumb", "Button"],
            observation: ""
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Logs with the error",
            caption: "In the Logs tab, the \"(1) INFO\" and \"(2) ERROR\" counters let the user jump between levels; the check_api block is highlighted in red with the message \"The social_ads API returned HTTP 503 Service Unavailable\".",
            screen: "Execution › Logs",
            url: "/ui/main/executions/company.marketing/campaign_sync/<id>/logs",
            elements: ["Logs", "Filter bar", "Status badge", "Button"],
            observation: "Two \"Restart\" buttons coexist (page header and logs toolbar) for the same action."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Restart confirmation",
            caption: "Clicking \"Restart\" opens an \"Are you sure you want to restart execution <id>?\" confirmation with Cancel and Restart.",
            screen: "Dialog › Restart",
            url: "/ui/main/executions/company.marketing/campaign_sync/<id>/logs",
            elements: ["Modal", "Button"],
            observation: "The confirmation does not say what will be rerun (only the failed tasks) or the impact on the execution."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Failed retry",
            caption: "After confirming, the header shows \"Execution is Restarted\", the label system.restarted: true and \"2 attempts\"; check_api moves to \"Attempt 2/2\" and fails with the same 503 error.",
            screen: "Execution › Logs",
            url: "/ui/main/executions/company.marketing/campaign_sync/<id>/logs",
            elements: ["Logs", "Status badge", "Tag", "Dropdown"],
            observation: "The per-task attempt selector lets the user compare attempts without leaving the page."
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "Task action menu",
            caption: "The ⋮ menu of check_api offers Fix with AI, Metrics, Outputs, Replay, Change state, Show task source, Download/Copy/Delete logs, Worker Information and Interrupt.",
            screen: "Execution › Logs",
            url: "/ui/main/executions/company.marketing/campaign_sync/<id>/logs",
            elements: ["Dropdown", "Logs"],
            observation: "The menu is long (11 entries) and covers the execution header; destructive actions (Delete logs) sit next to read-only ones."
        },
        {
            key: "s7",
            file: "07.jpg",
            title: "Replay dialog",
            caption: "\"Replay execution\" creates a new execution from the selected one and asks which revision to use: original, latest or specific. The primary button reads \"Replay from check_api\".",
            screen: "Dialog › Replay",
            url: "/ui/main/executions/company.marketing/campaign_sync/<id>/logs",
            elements: ["Modal", "Form", "Button"],
            observation: "The button label includes the task name, which makes the restart point explicit."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Click the execution id"},
        {from: "s2", to: "s3", label: "Tab \"Logs\""},
        {from: "s3", to: "s4", label: "Click \"Restart\""},
        {from: "s4", to: "s3", label: "Click \"Cancel\""},
        {from: "s4", to: "s5", label: "Click \"Restart\""},
        {from: "s5", to: "s6", label: "Click ⋮ on check_api"},
        {from: "s6", to: "s7", label: "Click \"Replay\""}
    ]
}

function restartDialog(page) {
    return page.locator(".kel-overlay-dialog").filter({visible: true})
}

function taskMenuButton(page, taskId) {
    return page.locator(".taskrun-header")
        .filter({has: page.getByText(taskId, {exact: true})})
        .first()
        .getByRole("button", {name: "Actions"})
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/executions?filters[state][IN]=FAILED&filters[timeRange][EQUALS]=PT24H")
    await shot("s1", {wait: 1500})

    await page.locator("a[href*=\"/executions/company.marketing/campaign_sync/\"]").first().click()
    await page.waitForURL(/campaign_sync\/\w+\/gantt/)
    await shot("s2", {wait: 1500})

    await page.locator("a[href*=\"/executions/\"][href*=\"/logs\"]").first().click()
    await shot("s3", {wait: 1500})

    await page.getByRole("button", {name: "Restart"}).first().click()
    await page.waitForTimeout(1000)
    await shot("s4", {instant: true})

    await restartDialog(page).getByRole("button", {name: "Restart"}).click()
    await page.waitForTimeout(6000)
    await shot("s5", {wait: 1000})

    await taskMenuButton(page, "check_api").click()
    await page.waitForTimeout(800)
    await shot("s6", {instant: true})

    await page.getByRole("menuitem", {name: "Replay"}).filter({visible: true}).click()
    await page.waitForTimeout(1500)
    await shot("s7", {instant: true})
}

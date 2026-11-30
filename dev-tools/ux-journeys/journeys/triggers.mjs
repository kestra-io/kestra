export const journey = {
    id: "triggers",
    title: "Manage scheduled triggers",
    summary: "Starting from a flow that declares a Schedule trigger, the user checks the flow's Triggers tab, then the global Triggers page (Add catalog and Manage list). They disable a trigger in one click and open another's backfill dialog.",
    category: "Configuration",
    area: "Triggers",
    tags: ["schedule", "cron", "trigger", "disable", "backfill"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Trigger declared in the YAML",
            caption: "In the daily_sales_report editor, the triggers block declares every_morning of type Schedule with the cron \"0 7 * * *\"; the Docs panel is open on the right.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/edit/company.data/daily_sales_report/edit",
            elements: ["Code editor", "Split view", "Tabs", "Breadcrumb"],
            observation: ""
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Flow Triggers tab",
            caption: "The Triggers tab lists every_morning with its type, last execution (7:00 AM), next evaluation (the next day at 7:00 AM), a \"Backfill executions\" button and an Enabled toggle. An \"Add a trigger\" link is offered below.",
            screen: "Flow › Triggers",
            url: "/ui/main/flows/edit/company.data/daily_sales_report/triggers",
            elements: ["Table", "Filter bar", "Button", "Tabs"],
            observation: "The next evaluation date directly answers \"when will it run?\"."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Triggers page: catalog",
            caption: "The Triggers page in the Tenant section opens on the \"Add\" tab: a catalog of cards (Flow, HTTP, McpToolTrigger, Schedule, ScheduleOnDates, Webhook) filterable by All, Core, Realtime, App, each with an Add button.",
            screen: "Triggers › Catalog",
            url: "/ui/main/admin/triggers/add",
            elements: ["Card", "Search", "Tag", "Button", "Tabs", "Sidebar"],
            observation: "The global page opens on adding rather than on the list of existing triggers: it takes one more click to see the state of the 4 triggers in place."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Manage list",
            caption: "The \"Manage\" tab lists the 4 triggers (every_morning, every_six_hours, hourly_sync, weekly_monday) with flow, namespace, last trigger date, Backfill and Enabled; hourly_sync is disabled and its Backfill button greyed out. A CSV export is available.",
            screen: "Triggers › List",
            url: "/ui/main/admin/triggers/manage",
            elements: ["Table", "Filter bar", "Button", "Tabs"],
            observation: "The \"Next evaluation date\" column shown in the flow tab is missing from the global list."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Disabled trigger",
            caption: "Clicking the weekly_monday toggle disables it immediately, greys out its Backfill button and shows the toast \"Successfully saved – weekly_monday is successfully saved\".",
            screen: "Triggers › List",
            url: "/ui/main/admin/triggers/manage",
            elements: ["Table", "Toast"],
            observation: "No confirmation is asked before switching off a production schedule; the toast says \"saved\" rather than \"disabled\"."
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "Backfill dialog",
            caption: "\"Backfill executions\" on every_morning opens a modal with Start date and End date, the Inputs / Other properties / cURL command tabs (\"This flow has no inputs.\") and the \"Execute backfill\" button, disabled while the dates are empty.",
            screen: "Dialog › Backfill",
            url: "/ui/main/admin/triggers/manage",
            elements: ["Modal", "Date picker", "Tabs", "Button"],
            observation: "The dialog reuses the structure of the execution dialog (inputs, cURL), which makes it familiar."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Tab \"Triggers\""},
        {from: "s2", to: "s3", label: "Sidebar Tenant › \"Triggers\""},
        {from: "s3", to: "s4", label: "Tab \"Manage\""},
        {from: "s4", to: "s5", label: "Click the Enabled toggle"},
        {from: "s4", to: "s6", label: "Click \"Backfill executions\""}
    ]
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/flows/edit/company.data/daily_sales_report/edit")
    await shot("s1", {wait: 2500})

    await page.locator("a[href$=\"/daily_sales_report/triggers\"]").first().click()
    await shot("s2", {wait: 1500})

    await page.goto("/ui/main/admin/triggers")
    await shot("s3", {wait: 1500})

    await page.getByText("Manage", {exact: true}).first().click()
    await shot("s4", {wait: 1800})

    await page.locator("tr").filter({hasText: "weekly_monday"}).first().locator(".kel-switch").click()
    await page.waitForTimeout(1200)
    await shot("s5", {instant: true, toasts: true})

    await page.locator("tr").filter({hasText: "every_morning"}).first().getByText("Backfill executions").click()
    await page.waitForTimeout(1500)
    await shot("s6", {instant: true})
}

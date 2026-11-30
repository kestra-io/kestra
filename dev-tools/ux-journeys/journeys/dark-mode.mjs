export const journey = {
    id: "dark-mode",
    title: "Switch the UI to the dark theme",
    summary: "The user opens their preferences, picks the \"Dark 2.0\" theme in the visual Color mode picker, then browses the dashboard, the flow editor and a failed execution to check the dark rendering.",
    category: "Configuration",
    area: "Settings",
    theme: "dark",
    tags: ["theme", "dark mode", "preferences", "appearance"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Preferences page",
            caption: "The Settings page shows a left menu (Main Configuration › Preferences, Instance locked) and a long list of settings: default namespace, log level, editor type, default tabs, etc. The UI is still in light mode.",
            screen: "Settings",
            url: "/ui/main/preferences",
            elements: ["Form", "Dropdown", "Sidebar"],
            observation: "The breadcrumb says \"Settings\", the menu \"Preferences\" and the title \"Main Configuration\": three names for the same page."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Appearance section",
            caption: "Further down, the Appearance section offers \"Color mode\" as four thumbnails (Dark 2.0, Dark 1.0, Light, Sync with system), with the Ctrl+Shift+L shortcut hint, followed by font sizes for the app, logs and editor.",
            screen: "Settings",
            url: "/ui/main/preferences",
            elements: ["Form", "Card", "Dropdown"],
            observation: "The thumbnails show each theme applied to the UI, which says more than a plain list."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Dark 2.0 theme applied",
            caption: "Clicking \"Dark 2.0\" applies the dark theme to the whole UI immediately, with no save button; the thumbnail is highlighted.",
            screen: "Settings",
            url: "/ui/main/preferences",
            elements: ["Form", "Card", "Sidebar"],
            observation: ""
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Dashboard in dark mode",
            caption: "The Default Dashboard in the dark theme: KPIs (Success Ratio 71.43%, Failed Ratio 14.29%, In Progress 2), a histogram, a donut of 35 executions and an executions table with state badges.",
            screen: "Dashboard",
            url: "/ui/main/dashboards",
            elements: ["Chart", "Card", "Table", "Status badge", "Filter bar"],
            observation: "State colors keep good contrast on the dark background."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Flow editor in dark mode",
            caption: "The process_orders editor in dark mode: highlighted YAML on the left and a vertical topology on the right, with Parallel and If blocks on a navy background.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/edit/company.data/process_orders/edit",
            elements: ["Code editor", "Topology graph", "Split view", "Tabs"],
            observation: ""
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "Failed execution in dark mode",
            caption: "The overview of a failed process_orders execution: Failed badge, red \"Execution failed!\" alert and a topology with the failed tasks outlined in red.",
            screen: "Execution › Topology",
            url: "/ui/main/executions/company.data/process_orders/<id>/overview",
            elements: ["Alert", "Topology graph", "Status badge", "Tag", "Button"],
            observation: "As in light mode, graph nodes are small and their labels hard to read, even more so on a dark background."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Scroll to Appearance"},
        {from: "s2", to: "s3", label: "Click \"Dark 2.0\""},
        {from: "s3", to: "s4", label: "Sidebar › Dashboards"},
        {from: "s4", to: "s5", label: "Open a flow"},
        {from: "s5", to: "s6", label: "Open an execution"}
    ]
}

export async function capture({page, shot, api}) {
    const failedRun = await api.latestExecution("company.data", "process_orders", "FAILED")

    await page.goto("/ui/main/preferences")
    await shot("s1", {wait: 1500})

    await page.getByText("Color mode", {exact: true}).first().evaluate((element) => element.scrollIntoView({block: "center"}))
    await shot("s2")

    await page.getByText("Dark 2.0", {exact: true}).first().click()
    await page.waitForTimeout(1200)
    await shot("s3")

    await page.goto("/ui/main/dashboards")
    await shot("s4", {wait: 2500})

    await page.goto("/ui/main/flows/edit/company.data/process_orders/edit")
    await page.waitForTimeout(1500)
    await page.getByText("Topology", {exact: true}).first().click()
    await shot("s5", {wait: 2000})

    await page.goto(`/ui/main/executions/company.data/process_orders/${failedRun.id}/overview`)
    await shot("s6", {wait: 2500})
}

export const journey = {
    id: "dashboard-overview",
    title: "Explore the dashboard and navigation structure",
    summary: "Starting from a dashboard fed by about thirty executions, the user explores the sidebar: its three collapsible sections (Workspace, Resources, Tenant), a locked Enterprise entry, Admin access and hiding the menu.",
    category: "Navigation",
    area: "Dashboard",
    tags: ["dashboard", "sidebar", "navigation", "kpi", "enterprise"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Default Dashboard",
            caption: "The Default Dashboard shows four KPIs (Success Ratio 71.43%, Failed Ratio 14.29%, In Progress 2, Pending 0), an \"Executions over time\" histogram, a donut of 35 executions and an executions table filterable by state. Only the Workspace section of the sidebar is open.",
            screen: "Dashboard",
            url: "/ui/main/dashboards",
            elements: ["Chart", "Card", "Table", "Status badge", "Tabs", "Filter bar", "Sidebar", "Button"],
            observation: "\"In Progress 2 – running now\" counts the two paused executions (approval_workflow), while the table lists them under Paused and Running is empty."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Expanded sidebar",
            caption: "Resources (Namespaces, Assets, Cases, Plugins, Blueprints) and Tenant (System Overview, Policies, KV Store, Secrets, Credentials, Triggers…) are expanded; Enterprise entries carry a greyed-out lock.",
            screen: "Dashboard",
            url: "/ui/main/dashboards",
            elements: ["Sidebar", "Chart", "Card"],
            observation: "With all three sections open, the sidebar overflows the screen height, and a large share of the entries are locked in OSS."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Locked entry: Apps",
            caption: "Clicking Apps (locked) opens a \"Build custom Apps with Kestra\" page describing the Enterprise feature, with \"Contact Sales\" and \"Learn more\".",
            screen: "Apps › Upsell",
            url: "/ui/main/apps",
            elements: ["Empty state", "Button", "Sidebar"],
            observation: "The locked entry leads to an explanation rather than an error, which is clear; the tab title becomes \"Build custom Apps with Kestra\"."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Admin access",
            caption: "The \"Admin\" link at the bottom of the sidebar opens the Settings page directly (Main Configuration › Preferences).",
            screen: "Settings",
            url: "/ui/main/preferences",
            elements: ["Sidebar", "Form", "Dropdown"],
            observation: "The \"Admin\" label leads to personal preferences (editor, theme, default tabs): the name does not match the content."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Hidden menu",
            caption: "The menu toggle hides the sidebar entirely: the flow list takes the full width and a hamburger icon appears to the left of the logo.",
            screen: "Flows › List",
            url: "/ui/main/flows",
            elements: ["Table", "Filter bar", "Status badge", "Tag", "Button"],
            observation: ""
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Expand \"Resources\" and \"Tenant\""},
        {from: "s2", to: "s3", label: "Click \"Apps\""},
        {from: "s3", to: "s4", label: "Click \"Admin\""},
        {from: "s4", to: "s5", label: "Toggle the menu, then \"Flows\""}
    ]
}

function sidebarSection(page, title) {
    return page.locator("button.ks-sidebar-section__title").filter({hasText: title})
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/dashboards")
    await shot("s1", {wait: 2500})

    await sidebarSection(page, "Resources").click()
    await page.waitForTimeout(500)
    await sidebarSection(page, "Tenant").click()
    await page.waitForTimeout(700)
    await shot("s2", {instant: true})

    await page.locator("a[href=\"/ui/main/apps\"]").first().click()
    await shot("s3", {wait: 1500})

    await page.getByText("Admin", {exact: true}).last().click()
    await page.waitForTimeout(800)
    await shot("s4", {instant: true})

    await page.getByRole("button", {name: "Toggle menu"}).first().click()
    await page.waitForTimeout(800)
    await page.goto("/ui/main/flows")
    await shot("s5", {wait: 1500})
}

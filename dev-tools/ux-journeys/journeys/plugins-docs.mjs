export const journey = {
    id: "plugins-docs",
    title: "Read a plugin's documentation",
    summary: "The user browses the plugin catalog, opens the Core group, then the documentation of the Approval task, new on develop. The page combines a description, filterable properties and copyable YAML examples.",
    category: "Documentation",
    area: "Plugins",
    tags: ["plugins", "documentation", "properties", "examples", "approval"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Plugin catalog",
            caption: "The Plugins page opens on a \"Plugin versioning is an Enterprise feature\" banner (Talk to us, Read the docs), a search, a Core filter, a Cards / Table toggle and a single \"Core – Included with Kestra – 60 tasks\" card. The Upload and Add plugin buttons are locked.",
            screen: "Plugins › List",
            url: "/ui/main/plugins",
            elements: ["Card", "Search", "Alert", "Button", "Dropdown"],
            observation: "The sales banner takes up more space than the only plugin available in this plugin-less image."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Core group",
            caption: "The core group lists its 16 subgroups as cards (debug, KV, output, chart, log, runner, trigger, flow…) with their task counts, and a table of contents on the left with a \"Search 73 tasks\" search.",
            screen: "Plugin › Detail",
            url: "/ui/main/plugins/groups/core",
            elements: ["Card", "Search", "Breadcrumb", "Sidebar"],
            observation: "The counts are inconsistent: the catalog card says 60 tasks, the group search \"Search 73 tasks\"."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Approval task documentation",
            caption: "The Approval page (Task, Certified) explains how it works (onWait, onApprove, onDeny, review API), shows the YAML type and collapsible Examples and Properties sections with a filter and an All / Required toggle.",
            screen: "Plugin › Task",
            url: "/ui/main/plugins/io.kestra.plugin.core.flow.Approval",
            elements: ["Card", "Search", "Tag", "Breadcrumb", "Sidebar"],
            observation: "The description links to an Approvals page and an \"EE app\" that do not exist in the OSS edition."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Filtered and expanded property",
            caption: "The \"deny\" filter narrows the list to denyBehavior and onDeny; expanded, denyBehavior shows the default value CANCEL, the possible values (CONTINUE, WARN, FAIL, SUCCEED, CANCEL, KILL) and its description. The Outputs and Definitions sections follow.",
            screen: "Plugin › Task",
            url: "/ui/main/plugins/io.kestra.plugin.core.flow.Approval",
            elements: ["Search", "Tag", "Card"],
            observation: "The property filter and the possible values shown as tags make the reference quick to scan."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "YAML example",
            caption: "The expanded Examples section shows a complete flow using Approval with onApprove and onDeny branches, and a copy button at the top right of the block.",
            screen: "Plugin › Task",
            url: "/ui/main/plugins/io.kestra.plugin.core.flow.Approval",
            elements: ["Code editor", "Button"],
            observation: ""
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Click the \"Core\" card"},
        {from: "s2", to: "s3", label: "Click \"Approval\" in Flow (14)"},
        {from: "s3", to: "s4", label: "Filter on \"deny\" and expand denyBehavior"},
        {from: "s4", to: "s5", label: "Expand \"Examples\""}
    ]
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/plugins")
    await shot("s1", {wait: 1200})

    await page.getByRole("heading", {name: "Core", exact: true}).click()
    await shot("s2", {wait: 1500})

    await page.getByText("Flow (14)").first().click()
    await page.locator("a[href$=\"core.flow.Approval\"]").first().click()
    await shot("s3", {wait: 1500})

    const propertyFilter = page.getByPlaceholder(/Filter properties/)
    await propertyFilter.fill("deny")
    await page.waitForTimeout(600)
    await page.getByText("denyBehavior", {exact: true}).last().click()
    await page.waitForTimeout(800)
    await page.getByText("Properties", {exact: true}).first().evaluate((element) => element.scrollIntoView({block: "start"}))
    await shot("s4")

    await propertyFilter.fill("")
    const examples = page.getByText("Examples", {exact: true}).first()
    await examples.click()
    await page.waitForTimeout(800)
    await examples.evaluate((element) => element.scrollIntoView({block: "start"}))
    await page.mouse.wheel(0, -60)
    await shot("s5")
}

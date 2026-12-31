import {pasteInEditor, settle} from "../lib.mjs"

const QUERY = `-- Daily order totals per country
SELECT country,
       COUNT(*) AS orders,
       SUM(amount) AS revenue
FROM sales.orders
WHERE order_date = CURRENT_DATE - 1
GROUP BY country
ORDER BY revenue DESC;
`

export const journey = {
    id: "namespace-files",
    title: "Manage a namespace's files and KV store",
    summary: "The user opens the company.data namespace from the tree, creates a SQL file in Namespace Files, then adds a key to the KV Store. The namespace page is organized around a vertical section menu, several of whose sections are locked in OSS.",
    category: "Data",
    area: "Namespaces",
    tags: ["namespace", "files", "kv store", "sql", "drawer"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Namespace tree",
            caption: "The Namespaces page shows a tree: system (pinned, \"Keep your platform in check with system flows\"), then company with its children data, marketing and team. The user clicks data.",
            screen: "Namespaces › List",
            url: "/ui/main/namespaces",
            elements: ["File tree", "Filter bar", "Search", "Sidebar"],
            observation: "The dotted hierarchy (company.data) is rendered as a real tree, easier to read than a flat list."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Namespace overview",
            caption: "The company.data Overview shows Success Ratio 82.35%, Failed Ratio, a histogram, a donut of 17 executions and a table of recent executions with tabs by state. A vertical menu lists the namespace sections.",
            screen: "Namespace › Overview",
            url: "/ui/main/namespaces/edit/company.data/overview",
            elements: ["Chart", "Card", "Table", "Tabs", "Filter bar", "Breadcrumb"],
            observation: "Eight of sixteen sections carry a lock (Secrets, Variables, Policies, Revisions…): the menu puts features unavailable in OSS front and center."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Empty Namespace Files",
            caption: "The Namespace Files section shows an illustrated empty state that explains the use case (Python, SQL, dbt, Terraform, reading with read('path/to/file')) and offers \"New File\" or \"Learn more\".",
            screen: "Namespace › Files",
            url: "/ui/main/namespaces/edit/company.data/files",
            elements: ["Empty state", "Button", "Sidebar"],
            observation: "A good empty state: it explains the concept and gives the syntax for using it in a flow."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Create file dialog",
            caption: "\"Create file\" asks for the name with its extension (orders_summary.sql entered) and an optional parent folder, with Cancel and Create.",
            screen: "Dialog › Create file",
            url: "/ui/main/namespaces/edit/company.data/files",
            elements: ["Modal", "Form", "Dropdown", "Button"],
            observation: ""
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Empty file editor",
            caption: "The file appears in the left tree and opens in an empty editor tab; the toolbar offers search, new file, new folder, import and export.",
            screen: "Namespace › Files",
            url: "/ui/main/namespaces/edit/company.data/files",
            elements: ["File tree", "Code editor", "Tabs", "Split view"],
            observation: ""
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "SQL query entered",
            caption: "A SQL query computing totals by country is entered with syntax highlighting; a dot on the orders_summary.sql tab signals unsaved changes.",
            screen: "Namespace › Files",
            url: "/ui/main/namespaces/edit/company.data/files",
            elements: ["Code editor", "File tree", "Tabs"],
            observation: ""
        },
        {
            key: "s7",
            file: "07.jpg",
            title: "Saved file",
            caption: "After Ctrl+S, the dot on the tab disappears: the file is saved in the namespace.",
            screen: "Namespace › Files",
            url: "/ui/main/namespaces/edit/company.data/files",
            elements: ["Code editor", "File tree", "Tabs"],
            observation: "No toast or message confirms the save: only the tab dot disappears, unlike the KV Store, which shows \"Successfully saved\"."
        },
        {
            key: "s8",
            file: "08.jpg",
            title: "Namespace KV Store",
            caption: "The KV Store section lists the last_sales_report key written by the daily_sales_report flow, with actions to copy the Pebble expression, edit and delete. At the top: \"Inherited KV pairs\" and \"Create\".",
            screen: "Namespace › KV Store",
            url: "/ui/main/namespaces/edit/company.data/kv",
            elements: ["Table", "Search", "Button", "Breadcrumb"],
            observation: "The per-row \"Copy pebble expression\" action ties the data directly to its use in a flow."
        },
        {
            key: "s9",
            file: "09.jpg",
            title: "New key form",
            caption: "\"Create\" opens a drawer on the right: Key (warehouse_schema), Type (STRING), Value, Description and Expiration (Never), then Save.",
            screen: "Drawer › KV key",
            url: "/ui/main/namespaces/edit/company.data/kv",
            elements: ["Drawer", "Form", "Dropdown", "Button"],
            observation: "The drawer title becomes \"Update value for key 'warehouse_schema'\" as soon as the key is typed, even though this is a creation."
        },
        {
            key: "s10",
            file: "10.jpg",
            title: "Key added",
            caption: "The drawer closes, the warehouse_schema key appears in the table with its description, and a \"Successfully saved\" toast confirms the save.",
            screen: "Namespace › KV Store",
            url: "/ui/main/namespaces/edit/company.data/kv",
            elements: ["Table", "Toast"],
            observation: ""
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Click \"data\""},
        {from: "s2", to: "s3", label: "Section \"Namespace Files\""},
        {from: "s3", to: "s4", label: "Click \"New File\""},
        {from: "s4", to: "s5", label: "Click \"Create\""},
        {from: "s5", to: "s6", label: "Type the SQL"},
        {from: "s6", to: "s7", label: "Ctrl+S"},
        {from: "s7", to: "s8", label: "Section \"KV Store\""},
        {from: "s8", to: "s9", label: "Click \"Create\""},
        {from: "s9", to: "s10", label: "Click \"Save\""}
    ]
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/namespaces")
    await shot("s1", {wait: 1200})

    await page.getByText("data", {exact: true}).first().click()
    await shot("s2", {wait: 1500})

    await page.locator("a[href$=\"/company.data/files\"]").first().click()
    await shot("s3", {wait: 1500})

    await page.getByRole("button", {name: "New File"}).click()
    await page.waitForTimeout(800)
    await page.keyboard.type("orders_summary.sql")
    await shot("s4", {instant: true})

    await page.locator(".kel-overlay-dialog").getByRole("button", {name: "Create"}).click()
    await page.waitForTimeout(2000)
    await shot("s5", {wait: 1000})

    await pasteInEditor(page, QUERY)
    await page.waitForTimeout(800)
    await shot("s6", {instant: true})

    await page.keyboard.press("Control+S")
    await page.waitForTimeout(1200)
    await shot("s7", {instant: true, toasts: true})

    await settle(page, 1000)
    await page.locator("a[href$=\"/company.data/kv\"]").first().click()
    await shot("s8", {wait: 1500})

    await page.getByRole("button", {name: "Create", exact: true}).click()
    await page.waitForTimeout(1200)
    const drawer = page.locator(".kel-drawer.open")
    const inputs = drawer.locator("input.kel-input__inner")
    await inputs.nth(0).fill("warehouse_schema")
    await drawer.locator("textarea").first().fill("analytics_prod")
    await inputs.nth(1).fill("Target schema for the daily sales report")
    await page.waitForTimeout(500)
    await shot("s9", {instant: true})

    await drawer.getByRole("button", {name: "Save"}).click()
    await page.waitForTimeout(1500)
    await shot("s10", {toasts: true})
}

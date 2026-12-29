import {settle, visibleDropdownItems} from "../lib.mjs"

export const journey = {
    id: "flow-revisions",
    title: "Compare and restore a flow revision",
    summary: "After editing the ingest_events flow, the user compares revisions 1 and 2 in a side-by-side or line-by-line diff, restores revision 1 (which creates revision 3), then checks the flow's dependency graph.",
    category: "Configuration",
    area: "Flows",
    tags: ["revisions", "diff", "restore", "dependencies", "subflow"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Edited flow (revision 2)",
            caption: "The ingest_events editor shows the current version: a loop over four batches, a call to the process_orders subflow with batch_size 60 and a new log_completion task. The header shows 2 revisions.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/edit/company.data/ingest_events/edit",
            elements: ["Code editor", "Split view", "Tabs", "Breadcrumb"],
            observation: ""
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Side-by-side diff",
            caption: "The Revisions tab compares Revision 1 and Revision 2 (current) side by side right away: the values line, batch_size and the added task are highlighted in red and green. Each side has a revision selector and a Restore button.",
            screen: "Flow › Revisions",
            url: "/ui/main/flows/edit/company.data/ingest_events/revisions?revisionLeft=1&revisionRight=2",
            elements: ["Code editor", "Split view", "Dropdown", "Button", "Tabs"],
            observation: "The tab opens directly on the comparison of the last two revisions, with no intermediate list; revision authors and dates are not visible."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Line-by-line diff",
            caption: "The selector switches from side-by-side to line-by-line: removed and added lines follow each other in a single column with both line numbers.",
            screen: "Flow › Revisions",
            url: "/ui/main/flows/edit/company.data/ingest_events/revisions?revisionLeft=1&revisionRight=2",
            elements: ["Code editor", "Dropdown"],
            observation: ""
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Restore confirmation",
            caption: "\"Restore\" on revision 1 opens an \"Are you sure you want to restore the revision 1?\" confirmation with Cancel and OK.",
            screen: "Dialog › Confirmation",
            url: "/ui/main/flows/edit/company.data/ingest_events/revisions",
            elements: ["Modal", "Button"],
            observation: "The confirmation does not say that restoring creates a new revision rather than overwriting history."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Revision 3 created",
            caption: "After OK, a \"Successfully saved\" toast appears and the diff now compares Revision 2 and Revision 3 (current), the latter carrying the content of revision 1.",
            screen: "Flow › Revisions",
            url: "/ui/main/flows/edit/company.data/ingest_events/revisions?revisionLeft=2&revisionRight=3",
            elements: ["Code editor", "Split view", "Toast"],
            observation: ""
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "Dependency graph",
            caption: "The Dependencies tab (badge 1) shows a graph where ingest_events points to process_orders, with a search, a namespace filter and the list of the 2 flows on the right.",
            screen: "Flow › Dependencies",
            url: "/ui/main/flows/edit/company.data/ingest_events/dependencies",
            elements: ["Topology graph", "Search", "Dropdown", "Split view", "Tabs"],
            observation: "The two nodes sit in opposite corners of the canvas as plain circles: the graph takes the whole screen for a single relationship."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Tab \"Revisions\""},
        {from: "s2", to: "s3", label: "Select \"line-by-line\""},
        {from: "s3", to: "s4", label: "Click \"Restore\" (revision 1)"},
        {from: "s4", to: "s3", label: "Click \"Cancel\""},
        {from: "s4", to: "s5", label: "Click \"OK\""},
        {from: "s5", to: "s6", label: "Tab \"Dependencies\""}
    ]
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/flows/edit/company.data/ingest_events/edit")
    await shot("s1", {wait: 2000})

    await page.locator("a[href*=\"/ingest_events/revisions\"]").first().click()
    await shot("s2", {wait: 2000})

    await page.getByText("side-by-side", {exact: true}).first().click()
    await page.waitForTimeout(700)
    await visibleDropdownItems(page).filter({hasText: "line-by-line"}).first().click()
    await shot("s3", {wait: 1200})

    await page.getByRole("button", {name: "Restore"}).first().click()
    await page.waitForTimeout(1000)
    await shot("s4", {instant: true})

    await page.locator(".kel-overlay-dialog, .kel-message-box").filter({visible: true}).getByRole("button", {name: "OK"}).click()
    await page.waitForTimeout(1500)
    await shot("s5", {instant: true, toasts: true})

    await settle(page, 1000)
    await page.locator("a[href*=\"/ingest_events/dependencies\"]").first().click()
    await shot("s6", {wait: 2500})
}

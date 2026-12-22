import {visibleDropdownItems} from "../lib.mjs"

export const journey = {
    id: "executions-filters",
    title: "Filter executions by state and time range",
    summary: "On a list of about thirty executions, the user isolates problem executions (failures and warnings), then narrows the time range to the last hour. The chip-based filter bar updates the URL, the chart and the table, and offers a Timeline view.",
    category: "Search & filters",
    area: "Executions",
    tags: ["filters", "state", "time range", "chips", "timeline", "url"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Full execution list",
            caption: "The Executions page shows the last 30 days by default: a stacked histogram (Success 24, Failed 5, Warning 3, Paused 2) and a paginated table of 34 executions. The \"State in any\" and \"Started Last 30 days\" chips are already present.",
            screen: "Executions › List",
            url: "/ui/main/executions",
            elements: ["Filter bar", "Chart", "Table", "Status badge", "Pagination", "Search", "Button"],
            observation: "A \"State in any\" chip is shown even though no state filter is active, which clutters the bar."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Adding a filter",
            caption: "\"Add filters\" opens a panel listing the available keys (Namespace, Flow ID, Kind, State, Scope, Hierarchy…), each with a description and a + button, plus a search and \"Add advanced filter\". The footer reads \"2 of 13 filters added\".",
            screen: "Executions › List",
            url: "/ui/main/executions",
            elements: ["Filter bar", "Dropdown", "Search", "Tooltip"],
            observation: ""
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Grouped states",
            caption: "The State filter groups states into families (Running, Paused, Completed, Failed) with counters. Checking the Failed group selects its 4 states; the Completed group is expanded to show Success, Warning…",
            screen: "Executions › List",
            url: "/ui/main/executions?filters[state][IN]=FAILED,KILLING,KILLED,CANCELLED",
            elements: ["Filter bar", "Dropdown", "Search", "Chart", "Table"],
            observation: "Grouping by state family is an effective shortcut; the table updates live behind the panel."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Adding Warning",
            caption: "Warning is checked in the Completed group (counter 1/5): \"5 State selected\", the chip shows \"State in FAILED +4\" and the table now shows the newsletter_dispatch executions in Warning.",
            screen: "Executions › List",
            url: "/ui/main/executions?filters[state][IN]=FAILED,KILLING,KILLED,CANCELLED,WARNING",
            elements: ["Filter bar", "Dropdown", "Table", "Status badge"],
            observation: "The \"FAILED +4\" chip hides that Warning is part of the selection: the user has to reopen the panel to find out."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Filtered result",
            caption: "With the panel closed, the histogram contains only red and orange bars, and the table lists Failed and Warning executions.",
            screen: "Executions › List",
            url: "/ui/main/executions?filters[state][IN]=FAILED,KILLING,KILLED,CANCELLED,WARNING",
            elements: ["Filter bar", "Chart", "Table", "Status badge"],
            observation: ""
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "Interval panel",
            caption: "Clicking the \"Started Last 30 days\" chip opens the Interval panel: Predefined / Custom Range tabs, a list of time ranges and an \"Apply to\" choice (Start date, End date, Start or end date).",
            screen: "Executions › List",
            url: "/ui/main/executions",
            elements: ["Filter bar", "Date picker", "Dropdown"],
            observation: "Choosing the reference date (start, end, or either) is rare and useful for long-running executions."
        },
        {
            key: "s7",
            file: "07.jpg",
            title: "Time range selection",
            caption: "The dropdown offers ranges from \"Last 5 minutes\" to \"All time\"; \"Last 30 days\" is checked. The user selects \"Last 1 hour\".",
            screen: "Executions › List",
            url: "/ui/main/executions",
            elements: ["Filter bar", "Dropdown", "Date picker"],
            observation: ""
        },
        {
            key: "s8",
            file: "08.jpg",
            title: "Last-hour result",
            caption: "The chip becomes \"Started Last 1 hour\", the URL contains timeRange=PT1H and dateFilter=START_DATE, and the histogram now splits into bars of a few minutes with a duration line.",
            screen: "Executions › List",
            url: "/ui/main/executions?filters[timeRange][EQUALS]=PT1H&dateFilter=START_DATE",
            elements: ["Filter bar", "Chart", "Table", "Status badge"],
            observation: "The chart adapts its granularity to the range: over 30 days everything fit in one bar, over 1 h individual executions stand out."
        },
        {
            key: "s9",
            file: "09.jpg",
            title: "Timeline view",
            caption: "The \"Timeline\" button replaces the histogram with a timeline: a minimap of the range, then one row per namespace (company.marketing, company.data) with failed runs placed in time.",
            screen: "Executions › List",
            url: "/ui/main/executions?filters[timeRange][EQUALS]=PT1H",
            elements: ["Chart", "Filter bar", "Table", "Button"],
            observation: "The Timeline groups by namespace and shows \"8 runs / 8 failed\": handy for spotting a wave of simultaneous failures."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Click \"Add filters\""},
        {from: "s2", to: "s3", label: "Select \"State\", then the Failed group"},
        {from: "s3", to: "s4", label: "Check \"Warning\""},
        {from: "s4", to: "s5", label: "Close the panel"},
        {from: "s5", to: "s6", label: "Click the \"Started\" chip"},
        {from: "s6", to: "s7", label: "Open the time range list"},
        {from: "s7", to: "s8", label: "Select \"Last 1 hour\""},
        {from: "s8", to: "s9", label: "Click \"Timeline\""}
    ]
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/executions")
    await shot("s1", {wait: 1500})

    await page.getByRole("button", {name: "Add filters"}).click()
    await page.waitForTimeout(1500)
    await shot("s2", {instant: true})

    await page.getByText("State", {exact: true}).last().click()
    await page.waitForTimeout(800)
    const statePanel = page.locator(".edit-popper").first()
    await statePanel.locator("button.group-toggle[aria-label=Failed]").click()
    await page.waitForTimeout(400)
    await statePanel.locator("[aria-label=\"Expand Completed\"]").click()
    await page.waitForTimeout(600)
    await shot("s3", {instant: true})

    await statePanel.getByText("Warning", {exact: true}).first().click()
    await page.waitForTimeout(800)
    await shot("s4", {instant: true})

    await statePanel.locator("button[aria-label=Close]").first().click()
    await shot("s5", {wait: 1500})

    await page.locator(".filter-chip").filter({hasText: "Started"}).first().click()
    await page.waitForTimeout(900)
    await shot("s6", {instant: true})

    const intervalPanel = page.locator(".edit-popper").first()
    await intervalPanel.locator(".kel-select").first().click()
    await page.waitForTimeout(800)
    await shot("s7", {instant: true})

    await visibleDropdownItems(page).filter({hasText: "Last 1 hour"}).first().click()
    await page.waitForTimeout(800)
    const close = intervalPanel.locator("button[aria-label=Close]").first()
    if (await close.isVisible()) {
        await close.click()
    }
    await shot("s8", {wait: 1500})

    await page.getByText("Timeline", {exact: true}).click()
    await shot("s9", {wait: 1500})
}

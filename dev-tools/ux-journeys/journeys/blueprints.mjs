import {settle} from "../lib.mjs"

export const journey = {
    id: "blueprints",
    title: "Start from a blueprint (offline)",
    summary: "The user looks for a flow template in Blueprints, first from the sidebar and then from the editor's Blueprints panel. Community blueprints are loaded from api.kestra.io, which is unreachable in this environment: both entry points show a generic 404 page.",
    category: "Create",
    area: "Blueprints",
    tags: ["blueprints", "templates", "offline", "error", "404"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Blueprints entry in the sidebar",
            caption: "In the sidebar's Resources section, the user hovers the \"Blueprints\" entry, below Namespaces, Assets, Cases and Plugins.",
            screen: "Namespaces › List",
            url: "/ui/main/namespaces",
            elements: ["Sidebar", "File tree"],
            observation: ""
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "404 page instead of the catalog",
            caption: "The URL /ui/main/blueprints/flow/community shows \"Page not found – The requested URL was not found on this server\" with a \"Back to dashboard\" button. Calls to api.kestra.io/v1/blueprints failed in the background.",
            screen: "Blueprints › List",
            url: "/ui/main/blueprints/flow/community",
            elements: ["Empty state", "Button", "Sidebar"],
            observation: "A network failure reaching the remote catalog is presented as a nonexistent URL: the user cannot tell the problem is connectivity, and cannot retry."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Editor Blueprints panel",
            caption: "In a new flow's editor, the Blueprints tab opens a right-hand panel showing the same 404 page; the page title in the header also becomes \"Page not found\" even though the editor is still usable.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new",
            elements: ["Split view", "Code editor", "Empty state", "Tabs", "Tooltip"],
            observation: "An error in a secondary panel replaces the title of the whole page, and the \"Back to dashboard\" button inside a side panel would take the user out of the editor."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Click \"Blueprints\""},
        {from: "s2", to: "s3", label: "New flow, then tab \"Blueprints\""}
    ]
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/namespaces")
    await settle(page, 1200)
    const sidebarEntry = page.locator("a[href=\"/ui/main/blueprints/flow/community\"]").first()
    await sidebarEntry.hover()
    await shot("s1", {wait: 600})

    await sidebarEntry.click()
    await shot("s2", {wait: 2500})

    await page.goto("/ui/main/flows/new")
    await settle(page, 1500)
    await page.getByText("Blueprints", {exact: true}).filter({visible: true}).last().click()
    await shot("s3", {wait: 3000})
}

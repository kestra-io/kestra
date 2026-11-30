import fs from "node:fs/promises"
import path from "node:path"
import {fileURLToPath} from "node:url"

import {pasteInEditor} from "../lib.mjs"

const HELLO_WORLD = path.join(path.dirname(fileURLToPath(import.meta.url)), "../seed/flows/hello_world.yml")

export const journey = {
    id: "create-flow",
    title: "Create a first flow",
    summary: "Starting from an empty flow list, the user opens the editor, replaces the sample YAML with a hello world flow that has one input and two Log tasks, then publishes the revision. The editor combines code, contextual documentation and topology in panels.",
    category: "Create",
    area: "Flows",
    tags: ["yaml", "editor", "topology", "publishing", "draft"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Empty flow list",
            caption: "The Flows page shows the table columns (Id, Labels, Namespace, Last execution…) and a \"No flows found\" empty state. The user clicks the purple \"Create\" button at the top right.",
            screen: "Flows › List",
            url: "/ui/main/flows",
            elements: ["Table", "Empty state", "Filter bar", "Search", "Button", "Sidebar"],
            observation: "The empty state offers no action (no \"Create\" button or link to blueprints in the center): the user has to find the button at the top right."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Editor with default YAML",
            caption: "The editor opens with a sample flow (id flow_XXXXXXX, namespace company.team, one Log task \"Hello World!\"). On the right, the \"Flow documentation\" Docs panel offers a three-step guide.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new",
            elements: ["Code editor", "Split view", "Tabs", "Button"],
            observation: "The Docs panel walks beginners through it step by step (id & namespace, tasks, inputs)."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Hello world YAML entered",
            caption: "The YAML is replaced with a hello_world flow with labels, a user_name input and two Log tasks. The Docs panel switches automatically to the Log plugin documentation (Overview, Properties, Examples). A dot on the tab signals unsaved changes.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new",
            elements: ["Code editor", "Split view", "Tabs"],
            observation: "The documentation follows the cursor: placing it on a task type opens that task's docs without leaving the editor."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Flow topology",
            caption: "The Topology tab shows a graph of the two tasks say_hello and log_summary, linked vertically, next to the code.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new",
            elements: ["Code editor", "Topology graph", "Split view", "Tabs", "Tooltip"],
            observation: "The topology panel header still shows the generated id (company.team / flow_XXXXXXX) while the YAML declares hello_world: the info is not synced before saving."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Save menu: Publish",
            caption: "The primary button is \"Save draft\"; its arrow opens the \"Publish\" option, described as making the revision live (triggers, calls from other flows, alerts).",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new",
            elements: ["Dropdown", "Button", "Code editor"],
            observation: "The draft / publish distinction is explained right in the menu, but the action that makes the flow executable is hidden behind the arrow."
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "Published flow",
            caption: "After \"Publish\", the URL becomes /flows/edit/company.team/hello_world, the flow tabs appear (Overview, Executions, Edit, Revisions…) and a \"Published\" toast confirms revision 1. The \"Execute\" button is now available.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/edit/company.team/hello_world/edit",
            elements: ["Toast", "Code editor", "Topology graph", "Tabs", "Breadcrumb", "Button"],
            observation: "The breadcrumb splits the namespace into clickable segments with menus (company ▾ / team / hello_world ▾)."
        },
        {
            key: "s7",
            file: "07.jpg",
            title: "Flow overview",
            caption: "The new flow's Overview tab shows a \"Start automating with Kestra\" empty state prompting the user to click Execute, and three help links (Get Started, Workflow Components, Video Tutorials).",
            screen: "Flow › Overview",
            url: "/ui/main/flows/edit/company.team/hello_world/overview",
            elements: ["Empty state", "Tabs", "Breadcrumb", "Button", "Card"],
            observation: "The \"Default Dashboard\" button carries a lock (Enterprise feature) but remains very prominent in OSS."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Click \"Create\""},
        {from: "s2", to: "s3", label: "Paste the YAML"},
        {from: "s3", to: "s4", label: "Click \"Topology\""},
        {from: "s4", to: "s5", label: "Click the \"Save draft\" arrow"},
        {from: "s5", to: "s6", label: "Click \"Publish\""},
        {from: "s6", to: "s7", label: "Tab \"Overview\""}
    ]
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/flows")
    await shot("s1")

    await page.getByRole("link", {name: "Create"}).or(page.getByRole("button", {name: "Create"})).first().click()
    await page.waitForSelector(".monaco-editor")
    await shot("s2", {wait: 1500})

    await pasteInEditor(page, await fs.readFile(HELLO_WORLD, "utf8"))
    await page.waitForTimeout(1500)
    await page.keyboard.press("Escape")
    await shot("s3", {wait: 1500})

    await page.getByText("Topology", {exact: true}).first().click()
    await shot("s4", {wait: 2000})

    await page.getByRole("button", {name: "Save draft"}).locator("xpath=following::button[1]").click()
    await page.waitForTimeout(800)
    await shot("s5", {instant: true})

    await page.locator(".kel-dropdown-menu__item").filter({hasText: "Publish"}).first().click()
    await page.waitForTimeout(1500)
    await shot("s6", {instant: true, toasts: true})

    await page.goto("/ui/main/flows/edit/company.team/hello_world/overview")
    await shot("s7", {wait: 1500})
}

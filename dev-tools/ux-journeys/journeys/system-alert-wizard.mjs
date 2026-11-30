import {visibleDropdownItems} from "../lib.mjs"

export const journey = {
    id: "system-alert-wizard",
    title: "Create an alert with the system flow wizard",
    summary: "New on develop: the system namespace offers a three-step wizard (Trigger, Notify, Review) to create a flow that alerts on failures. The user configures an alert on company, but the generated flow is rejected by the editor's validator.",
    category: "Configuration",
    area: "Namespaces",
    tags: ["system flow", "alert", "wizard", "stepper", "validation", "new feature"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "\"Create a system flow\" wizard",
            caption: "The system namespace opens on the \"Create a system flow\" entry: a Trigger › Notify › Review stepper and a first \"When should this flow run?\" screen with four options (Execution state, Schedule, Webhook, Other trigger). Execution state is preselected, with FAILED and WARNING checked.",
            screen: "Namespace › System flow wizard",
            url: "/ui/main/namespaces/edit/system/blueprints",
            elements: ["Onboarding", "Form", "Card", "Tag", "Button", "Sidebar"],
            observation: "The \"Include sub-namespaces\" label runs into its description with no space (\"sub-namespacesFlows in child…\")."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Watched namespace selected",
            caption: "The company namespace is selected in \"Watch namespace\", with sub-namespaces included and the FAILED and WARNING states. The user clicks Next.",
            screen: "Namespace › System flow wizard",
            url: "/ui/main/namespaces/edit/system/blueprints",
            elements: ["Form", "Dropdown", "Tag", "Button"],
            observation: ""
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Notify step",
            caption: "\"How should we notify your team?\" offers Slack, Microsoft Teams and Email, all marked \"Plugin not installed\" and greyed out, plus a Custom option. An orange message already reads \"Select at least one notification channel\".",
            screen: "Namespace › System flow wizard",
            url: "/ui/main/namespaces/edit/system/blueprints",
            elements: ["Form", "Card", "Alert", "Button", "Onboarding"],
            observation: "The validation error shows before any interaction, and three of the four channels are unusable on this plugin-less image."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Custom channel selected",
            caption: "The Custom card is checked: a note says a placeholder task will be added and must be replaced with a notification plugin. The Next button becomes active.",
            screen: "Namespace › System flow wizard",
            url: "/ui/main/namespaces/edit/system/blueprints",
            elements: ["Form", "Card", "Button"],
            observation: ""
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Summary and YAML preview",
            caption: "The Review step summarizes the alert in one sentence (\"When a flow in company (and sub-namespaces) reaches state FAILED, WARNING, notify via Custom\") and shows a \"LIVE\" YAML preview of the flow, with a \"Create flow\" button.",
            screen: "Namespace › System flow wizard",
            url: "/ui/main/namespaces/edit/system/blueprints",
            elements: ["Code editor", "Card", "Button", "Onboarding"],
            observation: "The plain-language summary sentence is a good check before creation."
        },
        {
            key: "s6",
            file: "06.jpg",
            title: "Prefilled flow in the editor",
            caption: "\"Create flow\" opens the editor on a new, unsaved flow (id system-flow-alert-flow_XXXXXXX); the header reports \"1 Error(s)\" and \"Warning(s) detected\" and the word conditions is underlined in red.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new?recipePreset=true",
            elements: ["Code editor", "Split view", "Alert", "Button"],
            observation: "The wizard produces an invalid flow on this version, and the id shown in the preview changes when the editor opens."
        },
        {
            key: "s7",
            file: "07.jpg",
            title: "Error detail",
            caption: "Clicking \"1 Error(s)\" shows: \"triggers[0].conditions: Unrecognized field \"conditions\" (class io.kestra.plugin.core.trigger.Flow)\". The Docs panel shows the Flow trigger documentation.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new?recipePreset=true",
            elements: ["Code editor", "Tooltip", "Split view"],
            observation: "The guided journey ends on a technical error that a beginner has to fix alone in the YAML."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Select the \"company\" namespace"},
        {from: "s2", to: "s3", label: "Click \"Next\""},
        {from: "s3", to: "s4", label: "Select \"Custom\""},
        {from: "s4", to: "s5", label: "Click \"Next\""},
        {from: "s5", to: "s6", label: "Click \"Create flow\""},
        {from: "s6", to: "s7", label: "Click \"1 Error(s)\""},
        {from: "s4", to: "s3", label: "Click \"Back\""}
    ]
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/namespaces")
    await page.waitForTimeout(1000)
    await page.getByText("system", {exact: true}).first().click()
    await shot("s1", {wait: 2000})

    await page.locator(".kel-select").filter({visible: true}).first().click()
    await page.waitForTimeout(700)
    await visibleDropdownItems(page).filter({hasText: /^\s*company\s*$/}).first().click()
    await page.waitForTimeout(500)
    await shot("s2", {instant: true})

    await page.locator("[data-test=recipe-next-btn]").click()
    await page.waitForTimeout(1200)
    await shot("s3")

    await page.getByText("Custom", {exact: true}).first().click()
    await page.waitForTimeout(1000)
    await shot("s4", {instant: true})

    await page.locator("[data-test=recipe-next-btn]").click()
    await page.waitForTimeout(1500)
    await shot("s5")

    await page.locator("[data-test=recipe-create-btn]").click()
    await page.waitForTimeout(2000)
    await shot("s6", {wait: 1500, toasts: true})

    await page.getByText(/1 Error/).first().click()
    await page.waitForTimeout(1000)
    await shot("s7", {instant: true})
}

const TOUR_STORAGE_KEY = "kestra.productTour.state"

export const journey = {
    id: "product-tour",
    title: "Follow the product tour",
    summary: "The 14-step guided tour promises to teach Kestra in under 5 minutes using an example flow. On this plugin-less image, the example uses a Python task that is not installed: the tour gets stuck at step 2 on a validation error.",
    category: "Onboarding",
    area: "Setup",
    tags: ["guided tour", "onboarding", "example", "error", "missing plugins", "ai"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Tour welcome",
            caption: "On the AI Copilot page, the \"Welcome to Kestra – Learn Kestra in under 5 minutes\" card lists the four goals (write and run a flow, recover from a failure, trigger on an event, chain two flows) with \"Start the tour\" and \"Skip tour\".",
            screen: "AI Copilot",
            url: "/ui/main/ai?tour=start",
            elements: ["Onboarding", "Card", "Button", "Search"],
            observation: "A clear promise and a low commitment (\"You can stop at any point\")."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Step 1: example flow",
            caption: "\"Step 1 of 14 – Write and run a flow\": the card explains that flows can be written from a prompt, but the tour uses a ready-made example. \"Use the example flow\" button.",
            screen: "AI Copilot",
            url: "/ui/main/ai",
            elements: ["Onboarding", "Card", "Button"],
            observation: "A segmented progress bar (14 segments) shows the user where they are in the tour."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "Step 2: the flow in the editor",
            caption: "The editor opens on the tutorial/order_summary flow (an HTTP Download task and a Python task), highlighted by a purple halo. The card explains both tasks and offers \"Save and execute\"; the header already shows \"1 Error(s)\" and the Python type is underlined in red.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new?onboardingPreset=true",
            elements: ["Onboarding", "Code editor", "Card", "Alert", "Button"],
            observation: "The tour example depends on the Python scripts plugin, which is missing from the image, and on a call to dummyjson.com: the error is visible before the user even acts."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "Failed validation",
            caption: "\"Save and execute\" triggers a \"Validation failed\" notification: \"Invalid type: io.kestra.plugin.scripts.python.Script\" followed by a technical trace, with a \"Fix with AI\" button.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new?onboardingPreset=true",
            elements: ["Toast", "Onboarding", "Code editor", "Button"],
            observation: "The message exposes a Java reference chain (FlowWithSource, ArrayList) to a user who is just discovering the product."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Fix with AI under the tour",
            caption: "\"Fix with AI\" opens the AI Copilot panel with the error prefilled, but it stays greyed out under the tour overlay; the step 2 card shows the error in red and the tour cannot move forward.",
            screen: "Flow › Editor",
            url: "/ui/main/flows/new?onboardingPreset=true",
            elements: ["Onboarding", "Drawer", "Alert", "Code editor"],
            observation: "The suggested way out (Copilot) is hidden by the tour overlay: the user's only option is \"Skip tour\"."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Click \"Start the tour\""},
        {from: "s2", to: "s3", label: "Click \"Use the example flow\""},
        {from: "s3", to: "s4", label: "Click \"Save and execute\""},
        {from: "s4", to: "s5", label: "Click \"Fix with AI\""}
    ]
}

function nextButton(page) {
    return page.locator(".guide-card button.kel-button--primary").filter({visible: true}).first()
}

export async function capture({page, shot}) {
    await page.goto("/ui/main/flows")
    await page.evaluate((key) => localStorage.removeItem(key), TOUR_STORAGE_KEY)
    await page.goto("/ui/main/ai?tour=start")
    await shot("s1", {wait: 2000})

    await nextButton(page).click()
    await shot("s2", {wait: 1500})

    await nextButton(page).click()
    await shot("s3", {wait: 2500})

    await nextButton(page).click()
    await page.waitForTimeout(2000)
    await shot("s4", {instant: true, toasts: true})

    await page.getByRole("button", {name: /Fix with AI/}).filter({visible: true}).first().click({force: true})
    await page.waitForTimeout(6000)
    await shot("s5", {instant: true, toasts: true})
}

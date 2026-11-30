export const journey = {
    id: "first-launch",
    title: "Launch Kestra for the first time and create the admin",
    summary: "On a fresh instance, the user creates the administrator account, answers a short questionnaire, then enters the UI. A three-step vertical stepper guides the journey up to the AI Copilot, where a guided tour is offered.",
    category: "Onboarding",
    area: "Setup",
    tags: ["setup", "admin", "password", "questionnaire", "guided tour"],
    steps: [
        {
            key: "s1",
            file: "01.jpg",
            title: "Empty admin form",
            caption: "First visit: the /ui/setup page shows the stepper (Create admin user, Tell us more, Start Kestra UI) and a form with email, password and confirmation. Password rules are listed in grey and the \"Create admin user\" button is disabled.",
            screen: "Setup › Admin",
            url: "/ui/setup",
            elements: ["Form", "Onboarding", "Button"],
            observation: "Password rules are shown before typing, which avoids trial and error."
        },
        {
            key: "s2",
            file: "02.jpg",
            title: "Filled admin form",
            caption: "The email admin@kestra.local and the password are entered: the four rules and \"Passwords match\" turn green, and the \"Create admin user\" button becomes active.",
            screen: "Setup › Admin",
            url: "/ui/setup",
            elements: ["Form", "Onboarding", "Button"],
            observation: "Real-time, rule-by-rule validation with clear green feedback."
        },
        {
            key: "s3",
            file: "03.jpg",
            title: "\"Tell us more\" questionnaire",
            caption: "Step 2 \"Help us improve Kestra OSS\": a menu for the main goal (here \"Learning / exploring\"), checkboxes for planned uses and an option to subscribe to product updates by email. A \"Skip\" button lets the user move on.",
            screen: "Setup › Profile",
            url: "/ui/setup",
            elements: ["Form", "Dropdown", "Onboarding", "Button"],
            observation: "The step is optional (Skip at the top right) and the email subscription is unchecked by default."
        },
        {
            key: "s4",
            file: "04.jpg",
            title: "\"You're all set\" confirmation",
            caption: "The first two steps are checked in green; a \"Congratulations! You're all set!\" card offers a single \"Start Kestra UI\" button.",
            screen: "Setup › Done",
            url: "/ui/setup",
            elements: ["Onboarding", "Button", "Card"],
            observation: "A confirmation step with no extra content: it adds a click without adding information (no reminder of credentials or next steps)."
        },
        {
            key: "s5",
            file: "05.jpg",
            title: "Landing on the AI Copilot",
            caption: "The user lands on the AI Copilot page (\"Turn your idea into a workflow\") with a prompt field, suggestions and a \"Kestra (free tier)\" model selector. A \"Welcome to Kestra\" panel offers to start the guided tour or skip it.",
            screen: "AI Copilot",
            url: "/ui/main/ai",
            elements: ["Sidebar", "Onboarding", "Card", "Button", "Search"],
            observation: "The default landing page is the AI Copilot rather than the dashboard; the sidebar already shows locked entries (Apps, Tests) reserved for Enterprise."
        }
    ],
    edges: [
        {from: "s1", to: "s2", label: "Enter email and password"},
        {from: "s2", to: "s3", label: "Click \"Create admin user\""},
        {from: "s3", to: "s4", label: "Click \"Continue\""},
        {from: "s3", to: "s4", label: "Click \"Continue\""},
        {from: "s4", to: "s5", label: "Click \"Start Kestra UI\""}
    ]
}

export async function capture({page, shot, credentials}) {
    await page.goto("/ui/")
    await shot("s1")

    await page.locator("input[type=email]").fill(credentials.username)
    const passwords = page.locator("input[type=password]")
    await passwords.nth(0).fill(credentials.password)
    await passwords.nth(1).fill(credentials.password)
    await passwords.nth(1).blur()
    await shot("s2")

    await page.getByRole("button", {name: "Create admin user"}).click()
    await page.locator(".survey-select").click()
    await page.getByRole("option", {name: "Learning / exploring"}).click()
    await page.getByText("Data workflows", {exact: true}).click()
    await page.getByText("Scheduling & recurring jobs").click()
    await shot("s3")

    await page.getByRole("button", {name: "Continue"}).click()
    await shot("s4", {wait: 2500})

    await page.getByRole("button", {name: "Start Kestra UI"}).click()
    await page.waitForURL(/\/ui\/main\/ai/)
    await shot("s5", {wait: 3000})
}

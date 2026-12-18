// @ts-check
import {mkdirSync, writeFileSync} from "node:fs"
import {join} from "node:path"
import {parseArgs} from "node:util"
import {chromium} from "playwright"

const THEMES = ["light", "dark"]

const {values, positionals: routes} = parseArgs({
    allowPositionals: true,
    options: {
        label: {type: "string", default: new Date().toISOString().replace(/[:.]/g, "-")},
        tenant: {type: "string", default: process.env.E2E_TENANT ?? "main"},
        width: {type: "string", default: "1440"},
        height: {type: "string", default: "900"},
    },
})

const origin = process.env.E2E_BASE_URL ?? "http://localhost:5173"
const username = process.env.E2E_USERNAME
const password = process.env.E2E_PASSWORD

if (routes.length === 0 || !username || !password) {
    console.error("Usage: E2E_USERNAME=… E2E_PASSWORD=… [E2E_BASE_URL=http://localhost:5173] npm run evidence -- [--label name] /flows /executions …")
    process.exit(2)
}

const out = join(import.meta.dirname, "../../.evidence", values.label)
mkdirSync(out, {recursive: true})

const slug = (route) => route.replace(/^\/+/, "").replace(/[^\w-]+/g, "_") || "home"

const browser = await chromium.launch()
const report = {origin, tenant: values.tenant, routes: {}}

try {
    for (const theme of THEMES) {
        const context = await browser.newContext({
            viewport: {width: Number(values.width), height: Number(values.height)},
            colorScheme: theme === "dark" ? "dark" : "light",
            locale: "en-US",
            timezoneId: "UTC",
        })
        await context.addInitScript((selected) => localStorage.setItem("theme", selected), theme)
        await context.tracing.start({screenshots: true, snapshots: true})
        const page = await context.newPage()

        await page.goto(`${origin}/ui/login`)
        await page.locator("input[type=\"email\"]").fill(username)
        await page.locator("input[autocomplete=\"current-password\"]").fill(password)
        await page.keyboard.press("Enter")
        await page.waitForURL((url) => !url.pathname.includes("/login"), {timeout: 30000})

        for (const route of routes) {
            const errors = []
            const onConsole = (message) => message.type() === "error" && errors.push(message.text())
            const onPageError = (error) => errors.push(String(error))
            page.on("console", onConsole)
            page.on("pageerror", onPageError)

            const response = await page.goto(`${origin}/ui/${values.tenant}${route}`, {waitUntil: "load"})
            await page.waitForLoadState("networkidle", {timeout: 8000}).catch(() => {})
            const screenshot = `${slug(route)}-${theme}.png`
            await page.screenshot({path: join(out, screenshot), fullPage: true})

            page.off("console", onConsole)
            page.off("pageerror", onPageError)
            report.routes[route] ??= {}
            report.routes[route][theme] = {status: response?.status() ?? null, url: page.url(), screenshot, errors}
        }

        await context.tracing.stop({path: join(out, `trace-${theme}.zip`)})
        await context.close()
    }
} finally {
    await browser.close()
}

writeFileSync(join(out, "report.json"), JSON.stringify(report, null, 4))

const failing = Object.entries(report.routes).flatMap(([route, byTheme]) =>
    Object.entries(byTheme).filter(([, result]) => result.errors.length > 0).map(([theme, result]) => `${route} (${theme}): ${result.errors.length} console error(s)`),
)
console.log(`Evidence written to ${out}`)
for (const line of failing) console.log(line)
process.exitCode = failing.length > 0 ? 1 : 0

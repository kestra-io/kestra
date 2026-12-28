import {statSync} from "node:fs"
import {dirname, resolve} from "node:path"
import {fileURLToPath} from "node:url"
import {describe, expect, it} from "vitest"

const REPO = resolve(dirname(fileURLToPath(import.meta.url)), "../../..")

const BUDGET_BYTES: Record<string, number> = {
    "AGENTS.md": 32_000,
    "ui/AGENTS.md": 70_000,
}

describe("agent instructions budget", () => {
    it.each(Object.entries(BUDGET_BYTES))("%s stays within its byte budget", (file, budget) => {
        const size = statSync(resolve(REPO, file)).size
        expect(size, `${file} is ${size} bytes, over its ${budget} byte budget. Every agent loads it on every task: replace a paragraph with a guard spec that fails, or cut prose that restates the code, before raising the budget.`).toBeLessThanOrEqual(budget)
    })
})

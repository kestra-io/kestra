import {mkdtempSync, mkdirSync, writeFileSync} from "node:fs"
import {tmpdir} from "node:os"
import {dirname, join, resolve} from "node:path"
import {fileURLToPath} from "node:url"
import {describe, expect, it} from "vitest"
import {findSuppressions} from "./suppressionGuard"

const UI = resolve(dirname(fileURLToPath(import.meta.url)), "../../..")

const scan = (files: Record<string, string>): string[] => {
    const dir = mkdtempSync(join(tmpdir(), "suppression-guard-"))
    for (const [name, content] of Object.entries(files)) {
        mkdirSync(dirname(join(dir, name)), {recursive: true})
        writeFileSync(join(dir, name), content)
    }
    return findSuppressions(dir, [dir])
}

describe("lint and type suppressions", () => {
    it("has no suppression directive in feature code", () => {
        const hits = findSuppressions(UI, [resolve(UI, "src"), resolve(UI, "packages/topology/src")])
        expect(
            hits,
            `Fix the code the rule flags instead of silencing it. A real exception goes in the rule's central config, scoped to its file, with its reason (see ui/AGENTS.md rule 14):\n${hits.join("\n")}`,
        ).toEqual([])
    })

    it("finds every directive spelling in scripts, templates and styles, and skips specs and stories", () => {
        const found = scan({
            "a.ts": "// eslint-disable-next-line no-console\n// oxlint-disable-line\n// @ts-ignore\n// @ts-nocheck\n// @ts-expect-error\nconst ok = 1\n",
            "b.vue": "<template>\n<!-- eslint-disable-next-line vue/no-v-html -->\n</template>\n<style>\n/* stylelint-disable */\n/* design-system-disable-start: why */\n/* design-system-disable-end */\n</style>\n",
            "c.css": "/* design-system-disable-next-line: why */\n",
            "d.spec.ts": "// eslint-disable-next-line\n",
            "e.stories.ts": "// @ts-ignore\n",
        })
        expect(found.sort()).toEqual(["a.ts:1", "a.ts:2", "a.ts:3", "a.ts:4", "a.ts:5", "b.vue:2", "b.vue:5", "b.vue:6", "c.css:1"])
    })
})

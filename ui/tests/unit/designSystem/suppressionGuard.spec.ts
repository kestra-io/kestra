import {mkdtempSync, mkdirSync, writeFileSync} from "node:fs"
import {tmpdir} from "node:os"
import {dirname, join, resolve} from "node:path"
import {fileURLToPath} from "node:url"
import {describe, expect, it} from "vitest"
import {countByFile} from "./deepSelectorGuard"
import {findSuppressions} from "./suppressionGuard"

const UI = resolve(dirname(fileURLToPath(import.meta.url)), "../../..")

const ALLOWED: Record<string, {lines: number; reason: string}> = {
    "src/utils/virtualScroller.ts": {lines: 1, reason: "the typed re-export that no-restricted-imports points everyone else to"},
    "src/components/no-code/components/tasks/TaskObject.vue": {lines: 1, reason: "unscoped style block for the teleported tooltip"},
    "src/composables/monaco/languages/yamlLanguageConfigurator.ts": {lines: 1, reason: "reads Monaco's private completion provider registry, which has no public accessor"},
    "src/composables/useNamespaces.ts": {lines: 1, reason: "the constructor narrows the generic parameters of EntityIterator"},
    "src/utils/global.ts": {lines: 2, reason: "String.prototype helpers the app still calls globally"},
    "src/components/flows/WebhookCurl.vue": {lines: 1, reason: "rethrows with the flow id in the message"},
    "src/routes/routes.ts": {lines: 1, reason: "layout component import without type declarations"},
    "src/components/content/ApiDoc.vue": {lines: 1, reason: "rapidoc ships no types"},
    "src/components/content/ApiDocee.vue": {lines: 1, reason: "rapidoc ships no types"},
    "src/components/utils/icons/icons.ts": {lines: 2, reason: "brand artwork, the colours are the asset rather than a themed surface"},
    "src/components/ai/copilot/CopilotMarkAnimation.vue": {lines: 1, reason: "brand artwork, the colours are the asset rather than a themed surface"},
    "packages/topology/src/topology.css": {lines: 1, reason: "the default node blue has no palette entry"},
    "packages/topology/src/standalone.css": {lines: 1, reason: "the standalone bundle copies the palette"},
}

const scan = (files: Record<string, string>): string[] => {
    const dir = mkdtempSync(join(tmpdir(), "suppression-guard-"))
    for (const [name, content] of Object.entries(files)) {
        mkdirSync(dirname(join(dir, name)), {recursive: true})
        writeFileSync(join(dir, name), content)
    }
    return findSuppressions(dir, [dir])
}

describe("lint and type suppressions", () => {
    const hits = findSuppressions(UI, [resolve(UI, "src"), resolve(UI, "packages/topology/src")])
    const counts = countByFile(hits)

    it("adds no suppression directive to feature code", () => {
        const offenders = hits.filter((hit) => {
            const file = hit.slice(0, hit.lastIndexOf(":"))
            return counts[file] > (ALLOWED[file]?.lines ?? 0)
        })
        expect(
            offenders,
            `Fix the code the rule flags instead of silencing it (see ui/AGENTS.md). A real exception goes in ALLOWED with its reason and needs a review:\n${offenders.join("\n")}`,
        ).toEqual([])
    })

    it("lists each allowed file with its current number of suppressions", () => {
        const stale = Object.entries(ALLOWED).filter(([file, {lines}]) => (counts[file] ?? 0) !== lines).map(([file]) => file)
        expect(stale, "Update or remove these entries in ALLOWED").toEqual([])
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

import {describe, expect, it} from "vitest"
import {mkdtempSync, mkdirSync, readdirSync, writeFileSync} from "node:fs"
import {tmpdir} from "node:os"
import {dirname, join, resolve} from "node:path"
import {fileURLToPath} from "node:url"
import {countByFile, findDoubleCasts} from "./typeCastGuard"

const UI = resolve(dirname(fileURLToPath(import.meta.url)), "../..")
const PACKAGES = readdirSync(resolve(UI, "packages"), {withFileTypes: true})
    .filter((entry) => entry.isDirectory())
    .map((entry) => resolve(UI, "packages", entry.name, "src"))
    .filter((dir) => {
        try {
            readdirSync(dir)
            return true
        } catch {
            return false
        }
    })

const ALLOWED: Record<string, {lines: number; reason: string}> = {
    "src/utils/kestraHttp.ts": {lines: 1, reason: "sseData is the single place that states the SDK yields the event data, not the Event envelope the spec declares"},
    "src/remoteComponents/useFederatedModule.ts": {lines: 1, reason: "TypeScript cannot correlate KnownSlotsPropNames[T] with KnownSlotProps[T] for a generic slot name"},
    "packages/design-system/src/index.ts": {lines: 8, reason: "seven lazy components keep their SFC type through defineAsyncComponent, and vue-i18n exposes its injection symbol only on the untyped app"},
    "packages/design-system/src/composables/useEditorActions.ts": {lines: 1, reason: "Monaco types getContribution as IEditorContribution, without the folding contribution's own API"},
    "packages/design-system/src/composables/useKsEditor.ts": {lines: 1, reason: "Monaco types getContribution as IEditorContribution, without the suggest controller's own API"},
    "packages/design-system/src/composables/useSuggestWidgetIcons.ts": {lines: 1, reason: "Monaco types getContribution as IEditorContribution, without the suggest controller's own API"},
    "packages/kestra-sdk/src/client-facade.ts": {lines: 3, reason: "adapts the axios-shaped facade config and text bodies to hey-api's resolved request options"},
    "packages/kestra-sdk/src/index.ts": {lines: 1, reason: "import.meta.env is a Vite type the framework-free SDK package does not load"},
    "packages/topology/src/utils/vueFlowUtils.ts": {lines: 1, reason: "@types/dagre declares children() as a string while graphlib returns an array"},
}

describe("double type casts", () => {
    const hits = findDoubleCasts(UI, [resolve(UI, "src"), ...PACKAGES])
    const counts = countByFile(hits)

    it("adds no `as unknown as` or `as any as` to production code", () => {
        const offenders = hits.filter((hit) => {
            const file = hit.slice(0, hit.lastIndexOf(":"))
            return counts[file] > (ALLOWED[file]?.lines ?? 0)
        })
        expect(
            offenders,
            `Fix the type at its source (the SDK patch in packages/hey-api-plugin, a declaration, a narrower helper) instead of casting through unknown:\n${offenders.join("\n")}`,
        ).toEqual([])
    })

    it("lists each allowed file with its current number of double casts", () => {
        const stale = Object.entries(ALLOWED).filter(([file, {lines}]) => (counts[file] ?? 0) !== lines).map(([file]) => file)
        expect(stale, "Update or remove these entries in ALLOWED").toEqual([])
    })

    it("catches every spelling and skips tests, stories and generated code", () => {
        const root = mkdtempSync(join(tmpdir(), "type-cast-guard-"))
        const src = join(root, "src")
        mkdirSync(join(src, "__tests__"), {recursive: true})
        mkdirSync(join(src, "openapi"), {recursive: true})
        writeFileSync(join(src, "a.ts"), "const a = b as unknown as C\nconst d = e as  any  as F\nconst g = h as I\n")
        writeFileSync(join(src, "b.vue"), "<script setup lang=\"ts\">\nconst x = y as unknown as Z\n</script>\n")
        writeFileSync(join(src, "c.spec.ts"), "const a = b as unknown as C\n")
        writeFileSync(join(src, "d.stories.ts"), "const a = b as unknown as C\n")
        writeFileSync(join(src, "e.d.ts"), "declare const a: unknown\n")
        writeFileSync(join(src, "__tests__", "f.ts"), "const a = b as unknown as C\n")
        writeFileSync(join(src, "openapi", "g.ts"), "const a = b as unknown as C\n")

        expect(findDoubleCasts(root, [src]).sort()).toEqual(["src/a.ts:1", "src/a.ts:2", "src/b.vue:2"])
    })
})

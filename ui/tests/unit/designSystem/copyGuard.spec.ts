import {describe, expect, it} from "vitest"
import {mkdtempSync, writeFileSync} from "node:fs"
import {tmpdir} from "node:os"
import {dirname, join, resolve} from "node:path"
import {fileURLToPath} from "node:url"
import {type CopyRule, findCopyProblems, findPlaceholderKeys, formatFinding, readMessages} from "./copyGuard"

const UI = resolve(dirname(fileURLToPath(import.meta.url)), "../../..")

const ALLOWED: Record<string, {rule: CopyRule; reason: string}> = {
    "logs_view.loop.show-in-overview": {rule: "sentence-case", reason: "names the Overview tab, and en.json capitalises the UI elements it points to"},
    "logs_view.loop.show-in-overview-for": {rule: "sentence-case", reason: "names the Overview tab, and en.json capitalises the UI elements it points to"},
    "source_search.exclusion_title": {rule: "sentence-case", reason: "names the Replace all button, and en.json capitalises the UI elements it points to"},
    "key_usages.caveat": {rule: "glossary", reason: "kv() is the Pebble function a flow calls, spelled as it is written in code"},
}

const check = (messages: Record<string, string>, placeholderKeys: string[] = []): string[] =>
    findCopyProblems(messages, new Set(placeholderKeys)).map(formatFinding)

describe("English copy", () => {
    const messages = readMessages(resolve(UI, "src/translations/en.json"))
    const placeholderKeys = findPlaceholderKeys([resolve(UI, "src"), resolve(UI, "packages")], Object.keys(messages))
    const findings = findCopyProblems(messages, placeholderKeys)

    it("follows the glossary, sentence case and the placeholder rule in en.json", () => {
        const offenders = findings.filter(({key, rule}) => ALLOWED[key]?.rule !== rule).map(formatFinding)
        expect(
            offenders,
            `Use the glossary term, sentence case for labels, and no trailing ellipsis in placeholders (see ui/AGENTS.md). Edit only en.json, CI regenerates the other locales:\n${offenders.join("\n")}`,
        ).toEqual([])
    })

    it("follows the same rules in the topology package en.json", () => {
        const topology = readMessages(resolve(UI, "packages/topology/src/translations/en.json"))
        const offenders = findCopyProblems(topology, findPlaceholderKeys([resolve(UI, "packages/topology/src")], Object.keys(topology))).map(formatFinding)
        expect(offenders).toEqual([])
    })

    it("lists each allowed key with a finding it still has", () => {
        const stale = Object.entries(ALLOWED).filter(([key, {rule}]) => !findings.some((finding) => finding.key === key && finding.rule === rule)).map(([key]) => key)
        expect(stale, "Remove these entries from ALLOWED").toEqual([])
    })

    it("finds the placeholders bound in source and the keys named after a placeholder", () => {
        const dir = mkdtempSync(join(tmpdir(), "copy-guard-"))
        writeFileSync(join(dir, "Search.vue"), "<template><KsSearch :placeholder=\"$t('jump')\" /><KsButton :label=\"$t('ignored')\" /></template>")
        writeFileSync(join(dir, "useSearch.ts"), "const field = {placeholder: t(\"filter\")}")
        expect([...findPlaceholderKeys([dir], ["jump", "filter", "ignored", "form.name_placeholder", "title"])].sort()).toEqual(["filter", "form.name_placeholder", "jump"])
    })
})

describe("copy rules", () => {
    it("asks for the glossary spelling of an acronym or a phrase", () => {
        expect(check({"id": "Id", "execution id": "Execution Id", "export_csv": "Export as CSV", "tz": "Time Zone", "hint": "A flow with the same id exists."})).toEqual([
            "[glossary] id = \"Id\": \"Id\" -> \"ID\"",
            "[glossary] execution id = \"Execution Id\": \"Id\" -> \"ID\"",
            "[glossary] export_csv = \"Export as CSV\": \"Export as\" -> \"Export to\"",
            "[glossary] tz = \"Time Zone\": \"Time Zone\" -> \"timezone\"",
            "[glossary] hint = \"A flow with the same id exists.\": \"id\" -> \"ID\"",
        ])
    })

    it("leaves code, file names, interpolations and quoted values alone", () => {
        expect(check({
            a: "Execution ID",
            b: "Open config.json",
            c: "Copy {id} to the clipboard",
            d: "Set <code>id</code> on the task",
            e: "Rename \"Id\" to a new value",
            f: "Read flow_id and taskrun.id from the context",
            g: "Export to CSV",
        })).toEqual([])
    })

    it("asks for sentence case in a label, each plural form included", () => {
        expect(check({create_flow: "Create Flow", servers: "{count} MCP Server | {count} MCP Servers"})).toEqual([
            "[sentence-case] create_flow = \"Create Flow\": lowercase \"Flow\"",
            "[sentence-case] servers = \"{count} MCP Server | {count} MCP Servers\": lowercase \"Server\", \"Servers\"",
        ])
    })

    it("keeps proper nouns and the first word capitalised", () => {
        expect(check({a: "Create flow", b: "Open in Kestra Enterprise Edition", c: "Connect Claude Code", d: "Sign in with GitHub", e: "{count} flows"})).toEqual([])
    })

    it("treats a sentence or a text longer than eight words as a message, not a label", () => {
        expect(check({
            a: "The Flow was saved.",
            b: "Compare two versions in the Revisions tab:",
            c: "Go to the Editor. Then run the Flow",
            d: "Install the plugin in your Kestra instance to unlock Task Runners",
        })).toEqual([])
    })

    it("drops the trailing ellipsis from a placeholder only", () => {
        expect(check({triggers_search: "Search triggers...", replace: "Replace…", loading: "Loading..."}, ["triggers_search", "replace"])).toEqual([
            "[placeholder-ellipsis] triggers_search = \"Search triggers...\": drop the trailing ellipsis from the placeholder",
            "[placeholder-ellipsis] replace = \"Replace…\": drop the trailing ellipsis from the placeholder",
        ])
    })
})

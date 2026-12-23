import {describe, expect, it} from "vitest"
import {ESLint} from "eslint"
import {dirname, resolve} from "node:path"
import {fileURLToPath} from "node:url"
import {NATIVE_CONTROL_RESTRICTIONS, NATIVE_CONTROLS_ALLOWED} from "../../../scripts/native-controls/nativeControls.mjs"

const UI = resolve(dirname(fileURLToPath(import.meta.url)), "../../..")
const RULE = "vue/no-restricted-syntax"

const FIXTURE = `<template>
    <div>
        <button type="button">a</button>
        <button
            type="button"
        >
            b
        </button>
        <select><option>c</option></select>
        <textarea />
        <table><tbody><tr><td>d</td></tr></tbody></table>
        <input>
        <input type="text">
        <input :type="kind">
        <input type="hidden" name="from" value="/">
        <input type="file" accept=".zip">
        <KsButton>e</KsButton>
        <KsInput />
        <KsTable />
    </div>
</template>
`
const FLAGGED_LINES = [3, 4, 9, 10, 11, 12, 13, 14]

const flaggedLines = (results: ESLint.LintResult[]) => results
    .flatMap((result) => result.messages)
    .filter((message) => message.ruleId === RULE)
    .map((message) => message.line)

describe("native form and table controls", () => {
    const eslint = new ESLint({cwd: UI})

    it("flags every native control spelling in feature templates and names its Ks replacement", async () => {
        for (const filePath of ["src/components/NativeControlFixture.vue", "packages/topology/src/NativeControlFixture.vue"]) {
            const results = await eslint.lintText(FIXTURE, {filePath: resolve(UI, filePath)})
            expect(flaggedLines(results), filePath).toEqual(FLAGGED_LINES)
            expect(results[0].messages.filter((message) => message.ruleId === RULE).every((message) => /Ks[A-Z]/.test(message.message))).toBe(true)
        }
    })

    it("leaves the design system, which builds the Ks controls, alone", async () => {
        const results = await eslint.lintText(FIXTURE, {filePath: resolve(UI, "packages/design-system/src/components/NativeControlFixture.vue")})
        expect(flaggedLines(results)).toEqual([])
    })

    it("lists each allowed file with its current number of native controls", async () => {
        const withoutAllowlist = new ESLint({cwd: UI, overrideConfig: {files: ["**/*.vue"], rules: {[RULE]: ["error", ...NATIVE_CONTROL_RESTRICTIONS]}}})
        const results = await withoutAllowlist.lintFiles(Object.keys(NATIVE_CONTROLS_ALLOWED).map((file) => resolve(UI, file)))
        const counts = Object.fromEntries(results.map((result) => [
            result.filePath.slice(UI.length + 1),
            result.messages.filter((message) => message.ruleId === RULE).length,
        ]))
        const stale = Object.entries(NATIVE_CONTROLS_ALLOWED).filter(([file, {count}]) => counts[file] !== count).map(([file, {count}]) => `${file}: allowed ${count}, found ${counts[file] ?? 0}`)
        expect(stale, "Update or remove these entries in NATIVE_CONTROLS_ALLOWED (scripts/native-controls/nativeControls.mjs)").toEqual([])
    }, 60_000)
})

import {describe, expect, it} from "vitest"
import {dirname, resolve} from "node:path"
import {fileURLToPath} from "node:url"
import {countByFile} from "./deepSelectorGuard"
import {findKelClasses, kelClassLines} from "./kelClassGuard"

const UI = resolve(dirname(fileURLToPath(import.meta.url)), "../../..")

const ALLOWED: Record<string, {lines: number; reason: string}> = {
    "packages/topology/src/standalone.css": {lines: 61, reason: "generated from the design-system Element Plus styles by generate-standalone-css.mjs and checked by standalone.test.ts"},
    "src/styles/app.css": {lines: 2, reason: "keeps the first-column gutter of the plain KsTable that kestra-ee marks full-width-table until KsTable has its own gutter"},
    "src/components/SurveyDialog.vue": {lines: 17, reason: "draws a ring radio and a larger checkbox that KsRadio and KsCheckbox do not offer yet"},
    "src/components/inputs/InputsForm.vue": {lines: 8, reason: "the FILE input is hand-built on ElInput markup because the design system has no file input yet"},
    "src/styles/layout/element-plus-overload.css": {lines: 3, reason: "global styles of the hand-built FILE input in InputsForm.vue, which no design-system component renders"},
    "src/components/logs/LogLevelNavigator.vue": {lines: 2, reason: "the static log-level pill borrows the KsSelect field look and no Ks component renders a static pill"},
    "src/components/no-code/styles/code.css": {lines: 2, reason: "sets the font size of the inputs in the shared no-code wrapper and KsInput has no font-size variable yet"},
    "src/components/onboarding/tour/TourOverlay.vue": {lines: 1, reason: "detects an open Element Plus dialog, drawer or message box from outside it and the design system exposes no open-overlay state"},
}

describe("kel class detector", () => {
    it.each([
        ["a scoped selector", ".kel-button { color: red; }"],
        ["a compound selector", ".label.kel-check-tag.is-checked { color: red; }"],
        ["a nested selector", "    & .kel-table__row { color: red; }"],
        ["a global selector", ":global(.kel-popper.ks-tooltip) { max-width: 300px; }"],
        ["a template class", "<div class=\"kel-input kel-input-file\">"],
        ["a popper class prop", "<KsSelect popper-class=\"kel-select-dropdown--wide\" />"],
        ["a camel-case popper class prop", "<KsTooltip popperClass=\"kel-popper--wide\" />"],
        ["a notification option", "KsNotification({customClass: \"kel-notification__large\"})"],
        ["a DOM query", "element.closest(\".kel-tree-node\")"],
        ["a querySelectorAll list", "document.querySelectorAll(\".kel-overlay-dialog, .kel-overlay\")"],
    ])("catches %s", (_name, source) => {
        expect(kelClassLines(`<template>\n${source}\n</template>`)).toEqual([2])
    })

    it.each([
        ["a --kel variable", ".tag { font-size: var(--kel-tag-font-size); }"],
        ["a word ending in kel", ".skel-row { color: red; }"],
        ["a CSS comment", "/* .kel-button sets the height */"],
        ["a line comment", "// the .kel-button rule"],
        ["an HTML comment", "<!-- KsButton renders .kel-button -->"],
    ])("ignores %s", (_name, source) => {
        expect(kelClassLines(source)).toEqual([])
    })
})

describe("kel classes", () => {
    const hits = findKelClasses(UI, [resolve(UI, "src"), resolve(UI, "packages/topology/src")])
    const counts = countByFile(hits)

    it("adds no Element Plus class to feature code", () => {
        const offenders = hits.filter((hit) => {
            const file = hit.slice(0, hit.lastIndexOf(":"))
            return counts[file] > (ALLOWED[file]?.lines ?? 0)
        })
        expect(
            offenders,
            `Style a Ks* component through its props, slots or --ks-* variables, not its kel-* classes; extend the component in the design system when it lacks one (see ui/AGENTS.md rule 7):\n${offenders.join("\n")}`,
        ).toEqual([])
    })

    it("lists each allowed file with its current number of kel class lines", () => {
        const stale = Object.entries(ALLOWED).filter(([file, {lines}]) => (counts[file] ?? 0) !== lines).map(([file]) => file)
        expect(stale, "Update or remove these entries in ALLOWED").toEqual([])
    })
})

import {describe, expect, it} from "vitest"
import {dirname, resolve} from "node:path"
import {fileURLToPath} from "node:url"
import stylelint from "stylelint"

const UI = resolve(dirname(fileURLToPath(import.meta.url)), "../../..")
const RULE = "declaration-property-unit-disallowed-list"

const lint = async (file: string, code: string) => {
    const {results} = await stylelint.lint({code, codeFilename: resolve(UI, file), configFile: resolve(UI, "stylelint.config.mjs"), cwd: UI})
    return results[0].warnings.map(({rule, text}) => rule === RULE ? text.match(/ in "([^"]+)"/)![1] : rule)
}

const css = (declarations: string) => `.fixture {\n${declarations}\n}\n`

describe("px lengths in feature styles", () => {
    it("reports px in every spacing, radius and font-size spelling", async () => {
        const reported = await lint("src/components/Fixture.css", css([
            "padding: 4px;",
            "padding-inline-start: 4px;",
            "margin: 0 -8px;",
            "margin-block: 2PX;",
            "gap: 4px;",
            "row-gap: 4px;",
            "column-gap: 4px;",
            "inset: 4px;",
            "inset-inline-end: 4px;",
            "border-radius: 4px;",
            "border-top-left-radius: 4px;",
            "border-start-end-radius: 4px;",
            "font-size: 12px;",
            "padding-left: calc(0.5rem - 3px);",
            "margin-top: var(--fixture, 4px);",
        ].join("\n")))

        expect(reported).toEqual([
            "padding", "padding-inline-start", "margin", "margin-block", "gap", "row-gap", "column-gap", "inset",
            "inset-inline-end", "border-radius", "border-top-left-radius", "border-start-end-radius", "font-size",
            "padding-left", "margin-top",
        ])
    })

    it("reports px in scoped, SCSS and inline styles of a component", async () => {
        const reported = await lint("packages/topology/src/Fixture.vue", [
            "<template><div style=\"padding: 4px\"></div></template>",
            "<style scoped>.a { margin: 4px; }</style>",
            "<style lang=\"scss\">.b { gap: 4px; }</style>",
        ].join("\n"))

        expect(reported).toEqual(["padding", "margin", "gap"])
    })

    it("accepts tokens, rem and properties outside the token families", async () => {
        const reported = await lint("src/components/Fixture.css", [
            css([
                "padding: var(--ks-spacing-px) var(--ks-spacing-2);",
                "gap: 0.125rem;",
                "border-radius: var(--ks-radius-base);",
                "font-size: var(--ks-font-size-sm);",
                "margin: 0;",
                "border-width: 1px;",
                "width: 4px;",
                "height: 4px;",
                "line-height: 16px;",
                "top: 4px;",
            ].join("\n")),
            "@media (max-width: 768px) { .fixture { padding: 0; } }",
        ].join("\n"))

        expect(reported).toEqual([])
    })

    it("leaves the design system and the generated topology stylesheet alone", async () => {
        expect(await lint("packages/design-system/src/components/Fixture.css", css("padding: 4px;"))).toEqual([])
        expect(await lint("packages/topology/src/standalone.css", css("padding: 4px;"))).toEqual([])
    })

    it("accepts a disable comment only with a reason, and only where it is needed", async () => {
        const directive = `/* stylelint-disable-next-line ${RULE}`

        expect(await lint("src/components/Fixture.css", css(`${directive} -- pill shape */\nborder-radius: 999px;`))).toEqual([])
        expect(await lint("src/components/Fixture.css", css(`${directive} */\nborder-radius: 999px;`))).toEqual(["--report-descriptionless-disables"])
        expect(await lint("src/components/Fixture.css", css(`${directive} -- pill shape */\nborder-radius: 1rem;`))).toEqual(["--report-needless-disables"])
    })
})

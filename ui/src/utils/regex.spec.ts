import {describe, expect, it} from "vitest"
import RegexProvider from "./regex"

describe("Regex", () => {
    it("before separator", () => {
        expect(new RegExp(RegexProvider.beforeSeparator()).exec("a b")?.[1]).eq("a")
        expect(new RegExp(RegexProvider.beforeSeparator()).exec("a}b")?.[1]).eq("a")
        expect(new RegExp(RegexProvider.beforeSeparator()).exec("a:b")?.[1]).eq("a")
        expect(new RegExp(RegexProvider.beforeSeparator()).exec("a\nb")?.[1]).eq("a")
        expect(new RegExp(RegexProvider.beforeSeparator()).exec("ab c")?.[1]).eq("ab")
    })

    it("capture pebble var root", () => {
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{a")?.[1]).eq("a")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{a.b")).toBeNull()
        expect(new RegExp(RegexProvider.capturePebbleVarRoot).exec("{{a.b")).toBeNull()
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{.a")).toBeNull()
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{a}b")).toBeNull()
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{}a")).toBeNull()
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("a:{{b")?.[1]).eq("b")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{a:b")).toBeNull()
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{:a")).toBeNull()
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{a~b")?.[1]).eq("b")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{~a")?.[1]).eq("a")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{")?.[1]).eq("")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{{ ")?.[1]).eq("")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{%")?.[1]).eq("")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{% ")?.[1]).eq("")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{%a")?.[1]).eq("a")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{% if ")?.[1]).eq("")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{% if a")?.[1]).eq("a")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{% for item in ")?.[1]).eq("")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{% set x = ")?.[1]).eq("")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("message: condition {% if inputs. %}, expression  {{ ")?.[1]).eq("")
    })

    it("capture pebble var parent", () => {
        let nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec("{{a.b")
        expect(nestedFieldMatcher?.[1]).eq("a")
        expect(nestedFieldMatcher?.[2]).eq("b")

        nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec("a.b")
        expect(nestedFieldMatcher).toBeNull()

        nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec("{{a ~ b.c")
        expect(nestedFieldMatcher?.[1]).eq("b")
        expect(nestedFieldMatcher?.[2]).eq("c")

        nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec("{% inputs.")
        expect(nestedFieldMatcher?.[1]).eq("inputs")
        expect(nestedFieldMatcher?.[2]).eq("")

        nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec("{% inputs.cond")
        expect(nestedFieldMatcher?.[1]).eq("inputs")
        expect(nestedFieldMatcher?.[2]).eq("cond")

        nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec("{% if inputs.")
        expect(nestedFieldMatcher?.[1]).eq("inputs")
        expect(nestedFieldMatcher?.[2]).eq("")

        nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec("{% if inputs.cond")
        expect(nestedFieldMatcher?.[1]).eq("inputs")
        expect(nestedFieldMatcher?.[2]).eq("cond")

        nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec("message: condition {% if inputs.")
        expect(nestedFieldMatcher?.[1]).eq("inputs")
        expect(nestedFieldMatcher?.[2]).eq("")

        nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec("message: condition {% if inputs. %}, expression  {{ inputs.cond")
        expect(nestedFieldMatcher?.[1]).eq("inputs")
        expect(nestedFieldMatcher?.[2]).eq("cond")
    })

    it("capture pebble function", () => {
        let functionMatcher = new RegExp(RegexProvider.capturePebbleFunction + "$").exec("{{myFunc(") ?? []
        expect([...functionMatcher]).toEqual(["{{myFunc(", "myFunc", undefined, undefined])

        // Missing param value, no match
        functionMatcher = new RegExp(RegexProvider.capturePebbleFunction + "$").exec("{{myFunc(myK") ?? []
        expect([...functionMatcher]).toEqual(["{{myFunc(myK", "myFunc", undefined, "myK"])

        functionMatcher = new RegExp(RegexProvider.capturePebbleFunction + "$").exec("{{myFunc(my-param_1='value1'") ?? []
        expect([...functionMatcher]).toEqual(["{{myFunc(my-param_1='value1'", "myFunc", "my-param_1='value1'", undefined])

        functionMatcher = new RegExp(RegexProvider.capturePebbleFunction + "$").exec("{{myFunc(my-param_1=myVar,") ?? []
        expect([...functionMatcher]).toEqual(["{{myFunc(my-param_1=myVar,", "myFunc", "my-param_1=myVar,", undefined])

        functionMatcher = new RegExp(RegexProvider.capturePebbleFunction + "$").exec("{{myFunc(my-param_1='value1',") ?? []
        expect([...functionMatcher]).toEqual(["{{myFunc(my-param_1='value1',", "myFunc", "my-param_1='value1',", undefined])

        functionMatcher = new RegExp(RegexProvider.capturePebbleFunction + "$").exec("{{myFunc(my-param_1='value1' , my-param_2=\"value2\",") ?? []
        expect([...functionMatcher]).toEqual(["{{myFunc(my-param_1='value1' , my-param_2=\"value2\",", "myFunc", "my-param_1='value1' , my-param_2=\"value2\",", undefined])

        functionMatcher = new RegExp(RegexProvider.capturePebbleFunction + "$").exec("{{myFunc(my-param_1='value1', myK") ?? []
        expect([...functionMatcher]).toEqual(["{{myFunc(my-param_1='value1', myK", "myFunc", "my-param_1='value1', ", "myK"])

        functionMatcher = new RegExp(RegexProvider.capturePebbleFunction + "$").exec("{{myFunc(my-param_1='value1')}} {{mySecondFunc(second-func-param_1='secondFuncValue1', 'to") ?? []
        expect([...functionMatcher]).toEqual(["{{myFunc(my-param_1='value1')}} {{mySecondFunc(second-func-param_1='secondFuncValue1', 'to", "mySecondFunc", "second-func-param_1='secondFuncValue1', ", "'to"])
    })

    it.each([
        ["{{ json(", ""],
        ["{{ range(1, inp", "inp"],
        ["{{ upper(json(inp", "inp"],
    ])("captures a root variable inside parentheses in `%s`", (text, field) => {
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec(text)?.[1]).toBe(field)
    })

    it.each([
        ["{{ json(inputs.cust", "inputs", "cust"],
        ["{{ range(1, inputs.max", "inputs", "max"],
        ["{{ json(vars.a) ~ upper(vars.b", "vars", "b"],
    ])("captures a nested variable inside parentheses in `%s`", (text, parent, field) => {
        const match = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec(text)
        expect([match?.[1], match?.[2]]).toEqual([parent, field])
    })

    it.each([
        "json(inputs.a",
        "{{ inputs.a }} (inputs.b",
        "{{ json('inputs.a",
        "{{ json(\"a, inputs.b",
        "{{ json(inputs.a)",
    ])("captures no variable in `%s`", (text) => {
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec(text)).toBeNull()
        expect(new RegExp(RegexProvider.capturePebbleVarParent + "$").exec(text)).toBeNull()
    })

    it.each([
        ["{{ inputs.a ?? inp", "inp"],
        ["{{ inputs.a ? 1 : inp", "inp"],
        ["{{ 2 * inp", "inp"],
        ["{{ 2 % inp", "inp"],
        ["{{ 2 - inp", "inp"],
        ["{{- inp", "inp"],
        ["{{ [inp", "inp"],
        ["{{ outputs.a[inp", "inp"],
        ["{{ outputs.a[0] ~ outputs.b[inp", "inp"],
        ["{{ 'a' isIn inp", "inp"],
        ["{{ inputs.a contains inp", "inp"],
        ["{{ inputs.a equals inp", "inp"],
    ])("captures a root variable after an operator in `%s`", (text, field) => {
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec(text)?.[1]).toBe(field)
        const match = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec(`${text}.b`)
        expect([match?.[1], match?.[2]]).toEqual([field, "b"])
    })

    it.each([
        ["{{ inputs.my-fi", "inputs", "my-fi"],
        ["{{ inputs.check-in", "inputs", "check-in"],
        ["{{ outputs.my-task.val", "outputs.my-task", "val"],
        ["{{ outputs.each[0].val", "outputs.each[0]", "val"],
        ["{{ outputs.each[taskrun.value].val", "outputs.each[taskrun.value]", "val"],
    ])("keeps the whole path in `%s`", (text, parent, field) => {
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec(text)).toBeNull()
        const match = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec(text)
        expect([match?.[1], match?.[2]]).toEqual([parent, field])
    })

    it("does not catastrophically backtrack on operator chains, nested calls and long argument lists", () => {
        const operators = ["??", "?", ":", "*", "/", "%", "-", "isIn", "equals", "contains", "["]
        const args = Array.from({length: 40}, (_, i) => `x${i}`).join(", ")
        const expressions = [
            ...operators.flatMap((operator) => [
                `{{ ${Array(40).fill("x").join(` ${operator} `)} }} x`,
                `{{ ${`${operator} `.repeat(40)}}} x`,
                `{{ ${`${operator} `.repeat(40)}'open`,
            ]),
            `{{ ${"f(".repeat(40)}x${")".repeat(40)} }} x`,
            `{{ f(${args}) }} x`,
            `{{ f(${args}, 'open`,
            `{{ ${"(".repeat(40)} }} x`,
        ]
        const start = performance.now()
        for (const pattern of [RegexProvider.capturePebbleVarRoot, RegexProvider.capturePebbleVarParent, RegexProvider.capturePebbleFunction]) {
            for (const expression of expressions) {
                new RegExp(pattern + "$").exec(expression)
            }
        }
        expect(performance.now() - start).toBeLessThan(500)
    })

    it("does not catastrophically backtrack on long concatenation chains", () => {
        const chain = Array(30).fill("\"dfasdf\"").join(" ~ ")
        const patterns = [RegexProvider.capturePebbleVarRoot, RegexProvider.capturePebbleVarParent, RegexProvider.capturePebbleFunction]
        const start = performance.now()
        for (const pattern of patterns) {
            new RegExp(pattern + "$").exec(`{{ ${chain} ~ na`)
            new RegExp(pattern + "$").exec(`{{ ${chain} }}`)
            new RegExp(pattern + "$").exec(`{{ fn(x=${chain}, y`)
        }
        expect(performance.now() - start).toBeLessThan(500)

        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec(`{{ ${chain} ~ na`)?.[1]).eq("na")
        const nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec(`{{ ${chain} ~ inputs.foo`)
        expect(nestedFieldMatcher?.[1]).eq("inputs")
        expect(nestedFieldMatcher?.[2]).eq("foo")
    })

    it("does not catastrophically backtrack on operator and statement keyword chains", () => {
        const comparisons = Array.from({length: 30}, (_, i) => `x${i} == ${i}`)
        const expressions = [
            `{{ ${"=".repeat(40)} }} x`,
            `{{ ${"!=".repeat(20)} <> }} x`,
            `{% if ${comparisons.join(" or ")} %}y{% endif %} x`,
            `{% if ${comparisons.join(" and not ")} %}y{% endif %} x`,
        ]
        const patterns = [RegexProvider.capturePebbleVarRoot, RegexProvider.capturePebbleVarParent, RegexProvider.capturePebbleFunction]
        const start = performance.now()
        for (const pattern of patterns) {
            for (const expression of expressions) {
                new RegExp(pattern + "$").exec(expression)
            }
        }
        expect(performance.now() - start).toBeLessThan(500)

        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec(`{% if ${comparisons.join(" or ")} or na`)?.[1]).eq("na")
        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec("{% if android == organization and na")?.[1]).eq("na")
    })

    it("does not catastrophically backtrack on a chain of closed set statements", () => {
        const sets = Array.from({length: 20}, (_, i) => `      {%- set v${i} = ${i} -%}`).join("\n")
        const message = `message: |\n${sets}\n`
        const expressions = [
            `${message}      Sum is {{ v1 + v2 }}`,
            `${message}      Sum is {{ v1 + v2`,
            `${message}      plain text`,
        ]
        const patterns = [RegexProvider.capturePebbleVarRoot, RegexProvider.capturePebbleVarParent, RegexProvider.capturePebbleFunction]
        const start = performance.now()
        for (const pattern of patterns) {
            for (const expression of expressions) {
                new RegExp(pattern + "$").exec(expression)
            }
        }
        expect(performance.now() - start).toBeLessThan(500)

        expect(new RegExp(RegexProvider.capturePebbleVarRoot + "$").exec(`${message}      {{ v1 + na`)?.[1]).eq("na")
        const nestedFieldMatcher = new RegExp(RegexProvider.capturePebbleVarParent + "$").exec(`${message}      {{ inputs.foo`)
        expect(nestedFieldMatcher?.[1]).eq("inputs")
        expect(nestedFieldMatcher?.[2]).eq("foo")
    })

    it("capture string value", () => {
        let stringMatcher: RegExpExecArray | [] | null = new RegExp(RegexProvider.captureStringValue).exec("'a'") ?? []
        expect([...stringMatcher]).toEqual(["'a'", "a"])

        stringMatcher = new RegExp(RegexProvider.captureStringValue).exec("\"a\"") ?? []
        expect([...stringMatcher]).toEqual(["\"a\"", "a"])

        stringMatcher = new RegExp(RegexProvider.captureStringValue).exec("a")
        expect(stringMatcher).toBeNull()
    })

    it("multiline function, avoid crashing", () => {
        const complexMultilineFunctionButClosedPebbleExpression = `id: breaking-ui
namespace: io.kestra.blx
description: "Upload multiple files to s3 sequentially"


tasks:
  - id: placeholder
    type: io.kestra.plugin.core.log.Log
    message: |-
        {{
          "to_entries[] | select(.key | startswith(\\"" +
          inputs.selector +
          "\\")) | (.key + \\"->\\" + .value)"
        }}
`
        const regex = new RegExp(RegexProvider.capturePebbleFunction + "$")
        expect(regex.exec(complexMultilineFunctionButClosedPebbleExpression)).eq(null)

        const shouldMatchLastFunction = `id: breaking-ui
namespace: io.kestra.blx
description: "Upload multiple files to s3 sequentially"


tasks:
  - id: placeholder
    type: io.kestra.plugin.core.log.Log
    message: |-
        {{
          "to_entries[] | select(.key | startswith(\\"" +
          inputs.selector +
          "\\")) | (.key + \\"->\\" + .value)"
        }} {{myFunc(my-param_1='value1', my-param_2="value2", myK`
        expect([...(regex.exec(shouldMatchLastFunction) ?? [])]).toEqual([
            `{{
          "to_entries[] | select(.key | startswith(\\"" +
          inputs.selector +
          "\\")) | (.key + \\"->\\" + .value)"
        }} {{myFunc(my-param_1='value1', my-param_2="value2", myK`,
            "myFunc",
        "my-param_1='value1', my-param_2=\"value2\", ",
            "myK",
        ])
    })
})

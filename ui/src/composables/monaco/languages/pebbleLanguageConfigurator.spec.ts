import {describe, expect, it, vi} from "vitest"

globalThis.MonacoEnvironment = {
    getWorker: () => ({postMessage(){}, terminate(){}, addEventListener(){}, removeEventListener(){}}) as unknown as Worker,
}

import * as monaco from "monaco-editor/editor/editor.api.js"

vi.mock("@kestra-io/topology", () => ({flowYamlUtils: {parse: () => ({})}}))

import {PebbleAutoCompletion} from "../../../services/autoCompletionProvider"
import {
    registerPebbleAutocompletion,
    registerFunctionParametersAutoCompletion,
    registerNestedValueAutoCompletion,
    registerFilterAutoCompletion,
    endOfWordColumn,
} from "./pebbleLanguageConfigurator"

describe.each([
    ["pebble root variable", "{{ inputs",  10, registerPebbleAutocompletion,             {rootFieldAutoCompletion:   () => Promise.resolve(["inputs"]), functionsWithDefaults: () => Promise.resolve([])}],
    ["statement root variable", "{% inputs", 10, registerPebbleAutocompletion,           {rootFieldAutoCompletion:   () => Promise.resolve(["inputs"]), functionsWithDefaults: () => Promise.resolve([])}],
    ["empty statement block", "{% ", 4, registerPebbleAutocompletion,                    {rootFieldAutoCompletion:   () => Promise.resolve(["inputs"]), functionsWithDefaults: () => Promise.resolve([])}],
    ["function parameters",  "{{ secret(", 11, registerFunctionParametersAutoCompletion, {functionAutoCompletion:    () => Promise.resolve(["'value'"])}],
    ["nested value",         "{{ flow.",    9, registerNestedValueAutoCompletion,        {nestedFieldAutoCompletion: () => Promise.resolve(["id"])}],
    ["statement nested value", "{% inputs.", 11, registerNestedValueAutoCompletion,      {nestedFieldAutoCompletion: () => Promise.resolve(["cond"])}],
    ["statement if nested value", "{% if inputs.", 14, registerNestedValueAutoCompletion, {nestedFieldAutoCompletion: () => Promise.resolve(["cond"])}],
    ["filter",               "{{ x | up",  10, registerFilterAutoCompletion,             {filterAutoCompletion:      () => Promise.resolve(["upper"])}],
    ["statement filter",     "{% x | up",  10, registerFilterAutoCompletion,             {filterAutoCompletion:      () => Promise.resolve(["upper"])}],
])("%s autocompletion", (_label, text, column, register, ac) => {
    it("returns incomplete:true so Monaco re-invokes provider on every keystroke", async () => {
        const spy = vi.spyOn(monaco.languages, "registerCompletionItemProvider")
            .mockImplementation(() => ({dispose: () => {}}))
        const model = monaco.editor.createModel(text)
        try {
            register([], Object.assign(new PebbleAutoCompletion(), ac), ["yaml"])
            const provider = spy.mock.calls[0][1]
            const result = await provider.provideCompletionItems(
                model,
                new monaco.Position(1, column),
                {triggerKind: monaco.languages.CompletionTriggerKind.Invoke},
                new monaco.CancellationTokenSource().token,
            )
            expect(result?.incomplete).toBe(true)
        } finally {
            model.dispose()
            spy.mockRestore()
        }
    })
})

function rangeOf(item: monaco.languages.CompletionItem): monaco.IRange {
    return "startColumn" in item.range ? item.range : item.range.insert
}

async function functionParameterSuggestions(text: string, suggestions: string[]) {
    const spy = vi.spyOn(monaco.languages, "registerCompletionItemProvider")
        .mockImplementation(() => ({dispose: () => {}}))
    const model = monaco.editor.createModel(text)
    try {
        registerFunctionParametersAutoCompletion(
            [],
            Object.assign(new PebbleAutoCompletion(), {
                functionAutoCompletion: () => Promise.resolve(suggestions),
            }),
            ["yaml"],
        )
        const provider = spy.mock.calls[0][1]
        const result = await provider.provideCompletionItems(
            model,
            new monaco.Position(1, text.length + 1),
            {triggerKind: monaco.languages.CompletionTriggerKind.Invoke},
            new monaco.CancellationTokenSource().token,
        )
        return (result?.suggestions ?? []).map((item) => {
            const range = rangeOf(item)
            return {
                label: String(item.label),
                typed: model.getValueInRange(range),
                startColumn: range.startColumn,
                endColumn: range.endColumn,
                afterInsert: text.slice(0, range.startColumn - 1) + item.insertText + text.slice(range.endColumn - 1),
            }
        })
    } finally {
        model.dispose()
        spy.mockRestore()
    }
}

describe("function parameter autocomplete", () => {
    it.each([
        ["kv", "'my_kv'", "my_kv"],
        ["secret", "'MY_SECRET'", "MY_SECRET"],
        ["tasksWithState", "'SUCCESS'", "SUCCESS"],
    ])("suggests filterable %s values right after an opening quote", async (fnName, quoted, label) => {
        const text = `{{ ${fnName}('`
        const [suggestion] = await functionParameterSuggestions(text, [quoted])
        expect(suggestion).toBeDefined()
        expect(suggestion.label).toBe(label)
        expect(suggestion.typed).toBe("")
        expect(suggestion.startColumn).toBe(text.length + 1)
        expect(suggestion.endColumn).toBe(text.length + 1)
        expect(suggestion.afterInsert).toBe(`${text}${label}'`)
    })

    it("suggests filterable values right after an open parenthesis", async () => {
        const text = "{{ kv("
        const [suggestion] = await functionParameterSuggestions(text, ["'my_kv'"])
        expect(suggestion).toBeDefined()
        expect(suggestion.label).toBe("my_kv")
        expect(suggestion.typed).toBe("")
        expect(suggestion.startColumn).toBe(text.length + 1)
        expect(suggestion.endColumn).toBe(text.length + 1)
        expect(suggestion.afterInsert).toBe(`${text}'my_kv'`)
    })

    it("filters on the partial word after an opening quote", async () => {
        const text = "{{ kv('my"
        const [suggestion] = await functionParameterSuggestions(text, ["'my_kv'"])
        expect(suggestion).toBeDefined()
        expect(suggestion.typed).toBe("my")
        expect(suggestion.label.startsWith(suggestion.typed)).toBe(true)
        expect(suggestion.afterInsert).toBe("{{ kv('my_kv'")
    })

    it("keeps double quotes when completing a double-quoted argument", async () => {
        const text = "{{ kv(\""
        const [suggestion] = await functionParameterSuggestions(text, ["'my_kv'"])
        expect(suggestion).toBeDefined()
        expect(suggestion.typed).toBe("")
        expect(suggestion.afterInsert).toBe("{{ kv(\"my_kv\"")
    })
})

describe("endOfWordColumn", () => {
    it("returns the column at the end of the word under the cursor", () => {
        const model = monaco.editor.createModel("{{ inputs")
        try {
            expect(endOfWordColumn(new monaco.Position(1, 4), model)).toBe(10)
        } finally {
            model.dispose()
        }
    })

    it("a cursor mid-word still resolves to the word's end", () => {
        const model = monaco.editor.createModel("{{ inputs")
        try {
            expect(endOfWordColumn(new monaco.Position(1, 7), model)).toBe(10)
        } finally {
            model.dispose()
        }
    })

    it("a cursor on whitespace returns the cursor column itself", () => {
        const model = monaco.editor.createModel("foo bar")
        try {
            expect(endOfWordColumn(new monaco.Position(1, 4), model)).toBe(4)
        } finally {
            model.dispose()
        }
    })

    it("punctuation terminates the word", () => {
        const model = monaco.editor.createModel("{{ inputs}}")
        try {
            expect(endOfWordColumn(new monaco.Position(1, 4), model)).toBe(10)
        } finally {
            model.dispose()
        }
    })
})

describe.each([
    ["pebble root variable", "plain text", 11, registerPebbleAutocompletion],
    ["function parameters", "plain text", 11, registerFunctionParametersAutoCompletion],
    ["nested value", "plain text.", 12, registerNestedValueAutoCompletion],
    ["filter", "plain | up", 11, registerFilterAutoCompletion],
    ["filter without a pipe", "{{ plain", 9, registerFilterAutoCompletion],
])("%s autocompletion outside a pebble expression", (_label, text, column, register) => {
    it("returns an empty suggestion list rather than undefined", async () => {
        const spy = vi.spyOn(monaco.languages, "registerCompletionItemProvider")
            .mockImplementation(() => ({dispose: () => {}}))
        const model = monaco.editor.createModel(text)
        try {
            register([], new PebbleAutoCompletion(), ["yaml"])
            const provider = spy.mock.calls[0][1]
            const result = await provider.provideCompletionItems(
                model,
                new monaco.Position(1, column),
                {triggerKind: monaco.languages.CompletionTriggerKind.Invoke},
                new monaco.CancellationTokenSource().token,
            )
            expect(result).toEqual({suggestions: []})
        } finally {
            model.dispose()
            spy.mockRestore()
        }
    })
})

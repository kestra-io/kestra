import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {setActivePinia} from "pinia"

globalThis.MonacoEnvironment = {
    getWorker: () => ({postMessage(){}, terminate(){}, addEventListener(){}, removeEventListener(){}}) as unknown as Worker,
}

import * as monaco from "monaco-editor/editor/editor.api.js"
import type {YamlAutoCompletion} from "../../../services/autoCompletionProvider"
import {routedPinia} from "../../../../tests/unit/memoryRouter"
import {YamlLanguageConfigurator} from "./yamlLanguageConfigurator"

const CURSOR = "|"

async function accept(line: string, completion: string): Promise<string> {
    const register = vi.spyOn(monaco.languages, "registerCompletionItemProvider")
    const configurator = new YamlLanguageConfigurator({valueAutoCompletion: async () => [completion]} as unknown as YamlAutoCompletion)
    configurator.configureAutoCompletion((key: string) => key, undefined)
    const [, provider] = register.mock.calls[0]

    const lines = ["inputs:", "  - id: network", "    type: ASSET", line]
    const model = monaco.editor.createModel(lines.join("\n").replace(CURSOR, ""), "yaml")
    const result = await provider.provideCompletionItems(
        model,
        new monaco.Position(lines.length, line.indexOf(CURSOR) + 1),
        {triggerKind: monaco.languages.CompletionTriggerKind.Invoke},
        new monaco.CancellationTokenSource().token,
    )
    const [{range, insertText}] = result!.suggestions
    model.applyEdits([{range: range as monaco.IRange, text: insertText}])
    return model.getValue().split("\n").slice(lines.length - 1).join("\n")
}

describe("accepting a value completion that holds colons", () => {
    beforeEach(() => {
        setActivePinia(routedPinia())
    })

    afterEach(() => {
        vi.restoreAllMocks()
        monaco.editor.getModels().forEach(model => model.dispose())
    })

    it.each([
        "    assetType:|",
        "    assetType: |",
        "    assetType: AW|",
        "    assetType: AWS:|",
        "    assetType: AWS::|",
        "    assetType: AWS::E|",
        "    assetType: AWS::E|C2::Subnet",
    ])("replaces the whole value of `%s`", async (line) => {
        expect(await accept(line, "AWS::EC2::VPC")).toBe("    assetType: AWS::EC2::VPC")
    })

    it("stays inside the quotes of a quoted value", async () => {
        expect(await accept("    assetType: \"AWS::E|\"", "AWS::EC2::VPC")).toBe("    assetType: \"AWS::EC2::VPC\"")
    })
})

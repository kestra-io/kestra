import * as monaco from "monaco-editor/editor/editor.api"
import {languages} from "monaco-editor/editor/editor.api"
import AbstractLanguageConfigurator from "./abstractLanguageConfigurator"
import {QUOTE, PebbleAutoCompletion} from "../../../services/autoCompletionProvider"
import RegexProvider from "../../../utils/regex"
import {withIndentedBlockScalarContent} from "./yamlBlockScalarTokenizer"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"

import {useI18n} from "vue-i18n"
import {ComputedRef} from "vue"

import type {IPosition, IDisposable} from "monaco-editor/editor/editor.api"
import IModel = monaco.editor.IModel;
import CompletionItem = languages.CompletionItem;

function propertySuggestion (value: string, position: {
            lineNumber: number,
            startColumn: number,
            endColumn: number
}, kind?: monaco.languages.CompletionItemKind, options?: {deprecated?: boolean; detail?: string}): CompletionItem {
    let label = value.split("(")[0]
    if (label.startsWith(QUOTE) && label.endsWith(QUOTE)) {
        label = label.substring(1, label.length - 1)
    }

    return ({
        kind: kind ?? (value.includes("(") ? monaco.languages.CompletionItemKind.Function : monaco.languages.CompletionItemKind.Property),
        label: label,
        insertText: value,
        insertTextRules: value.includes("${1:") ? monaco.languages.CompletionItemInsertTextRule.InsertAsSnippet : undefined,
        sortText: (options?.deprecated ? "z" : "") + (value.includes("(") ? "b" + value : "a" + value),
        tags: options?.deprecated ? [monaco.languages.CompletionItemTag.Deprecated] : undefined,
        detail: options?.detail,
        range: {
            startLineNumber: position.lineNumber,
            endLineNumber: position.lineNumber,
            startColumn: position.startColumn,
            endColumn: position.endColumn,
        },
    })
};

const QUOTES = ["\"", "'"]
const FUNCTION_ARGUMENT_SEPARATORS = [...QUOTES, "(", ")", ",", "="]
export function endOfWordColumn (position: IPosition, model: IModel): number{
    return position.column + (model.findNextMatch(
        RegexProvider.beforeSeparator(QUOTES),
        position,
        true,
        false,
        null,
        true,
    )?.matches?.[0]?.length ?? 0)
}

export const NO_SUGGESTIONS = {suggestions: []}
export function registerPebbleAutocompletion(
    autoCompletionProviders: IDisposable[],
    autoCompletion: PebbleAutoCompletion,
    langIds: string[],
) {
    // Pebble autocompletion
    autoCompletionProviders.push(monaco.languages.registerCompletionItemProvider(langIds, {
        triggerCharacters: ["{", "%"],
        async provideCompletionItems(model, position) {
            // Not a subfield access
            const rootPebbleVariableMatcher = model.findPreviousMatch(RegexProvider.capturePebbleVarRoot + "$", position, true, false, null, true)
            if (rootPebbleVariableMatcher === null || rootPebbleVariableMatcher.matches === null) {
                return NO_SUGGESTIONS
            }

            const startOfWordColumn = position.column - rootPebbleVariableMatcher.matches[1].length
            const fnDefs = await autoCompletion.functionsWithDefaults()
            const fnDefMap = new Map(fnDefs.map(fn => [fn.name, fn]))
            const suggestions = await autoCompletion.rootFieldAutoCompletion({source: model.getValue(), offset: model.getOffsetAt(position)})
            return {
                incomplete: true,
                suggestions: suggestions.map(s => {
                    const fnName = s.split("(")[0]
                    const fnDef = fnDefMap.get(fnName)
                    return propertySuggestion(
                        s,
                        {
                            lineNumber: position.lineNumber,
                            startColumn: startOfWordColumn,
                            endColumn: endOfWordColumn(position, model),
                        },
                        undefined,
                        fnDef?.deprecated ? {
                            deprecated: true,
                            detail: fnDef.replacement ? `Deprecated. Use '${fnDef.replacement}' instead.` : "Deprecated",
                        } : undefined,
                    )
                }),
            }
        },
    }))
}

export function registerFunctionParametersAutoCompletion(
    autoCompletionProviders: IDisposable[],
    autoCompletion: PebbleAutoCompletion,
    langIds: string[],
) {
    autoCompletionProviders.push(monaco.languages.registerCompletionItemProvider(langIds, {
        triggerCharacters: ["("],
        async provideCompletionItems(model, position) {
            const source = model.getValue()
            const parsed = YAML_UTILS.parse<Record<string, unknown>>(source, false)

            const functionMatcher = model.findPreviousMatch(RegexProvider.capturePebbleFunction + "$", position, true, false, null, true)
            if (functionMatcher === null || functionMatcher.matches === null) {
                return NO_SUGGESTIONS
            }

            const wordStartOffset = model.findPreviousMatch(
                RegexProvider.beforeSeparator(FUNCTION_ARGUMENT_SEPARATORS) + "$",
                position,
                true,
                false,
                null,
                true,
            )?.matches?.[0]?.length ?? 0
            const startOfWordColumn = position.column - wordStartOffset
            return {
                incomplete: true,
                suggestions: (await autoCompletion.functionAutoCompletion(
                        parsed,
                        functionMatcher.matches[1],
                        Object.fromEntries(functionMatcher.matches?.[2]?.split(/ *, */)?.map(arg => arg.split(/ *= */)) ?? []))
                ).map(s => {
                    const endColumn = endOfWordColumn(position, model)
                    const suggestion = propertySuggestion(s, {
                        lineNumber: position.lineNumber,
                        startColumn: startOfWordColumn,
                        endColumn: endColumn,
                    }, monaco.languages.CompletionItemKind.Value)

                    // If the inserted value is a string (surrounded by quotes), we remove them if there is already one
                    if (suggestion.insertText.startsWith(QUOTE) && suggestion.insertText.endsWith(QUOTE)) {
                        const lineContent = model.getLineContent(position.lineNumber)
                        const openingQuote = lineContent.charAt(startOfWordColumn - 2)
                        const hasOpeningQuote = QUOTES.includes(openingQuote)
                        const hasClosingQuote = QUOTES.includes(lineContent.charAt(endColumn - 1))
                        let insertText = suggestion.insertText.substring(
                            hasOpeningQuote ? 1 : 0,
                            suggestion.insertText.length - (hasClosingQuote ? 1 : 0),
                        )
                        if (hasOpeningQuote && !hasClosingQuote && openingQuote !== QUOTE) {
                            insertText = insertText.slice(0, -1) + openingQuote
                        }
                        suggestion.insertText = insertText
                    }

                    return suggestion
                }),
            }
        },
    }))
}

export function registerNestedValueAutoCompletion(
    autoCompletionProviders: IDisposable[],
    autoCompletion: PebbleAutoCompletion,
    langIds: string[],
    completionSource?: ComputedRef<string | undefined>,
) {
    autoCompletionProviders.push(monaco.languages.registerCompletionItemProvider(langIds, {
        triggerCharacters: ["."],
        async provideCompletionItems(model, position) {
            const source = model.getValue()
            const parsed = YAML_UTILS.parse<Record<string, unknown>>(completionSource?.value ?? source, false)

            const parentFieldMatcher = model.findPreviousMatch(RegexProvider.capturePebbleVarParent + "$", position, true, false, null, true)
            if (parentFieldMatcher === null || parentFieldMatcher.matches === null) {
                return NO_SUGGESTIONS
            }

            const startOfWordColumn = position.column - parentFieldMatcher.matches[2].length
            return {
                incomplete: true,
                suggestions: (await autoCompletion.nestedFieldAutoCompletion(source, parsed, parentFieldMatcher.matches[1], model.getOffsetAt(position)))
                    .map(s => propertySuggestion(s, {
                        lineNumber: position.lineNumber,
                        startColumn: startOfWordColumn,
                        endColumn: endOfWordColumn(position, model),
                    })),
            }
        },
    }))
}

export function registerFilterAutoCompletion(
    autoCompletionProviders: IDisposable[],
    autoCompletion: PebbleAutoCompletion,
    langIds: string[],
) {
    autoCompletionProviders.push(monaco.languages.registerCompletionItemProvider(langIds, {
        triggerCharacters: ["|"],
        async provideCompletionItems(model, position) {
            const lineContent = model.getLineContent(position.lineNumber)
            const textBeforeCursor = lineContent.substring(0, position.column - 1)

            const openBlocks = (textBeforeCursor.match(/\{\{|\{%/g) || []).length
            const closeBlocks = (textBeforeCursor.match(/\}\}|%\}/g) || []).length

            if (openBlocks <= closeBlocks) {
                return NO_SUGGESTIONS
            }

            const match = /\|\s*(\w*)$/.exec(textBeforeCursor)
            if (!match) {
                return NO_SUGGESTIONS
            }
            const startOfWordColumn = position.column - match[1].length
            const endColumn = position.column

            return {
                incomplete: true,
                suggestions: (await autoCompletion.filterAutoCompletion())
                    .map(s => propertySuggestion(s, {
                        lineNumber: position.lineNumber,
                        startColumn: startOfWordColumn,
                        endColumn: endColumn,
                    }, monaco.languages.CompletionItemKind.Function)),
            }
        },
    }))
}

const registeredLanguages = new Set<string>()

/** Monaco's public type omits the internal `loader` that lazy-loads built-in tokenizers. */
interface ILanguageExtensionPointWithLoader extends languages.ILanguageExtensionPoint {
    loader?: () => Promise<{ language: monaco.languages.IMonarchLanguage }>;
}

function registerPebbleLanguage(language: string) {
    if(registeredLanguages.has(language)) return
    registeredLanguages.add(language)

    const rootLanguage = language.slice(0, -7) // remove -pebble suffix

    monaco.languages.register({id: language})

    const customTokenizer: monaco.languages.IMonarchLanguage = {
        tokenizer: {
            root: [
                [/\{\{/, {token: "delimiter.bracket", next: "@pebbleInDoubleCurly"}],
                [/\{%/, {token: "delimiter.bracket", next: "@pebbleInPercent"}],
            ],
            pebbleInDoubleCurly: [
                [/-?\}\}/, {token: "delimiter.bracket", next: "@pop"}],
            ],
            pebbleInPercent: [
                [/-?%\}/, {token: "delimiter.bracket", next: "@pop"}],
            ],
        },
    }

    // Get the tokenizer from the root language
    const rootLanguageDefinition = monaco.languages.getLanguages().find(l => l.id === rootLanguage) as ILanguageExtensionPointWithLoader | undefined
    // Load the parent language to ensure its tokenizer is available
    if (rootLanguageDefinition?.loader) {
        rootLanguageDefinition.loader().then((loaded) => {
            const {language: rootLanguageDefsLoaded} = loaded
            if(rootLanguageDefsLoaded === undefined) return
            for (const key in rootLanguageDefsLoaded) {
                const value = rootLanguageDefsLoaded[key]
                if (key === "tokenizer") {
                    for (const category in value) {
                    const tokenDefs = value[category]
                        if (!Object.prototype.hasOwnProperty.call(customTokenizer.tokenizer, category)) {
                            customTokenizer.tokenizer[category] = []
                        }
                        if (Array.isArray(tokenDefs)) {
                            customTokenizer.tokenizer[category].push(...rootLanguageDefsLoaded.tokenizer[category], ...tokenDefs)
                        }
                    }
                } else if (Array.isArray(value)) {
                    if (!Object.prototype.hasOwnProperty.call(customTokenizer, key)) {
                        customTokenizer[key] = []
                    }

                    customTokenizer[key].push(...rootLanguageDefsLoaded[key], ...value)
                }
            }

            monaco.languages.setMonarchTokensProvider(language, withIndentedBlockScalarContent(rootLanguageDefsLoaded))
        })
    }
}

export class PebbleLanguageConfigurator extends AbstractLanguageConfigurator {
    private readonly pebbleAutoCompletion: PebbleAutoCompletion
    private readonly pebbleCompletionSource: ComputedRef<string | undefined>

    constructor(language: string, autoCompletion: PebbleAutoCompletion, completionSource: ComputedRef<string | undefined>) {
        if(!language.endsWith("-pebble")) {
            throw new Error("Pebble language must have a '-pebble' suffix")
        }
        super(language)
        this.pebbleAutoCompletion = autoCompletion
        this.pebbleCompletionSource = completionSource
    }

    configureAutoCompletion(_: ReturnType<typeof useI18n>["t"], ___: monaco.editor.ICodeEditor | undefined) {


        const autoCompletionProviders: IDisposable[] = []

        const autoCompletion = this.pebbleAutoCompletion
        const completionSource = this.pebbleCompletionSource

        // Register a new language
        registerPebbleLanguage(this.language)

        registerPebbleAutocompletion(autoCompletionProviders, autoCompletion, [this.language])

        registerFunctionParametersAutoCompletion(autoCompletionProviders, autoCompletion, [this.language])

        registerNestedValueAutoCompletion(autoCompletionProviders, autoCompletion, [this.language], completionSource)

        registerFilterAutoCompletion(autoCompletionProviders, autoCompletion, [this.language])

        return autoCompletionProviders
    }
}

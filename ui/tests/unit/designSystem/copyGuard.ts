import {readFileSync, readdirSync} from "node:fs"
import {join} from "node:path"
import {flattenStrings} from "../../../scripts/translations/translationRules.mjs"

export type CopyRule = "glossary" | "sentence-case" | "placeholder-ellipsis"

export interface CopyFinding {
    key: string
    value: string
    rule: CopyRule
    detail: string
}

export const MAX_LABEL_WORDS = 8

const ACRONYMS = [
    "AI", "API", "APIs", "CLI", "CPU", "CSV", "HTTP", "HTTPS", "IAM", "ID", "IDs", "JSON", "JWT", "KV", "LDAP", "MCP",
    "OAuth", "OIDC", "OK", "OSS", "RBAC", "SAML", "SCIM", "SLA", "SLAs", "SQL", "SSO", "UI", "URI", "URL", "URLs", "UTC",
    "UUID", "YAML",
]

const PROPER_NOUNS = new Set([
    ...ACRONYMS, "Base64", "Claude", "Codex", "Copilot", "Cursor", "Docker", "English", "Enterprise", "Git", "GitHub", "Kestra",
    "OpenAI", "Pebble", "Python", "Shift", "Slack", "Teams",
])

const PROPER_PHRASES = ["Claude Code", "Claude Desktop", "Enterprise Edition"]

const term = (spelling: string): RegExp => new RegExp(`(?<![\\w./~%$-])(?:${spelling})(?![\\w/-]|\\.\\w)`, "gi")

export const GLOSSARY: {use: string; avoid: RegExp}[] = [
    ...ACRONYMS.map((use) => ({use, avoid: term(use)})),
    {use: "Export to", avoid: term("export as")},
    {use: "timezone", avoid: term("time zones?")},
]

const MASK = " x "

const prose = (text: string): string =>
    text
        .replace(/<code>[\s\S]*?<\/code>/g, MASK)
        .replace(/<[^>]*>/g, MASK)
        .replace(/\{[^{}]*\}/g, MASK)
        .replace(/`[^`]*`/g, MASK)
        .replace(/"[^"]*"/g, MASK)

const pluralForms = (value: string): string[] => value.split(/\s\|\s/).map((form) => form.trim())

const words = (text: string): string[] => text.split(/[\s/()[\],:;&+]+/).filter((word) => /[A-Za-z]/.test(word))

const withoutEllipsis = (text: string): string => text.replace(/(\.\.\.|…)$/, "")

export const isLabel = (form: string): boolean => {
    const text = withoutEllipsis(form)
    return !/[.!?:]$/.test(text)
        && !/[.!?]\s+[A-Z]/.test(text)
        && !/<[a-z]/i.test(text)
        && !/(^|\s)(~\/|%[A-Z_]+%)/.test(text)
        && words(prose(text)).length <= MAX_LABEL_WORDS
}

const glossaryFindings = (value: string): string[] =>
    GLOSSARY.flatMap(({use, avoid}) =>
        [...prose(value).matchAll(avoid)].filter(([found]) => found !== use).map(([found]) => `"${found}" -> "${use}"`),
    )

const titleCasedWords = (value: string): string[] =>
    pluralForms(value)
        .filter(isLabel)
        .flatMap((form) => {
            const spelledByGlossary = GLOSSARY.reduce((rest, {avoid}) => rest.replace(avoid, MASK), prose(withoutEllipsis(form)))
            const text = PROPER_PHRASES.reduce((rest, phrase) => rest.replaceAll(phrase, MASK), spelledByGlossary)
            return words(text).slice(1).filter((word) => /^[A-Z][a-z]/.test(word) && !PROPER_NOUNS.has(word))
        })

const endsWithEllipsis = (value: string): boolean => /(\.\.\.|…)\s*$/.test(value)

const RULES: {rule: CopyRule; detail: (key: string, value: string, placeholderKeys: Set<string>) => string | undefined}[] = [
    {
        rule: "glossary",
        detail: (_key, value) => glossaryFindings(value).join(", ") || undefined,
    },
    {
        rule: "sentence-case",
        detail: (_key, value) => {
            const capitalised = titleCasedWords(value)
            return capitalised.length ? `lowercase ${capitalised.map((word) => `"${word}"`).join(", ")}` : undefined
        },
    },
    {
        rule: "placeholder-ellipsis",
        detail: (key, value, placeholderKeys) =>
            placeholderKeys.has(key) && endsWithEllipsis(value) ? "drop the trailing ellipsis from the placeholder" : undefined,
    },
]

const PLACEHOLDER_BINDING = /placeholder\s*[:=]\s*"?\s*\$?t\(\s*["']([^"']+)["']/g

const sourceFiles = (dir: string): string[] =>
    readdirSync(dir, {withFileTypes: true}).flatMap((entry) => {
        const full = join(dir, entry.name)
        if (entry.isDirectory()) return entry.name === "node_modules" ? [] : sourceFiles(full)
        return /\.(vue|ts|tsx)$/.test(entry.name) && !/\.(spec|test|stories)\.tsx?$/.test(entry.name) ? [full] : []
    })

export const findPlaceholderKeys = (dirs: string[], keys: string[]): Set<string> => {
    const bound = new Set(dirs.flatMap(sourceFiles).flatMap((file) => [...readFileSync(file, "utf8").matchAll(PLACEHOLDER_BINDING)].map(([, key]) => key)))
    return new Set(keys.filter((key) => bound.has(key) || /placeholder/i.test(key)))
}

export const findCopyProblems = (messages: Record<string, string>, placeholderKeys: Set<string>): CopyFinding[] =>
    Object.entries(messages).flatMap(([key, value]) =>
        RULES.flatMap(({rule, detail}) => {
            const problem = detail(key, value, placeholderKeys)
            return problem ? [{key, value, rule, detail: problem}] : []
        }),
    )

export const readMessages = (file: string): Record<string, string> => flattenStrings(JSON.parse(readFileSync(file, "utf8")).en)

export const formatFinding = ({key, value, rule, detail}: CopyFinding): string => `[${rule}] ${key} = ${JSON.stringify(value)}: ${detail}`

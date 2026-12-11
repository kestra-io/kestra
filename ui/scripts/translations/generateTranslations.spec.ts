import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync} from "node:fs"
import {tmpdir} from "node:os"
import {join} from "node:path"

import {generateTranslations, turkishRegisterProblems} from "./generateTranslations.ts"
import type {TranslationClient} from "./generateTranslations.ts"

const clientReturning = (text: string) =>
    ({models: {generateContent: async () => ({text})}}) as unknown as TranslationClient

const rejectingClient = () =>
    ({models: {generateContent: async () => { throw new Error("403 permission denied") }}}) as unknown as TranslationClient

describe("generateTranslations", () => {
    beforeEach(() => {
        vi.spyOn(console, "log").mockImplementation(() => {})
        vi.spyOn(console, "error").mockImplementation(() => {})
    })

    afterEach(() => {
        vi.restoreAllMocks()
        process.exitCode = undefined
    })

    it("writes a language file a tenant type's folder does not have yet", async () => {
        const dir = mkdtempSync(join(tmpdir(), "translations-"))
        writeFileSync(join(dir, "en.json"), JSON.stringify({en: {greeting: "Hello"}}))

        try {
            await generateTranslations({
                client: clientReturning("Bonjour"),
                translationsDir: dir,
                languages: [["fr", "French"]],
            })

            expect(readdirSync(dir).sort()).toEqual(["en.json", "fr.json"])
            expect(JSON.parse(readFileSync(join(dir, "fr.json"), "utf-8"))).toEqual({fr: {greeting: "Bonjour"}})
        } finally {
            rmSync(dir, {recursive: true, force: true})
        }
    })

    it("rerolls a Slavic translation until it has the plural forms the locale rule reads", async () => {
        const dir = mkdtempSync(join(tmpdir(), "translations-"))
        writeFileSync(join(dir, "en.json"), JSON.stringify({en: {online: "no workers online | worker online | workers online"}}))
        const replies = ["нет worker'ов онлайн | worker онлайн | worker'ы онлайн", "нет worker'ов онлайн | worker онлайн | worker'а онлайн | worker'ов онлайн"]
        const prompts: string[] = []
        const client = {
            models: {
                generateContent: async ({contents}: {contents: string}) => {
                    prompts.push(contents)
                    return {text: replies.shift()}
                },
            },
        } as unknown as TranslationClient

        try {
            await generateTranslations({client, translationsDir: dir, languages: [["ru", "Russian"]]})

            expect(prompts).toHaveLength(2)
            expect(prompts[0]).toContain("Output exactly four forms")
            expect(JSON.parse(readFileSync(join(dir, "ru.json"), "utf-8"))).toEqual({
                ru: {online: "нет worker'ов онлайн | worker онлайн | worker'а онлайн | worker'ов онлайн"},
            })
        } finally {
            rmSync(dir, {recursive: true, force: true})
        }
    })

    it("marks the run as failed and leaves the key unsettled when the client rejects every call", async () => {
        const dir = mkdtempSync(join(tmpdir(), "translations-"))
        writeFileSync(join(dir, "en.json"), JSON.stringify({en: {greeting: "Hello"}}))
        const fingerprintsFile = join(dir, "fingerprints.json")

        try {
            await generateTranslations({
                client: rejectingClient(),
                translationsDir: dir,
                fingerprintsFile,
                languages: [["fr", "French"]],
            })

            expect(process.exitCode).toBe(1)
            expect(JSON.parse(readFileSync(fingerprintsFile, "utf-8"))).not.toHaveProperty("greeting")
        } finally {
            rmSync(dir, {recursive: true, force: true})
        }
    })

    it("accepts the English text for a nested key the checker allows to stay in English", async () => {
        const dir = mkdtempSync(join(tmpdir(), "translations-"))
        writeFileSync(join(dir, "en.json"), JSON.stringify({en: {pluginPage: {view: {plugin: "Plugin"}}}}))
        const fingerprintsFile = join(dir, "fingerprints.json")

        try {
            await generateTranslations({
                client: clientReturning("Plugin"),
                translationsDir: dir,
                fingerprintsFile,
                languages: [["ja", "Japanese"]],
            })

            expect(process.exitCode).toBeUndefined()
            expect(JSON.parse(readFileSync(fingerprintsFile, "utf-8"))).toHaveProperty(["pluginPage|view|plugin"])
        } finally {
            rmSync(dir, {recursive: true, force: true})
        }
    })

    it("tells the model its English copy was rejected before rerolling a non-Latin translation", async () => {
        const dir = mkdtempSync(join(tmpdir(), "translations-"))
        writeFileSync(join(dir, "en.json"), JSON.stringify({en: {origin: "Origin"}}))
        const prompts: string[] = []
        const client = {
            models: {
                generateContent: async ({contents}: {contents: string}) => {
                    prompts.push(contents)
                    return {text: contents.includes("returned the English text unchanged") ? "起動元" : "Origin"}
                },
            },
        } as unknown as TranslationClient

        try {
            await generateTranslations({client, translationsDir: dir, languages: [["ja", "Japanese"]]})

            expect(prompts).toHaveLength(2)
            expect(JSON.parse(readFileSync(join(dir, "ja.json"), "utf-8"))).toEqual({ja: {origin: "起動元"}})
        } finally {
            rmSync(dir, {recursive: true, force: true})
        }
    })

    it("drops a rejection hint once a later attempt fails for another reason", async () => {
        const dir = mkdtempSync(join(tmpdir(), "translations-"))
        writeFileSync(join(dir, "en.json"), JSON.stringify({en: {origin: "Origin of {id}"}}))
        const replies = ["Origin of {id}", "{id} の起動元 {extra}", "{id} の起動元"]
        const prompts: string[] = []
        const client = {
            models: {
                generateContent: async ({contents}: {contents: string}) => {
                    prompts.push(contents)
                    return {text: replies.shift()}
                },
            },
        } as unknown as TranslationClient

        try {
            await generateTranslations({client, translationsDir: dir, languages: [["ja", "Japanese"]]})

            expect(prompts).toHaveLength(3)
            expect(prompts[1]).toContain("returned the English text unchanged")
            expect(prompts[2]).not.toContain("returned the English text unchanged")
        } finally {
            rmSync(dir, {recursive: true, force: true})
        }
    })

    it("leaves the exit code alone when every key was translated", async () => {
        const dir = mkdtempSync(join(tmpdir(), "translations-"))
        writeFileSync(join(dir, "en.json"), JSON.stringify({en: {greeting: "Hello"}}))

        try {
            await generateTranslations({
                client: clientReturning("Bonjour"),
                translationsDir: dir,
                languages: [["fr", "French"]],
            })

            expect(process.exitCode).toBeUndefined()
        } finally {
            rmSync(dir, {recursive: true, force: true})
        }
    })
})

describe("turkishRegisterProblems", () => {
    it.each([
        ["Bir namespace seçin", "Select a namespace"],
        ["Kimlik bilgileriniz güncellendi.", "Your credentials have been updated."],
        ["Task çıktılarını göster", "Show task outputs"],
        ["UYARI: bu işlem geri alınamaz", "WARNING: this cannot be undone"],
        ["{name}'i kopyala", "Copy {name}"],
        ["Çalıştırma Ayrıntıları", "Execution Details"],
        ["Lütfen tekrar dene", "Please try again"],
        ["ML işlem hatları", "ML pipelines"],
        ["Kod Düzenleyici Yok", "No Code Editor"],
        ["Şifreyi göster", "Show password"],
        ["Flow'ları zamanlamana olanak tanır", "Lets you schedule flows"],
    ])("flags %s", (translated, english) => {
        expect(turkishRegisterProblems(translated, english)).not.toHaveLength(0)
    })

    it.each([
        ["Namespace seç", "Select a namespace"],
        ["Kimlik bilgilerin güncellendi.", "Your credentials have been updated."],
        ["Bu dosya {size} boyutunda.", "This file is {size}."],
        ["Task Output'larını göster", "Show task outputs"],
        ["Yeni bir uyarı oluştur", "Create a new alert"],
        ["{name} öğesini kopyala", "Copy {name}"],
        ["Dashboard günlük özeti", "Daily dashboard summary"],
        ["Çalıştırma ayrıntıları", "Execution Details"],
        ["Yeni Flow oluştur", "Create new flow"],
        ["Daha az Label göster", "Show fewer labels"],
        ["Kestra Enterprise Edition ile kullan", "Use with Kestra Enterprise Edition"],
        ["Son sürümün ayrıntıları için Revizyonlar sekmesine bak.", "See the Revisions tab for details of the latest version."],
        ["ML pipeline'ları", "ML pipelines"],
        ["Şifreleme anahtarı", "Encryption key"],
    ])("accepts %s", (translated, english) => {
        expect(turkishRegisterProblems(translated, english)).toHaveLength(0)
    })
})

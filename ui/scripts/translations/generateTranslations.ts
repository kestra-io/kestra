/**
 * Shared translation generator: fills the non-English UI translations from an English reference,
 * using Gemini.
 *
 * Shared by OSS (`kestra/ui`) and EE (`kestra-ee/ui-ee`) — each caller passes the directory that
 * holds its own language JSON files, which is what repoints the generator at EE. This mirrors how
 * `./compareTranslations.ts` is shared with `ui-ee/scripts/translations/check.ts`.
 *
 * Two sources can be translated:
 *   1. A directory of per-language JSON files (`en.json` -> `de.json`, `fr.json`, ...) via
 *      {@link generateTranslations}. Both repos use this.
 *   2. The design-system `*.locale.ts` files, each of which holds every language in a single
 *      `export default {en: {...}, de: {...}, ...}`, via {@link translateLocaleFiles}. OSS only.
 *
 * The Gemini client is injected rather than constructed here, so `@google/genai` resolves from the
 * *calling* repo's `node_modules`. Without that, running this from EE would need OSS's dependencies
 * installed as well, just to reach a module that lives in the OSS checkout.
 *
 * This module has no side effects beyond sizing the shared request gate: it never chdirs, never
 * reads `process.argv` and never writes a file unless a caller asks it to.
 */
import {existsSync, readFileSync} from "node:fs"
import {dirname, relative, resolve} from "node:path"
import {writeIfChanged} from "./files.ts"
import {parseLocaleModule} from "./localeFiles.mjs"
import {
    type Fingerprints,
    fingerprintOf,
    KEY_SEPARATOR,
    readFingerprints,
    writeFingerprints,
} from "./fingerprints.ts"
import {placeholderProblems, untranslatedKeys} from "./translationRules.mjs"
import {LANGUAGES} from "../../src/translations/languages.ts"

/**
 * The slice of `@google/genai`'s `GoogleGenAI` this generator actually uses.
 *
 * Typed structurally so the shared module carries no dependency on the SDK — see the note on
 * injection above.
 */
export interface TranslationClient {
    models: {
        generateContent(request: {
            model: string;
            contents: string;
            config?: {
                systemInstruction?: string;
                temperature?: number;
                thinkingConfig?: {thinkingBudget: number};
            };
        }): Promise<{text?: string}>;
    };
}

type NestedValue = string | NestedValue[] | NestedDict;
type NestedDict = {[key: string]: NestedValue};
type FlatDict = {[key: string]: string};

const LANGUAGE_BY_CODE: {[code: string]: string} = Object.fromEntries(LANGUAGES)

const MODEL = "gemini-3.8-flash"


// How many translation requests may be in flight at once, across every language and every file.
// Translating one key at a time made a full backlog take far longer than the workflow's job
// timeout, so the run was cancelled before committing anything and the backlog only ever grew.
// Raise it for a faster local run; lower it if the provider starts rate-limiting.
const CONCURRENCY = Math.max(1, Number(process.env.TRANSLATION_CONCURRENCY ?? 10))

/**
 * Returns a gate that admits at most `limit` concurrent tasks and queues the rest.
 *
 * The gate wraps the single point of network I/O rather than each loop, so callers are free to
 * schedule as many translations as they like — by language, by key, by locale file — while the
 * number of simultaneous requests stays bounded by one shared budget.
 */
function createGate(limit: number): <T>(task: () => Promise<T>) => Promise<T> {
    let active = 0
    const waiting: (() => void)[] = []

    return async function run<T>(task: () => Promise<T>): Promise<T> {
        if (active >= limit) {
            await new Promise<void>((admit) => waiting.push(admit))
        }
        active++
        try {
            return await task()
        } finally {
            active--
            waiting.shift()?.()
        }
    }
}

// Module-level so both phases of an OSS run draw from one budget rather than one each.
const withRequestSlot = createGate(CONCURRENCY)

// How many times a translation that came back with the wrong placeholders is asked for again
// before the key is given up on. The model is sampled at a non-zero temperature, so a reroll
// usually fixes it; without this the bad string was simply written to the language file, and the
// PR gate then rejected a file the generator itself had produced.
const PLACEHOLDER_RETRIES = 3

// Locales whose `pluralRules` entry in `ui/src/translations/i18n.ts` reads [one, few, many], and
// [zero, one, few, many] for a source that has a zero form. The general prompt line alone was not
// enough: asked for a zero-first source, the model answered with three forms for 9 of 10 keys,
// which those rules then render as the zero text for a count of 1.
const SLAVIC_PLURAL_LOCALES = new Set(["pl", "ru"])

/** vue-i18n separates plural forms with `|`; a literal pipe is escaped as `{'|'}`. */
const pluralFormCount = (message: string) => message.replace(/\{'[^']*'\}/g, "").split("|").length

/**
 * How many plural forms a translation into `languageCode` must have, or `undefined` when any count
 * is fine. English writes one | other, or zero | one | other; the Slavic rules need one more form.
 */
function expectedPluralForms(languageCode: string, english: string): number | undefined {
    if (!SLAVIC_PLURAL_LOCALES.has(languageCode)) return undefined

    const forms = pluralFormCount(english)
    if (forms === 2) return 3
    if (forms === 3) return 4
    return undefined
}

/** A key-specific line for the prompt, because the general Plural Forms rule is easy to miss. */
function pluralFormsInstruction(expected: number | undefined): string {
    if (expected === 3) return "The text has two plural forms separated by `|` (one | other). Output exactly three forms separated by ` | `: one, few, many."
    if (expected === 4) return "The text has three plural forms separated by `|`, and the first is the zero case (zero | one | other). Output exactly four forms separated by ` | `: zero, one, few, many."
    return ""
}

const turkishWord = (alternatives: string, flags = "iu") => new RegExp(`(?<![\\p{L}'{])(?:${alternatives})(?![\\p{L}}])`, flags)

const TURKISH_POLITE_IMPERATIVE = turkishWord("yazın|seçin|deneyin|girin|edin|tıklayın|ekleyin|oluşturun|silin|kullanın|düzenleyin|bakın|olun|doğrulayın|başlatın|durdurun|belirtin|yapın|verin|alın|kaydedin|bırakın|bekleyin|açın|kapatın|gönderin|değiştirin|güncelleyin|tartışın|inceleyin|paylaşın|ulaşın|\\p{L}+(?:iniz|ınız|unuz|ünüz)\\p{L}{0,3}|siz|sizin|sizi|size")
const TURKISH_TRANSLATED_STATE_LABEL = turkishWord("UYARI|BAŞARISIZ|BAŞARILI|ÇALIŞIYOR|DURAKLATILDI|SONLANDIRILDI", "u")
const TURKISH_PLACEHOLDER_SUFFIX = /\}'\p{L}/u
const TURKISH_TRANSLATED_RESERVED_TERMS: ReadonlyArray<readonly [RegExp, RegExp, string]> = [
    [/\p{L}*(?:iş akışı|tetikleyici|ad alanı|kiracı|girdi|çıktı|etiket|eklenti)\p{L}*/iu, /\b(?:flow|trigger|namespace|tenant|input|output|label|plugin)s?\b/i, "a reserved term was translated"],
]

/**
 * Dictionary translations of engineering terms, and translationese, that read as machine output to
 * a Turkish engineer. Each entry is the Turkish wording, the English source it is wrong for, and the
 * instruction for the next attempt.
 */
const TURKISH_LITERAL_TERMS: ReadonlyArray<readonly [RegExp, RegExp, string]> = [
    [/lütfen/iu, /./, "Drop \"Lütfen\"; Turkish UI text does not translate \"Please\"."],
    [/olanak (?:tan|sağla)/iu, /./, "Rephrase without \"olanak tanır\" / \"olanak sağlar\": \"X lets you do Y\" is \"X ile Y yapabilirsin\"."],
    [/işlem hat/iu, /pipeline/i, "Keep \"pipeline\" in English (\"pipeline'ları\"), never \"işlem hattı\"."],
    [/sabit kod/iu, /hard-?cod/i, "\"Hardcoded\" is \"koda gömülü\", never \"sabit kodlanmış\"."],
    [/düzenleyici/iu, /editor/i, "\"Editor\" is \"editör\", never \"düzenleyici\"."],
    [/(?:hazırlık|üretim) ortam/iu, /staging|production/i, "Keep \"staging\" and \"production\" in English (\"production ortamı\")."],
    [/(?<!\p{L})şifre(?!le)/iu, /password/i, "\"Password\" is \"parola\", never \"şifre\"."],
    [/(?<!\p{L})(?:belgeler|dokümanlar)/iu, /\bdocs\b|documentation/i, "\"Docs\" and \"documentation\" are \"dokümantasyon\"."],
    [/normal ifade/iu, /reg(?:ex|ular expression)/i, "\"Regular expression\" is \"düzenli ifade\"."],
    [/öldür/iu, /kill/i, "Translate kill as \"sonlandır\", never \"öldür\"."],
]

const TURKISH_WORD_AFTER_A_WORD = /(?<=[\p{L}\p{N}}>,;'’"”)] )\p{Lu}\p{Ll}+(?![\p{L}'’])/gu
const TURKISH_CAPITALISED_WORDS = new Set(["Flow", "Subflow", "Task", "Run", "Trigger", "Namespace", "Tenant", "Worker", "Group", "Queue", "Backfill", "Blueprint", "Input", "Output", "Label", "Log", "Artifact", "Asset", "Plugin", "Secret", "Manager", "Service", "Account", "Playground", "Payload", "Replay", "Dashboard", "App", "Kill", "Switch", "Cron", "Store", "Kestra", "Türkçe", "İngilizce"])
const TURKISH_SENTENCE_PUNCTUATION = /[.!?:;,…]/u

/**
 * Words written in Title Case that Turkish sentence case would lowercase. Only a label is checked,
 * because a sentence may quote the name of a tab or a button: a capitalised word in the middle of
 * the label that is not a reserved term, that the English source does not contain (so it is not a
 * product name carried over), and that takes no apostrophe ending.
 */
function turkishTitleCaseWords(translated: string, english: string): string[] {
    if (TURKISH_SENTENCE_PUNCTUATION.test(translated)) {
        return []
    }
    const englishWords = new Set(english.toLowerCase().match(/\p{L}+/gu) ?? [])
    const prose = translated.replace(/<[^>]*>|\{[^}]*\}|`[^`]*`/g, " ¦ ")
    return (prose.match(TURKISH_WORD_AFTER_A_WORD) ?? [])
        .filter(word => !TURKISH_CAPITALISED_WORDS.has(word) && !englishWords.has(word.toLowerCase()))
}

/**
 * Violations of the Turkish rules in the prompt that the model keeps committing despite them, each
 * worded as the instruction for the next attempt. The prompt alone was not enough: a first run
 * produced about two hundred polite "-in" / "-iniz" forms and translated reserved terms, and a
 * second run with the same prompt reproduced them, because a low temperature gives the same answer
 * again unless the attempt is told what was wrong with the last one.
 */
export function turkishRegisterProblems(translated: string, english: string): string[] {
    const problems: string[] = []
    if (TURKISH_POLITE_IMPERATIVE.test(translated)) {
        problems.push("It addresses the reader formally. Use the informal \"sen\" form: the bare imperative (\"seç\", \"dene\", \"kullan\", never \"seçin\", \"deneyin\", \"kullanın\") and second person singular possessives (\"Flow'un\", \"kimlik bilgilerin\", never \"Flow'unuz\", \"kimlik bilgileriniz\").")
    }
    if (TURKISH_TRANSLATED_STATE_LABEL.test(translated)) {
        problems.push("It translates an ALL-CAPS state label. Keep WARNING, FAILED, SUCCESS, PAUSED, RUNNING and KILLED in English.")
    }
    if (TURKISH_PLACEHOLDER_SUFFIX.test(translated)) {
        problems.push("It attaches an ending directly to a placeholder. Put a noun after the placeholder instead (\"{name} öğesini kopyala\").")
    }
    for (const [turkish, englishTerm, message] of TURKISH_TRANSLATED_RESERVED_TERMS) {
        if (turkish.test(translated) && englishTerm.test(english)) {
            problems.push(`${message}. Flow, Trigger, Namespace, Tenant, Input, Output, Label and Plugin stay English with an apostrophe suffix ("Input'ları", "Output'lar", "Flow'u"), never "iş akışı", "tetikleyici", "ad alanı", "kiracı", "girdi", "çıktı", "etiket" or "eklenti".`)
        }
    }
    for (const [turkish, englishTerm, instruction] of TURKISH_LITERAL_TERMS) {
        if (turkish.test(translated) && englishTerm.test(english)) {
            problems.push(instruction)
        }
    }
    const titleCaseWords = turkishTitleCaseWords(translated, english)
    if (titleCaseWords.length > 0) {
        problems.push(`It uses Title Case. Turkish labels use sentence case: lowercase ${titleCaseWords.map(word => `"${word}"`).join(", ")}, and keep a capital only on the first word, reserved terms, acronyms and product names.`)
    }
    return problems
}

/**
 * Translates one string, or returns `undefined` if the call failed.
 *
 * The failure is reported rather than papered over with the English text, so the caller can leave
 * that key's fingerprint alone — recording it would claim a translation exists and suppress every
 * future retry.
 */
async function requestTranslation(client: TranslationClient, text: string, targetLanguage: string, extraInstruction = ""): Promise<string | undefined> {
    const prompt = `Translate the text provided after "----------" into ${targetLanguage} for use in Kestra’s orchestration UI. Follow these guidelines:
        - Output Only the Translation: Provide only the translated text, with no additional commentary or explanation.
        - Maintain Technical Accuracy: Use correct translations for technical terms (avoid literal translations that change the meaning).
        - Reserved English Terms (Do Not Translate): Keep the following terms in English (adjusting capitalization or plural forms as needed): kv store, namespace, tenant, flow, subflow, task, log, blueprint, id, trigger, label, key, value, input, output, port, worker, backfill, healthcheck, artifact, min, max. For example, in German, "log" must remain "Log" in phrases: translate "Log level" as "Log-Ebene" (not "Protokoll-Ebene"), and "Task logs" stays "Task Logs" (not "Aufgabenprotokolle"). Keep the English spelling of these terms, but follow the capitalization rules of the target language rather than copying the source casing. German capitalizes every noun, so it is "Die beiden Flows", "Tasks hinzufügen" and "neben dem Flow", never "die beiden flows", "tasks hinzufügen" or "neben dem flow". In German, "tenant" must stay "Tenant" (never "Mandant" or "Mieter"). "Artifact" is a Kestra entity like "Task": keep it in English in titles and plural forms too ("Artifacts", "{count} Artifacts"), never "Артефакты", "Artefakty", "आर्टिफैक्ट्स" or "아티팩트".
        - A Capital at the Start of the String Is Not a Name: a common noun is capitalised only because the string starts with it, so "Credential <code>{name}</code> could not be deleted." and "Connection test failed" are ordinary prose. Translate the noun the way you would in the middle of a sentence ("la credencial", "die Anmeldedaten", "認証情報"). Only the reserved terms above and the acronyms and product names below stay in English, wherever they appear.
        - Acronyms, Formats and Product Names (Do Not Translate): Keep initialisms and format names exactly as written, in their original case, and never transliterate them into the target script: JSON, JSONL, YAML, YML, CSV, SQL, API, URL, URI, HTTP, HTTPS, UUID, UTC, ISO, RFC, CPU, TTL, JWT, OAuth, OIDC, SAML, SCIM, LDAP, SSO, IAM, RBAC, SLA, MCP, CLI, UI, AI. The same goes for product and vendor names such as Kestra, GitHub, GitLab, Slack, Docker, Kubernetes, Terraform, Python, Java, Claude, Codex and Gemini. Only the surrounding words are translated: "Raw JSON" becomes "Rohes JSON" in German and "Необработанный JSON" in Russian, never "Rohes JavaScript-Objektnotation" and never "Необработанный ДЖЕЙСОН".
        - UI Terminology Consistency: Ensure the translation sounds natural for a software interface. Avoid overly formal or word-for-word translations that feel unnatural in a UI. Use terminology that users expect in the target language, and pick the reading that fits a UI rather than the first dictionary sense: "Expand" is a UI control (German "Ausklappen", not "Erweitern"), "Creation" is "Erstellung" (not "Schöpfung"), "State" is not "Staat", "Execution" is not "Hinrichtung", "Duplicate" as a noun is not the verb "Duplizieren", and "Open" as a status is not the verb "Öffnen". Apply the same care in other languages to avoid false friends or misleading terms.
        - German Form of Address: German UI text addresses the reader informally, with "du" / "dein" / "dich". Never use "Sie", "Ihr" or "Ihnen". Where the English string is a bare action label (a button, a menu entry, a select placeholder), use the infinitive rather than an imperative: "Save" becomes "Speichern", "Select a namespace" becomes "Namespace auswählen". Where the English string is a sentence addressed to the reader, use the du-imperative: "Adjust your filters, or give it another go!" becomes "Passe deine Filter an oder versuch es noch einmal!".
        - German Glossary: Kestra's own entity nouns stay in English, capitalized as German nouns. Execution (never "Ausführung" for the entity), Status (never "Zustand"), Concurrency (never "Nebenläufigkeit"), Quota (never "Kontingent"), Replay (never "Wiederholung"), Playground (never "Spielplatz" or "Spielwiese"), Payload (never "Nutzlast"), Header (never "Kopfzeile"), Secret (never "Geheimnis"), Task (never "Aufgabe"), Case (never "Fall"), Asset (never "Vermögenswert" or "Ressource"), Credential (never "Anmeldeinformation" or "Berechtigung"), Policy (never "Richtlinie"), Service Account (never "Dienstkonto" or "Servicekonto"), Worker Group and Worker Queue (never "Arbeitsgruppe" or "Warteschlange"), Storage (never "Speicher"), Provisioning (never "Bereitstellung"), Button (never "Schaltfläche"), Tab (never "Registerkarte"), Theme (never "Modus"), Timeline (never "Zeitachse" or "Zeitleiste"), Board (never "Dashboard"), Fixtures (never "Einrichtungen"). "Promote" is "promoten" and "promotion" is "Promotion" (never "bewerben", "befördern" or "hochstufen"). "Impersonate" is "Identität übernehmen" (never "impersonieren" or "imitieren"). "Provisioning" is "Provisionierung", which is the one place a German word is preferred over the English one. Compounds take a hyphen: Task-Logs, Flow-Editor, Execution-Dauer, Namespace-Dateien, Log-Level.
          - German never says "Kennung" for an identifier: always "ID" (Trigger-ID, Task-ID, Task-Run-ID, Worker-ID, Namespace-ID).
          - German never says "Unter-Namespaces": always "untergeordnete Namespaces", and "übergeordnete Namespaces" for parents.
          - German writes the KV Store's pairs as "KV-Paare", never "Key-Value-Paare". The literal label syntax stays "Key:Value".
          - German keeps "kill" and "stop" apart, because "beenden" and "stoppen" are near-synonyms and collapsing them produces nonsense like "Du musst die Execution beenden, um sie zu stoppen." Translate the kill action as "killen" / "gekillt" ("Execution killen", "Nur aktuelle Execution killen"), and reserve "stoppen" for stop and "beenden" for finishing something like a tour or a maintenance window.
        - German Imperatives Take -e: write the full imperative of weak verbs, which is the written-language form: "Stelle sicher", "Versuche es erneut", "Passe deine Filter an", "Ziehe die Griffe", "Prüfe", "Füge hinzu". Never the clipped spoken form "Stell", "Versuch", "Mach", "Zieh". Strong verbs keep their vowel-change imperative and take no -e: "Gib", "Sieh", "Nimm", "Lies".
        - German Prefers a Participle to a Short Relative Clause: when the English is a short noun phrase with a passive relative clause, put the participle in front of the noun. "Executions triggered from Playground mode" is "Im Playground-Modus ausgelöste Executions", not "Executions, die im Playground-Modus ausgelöst wurden". Keep the relative clause when the modifier is long enough that fronting it would be hard to read.
        - German Grammar and Typography: keep German word order. A translated sentence must not open with a participle where German puts the verb last, so "Removed {type} {id} from context." is "{type} {id} aus dem Kontext entfernt.", never "Entfernt {type} {id} aus dem Kontext.". Distinguish "wann" (at what time) from "wenn" (if): "When the execution finished" is "Wann die Execution abgeschlossen wurde". Write abbreviations with a space ("z. B.", not "z.B."), and match the ellipsis character of the source string.
        - French Glossary: "Task" is the one reserved term French translates. It is "tâche" (feminine: "la tâche", "les tâches", "une tâche en échec"), never "task" or "tasks" left in English: "Run task" is "Exécuter la tâche", "Failed tasks" is "Tâches en échec". The compound "Task Run" and identifiers such as "taskRunId" stay as written.
        - Polish Form of Address: Polish UI text uses the informal second person singular ("czy chcesz…", "dostosuj", "twój"). Never use "Pan", "Pani" or "Państwo". Action labels stay in the imperative, which is standard Polish UI: "Zapisz", "Usuń", "Anuluj".
        - Polish Declension of Reserved Terms: Polish inflects nouns by case, so a reserved English term has to be declined, not left in the nominative. Add the ending directly where the stem allows it ("Taska", "Taskiem", "Tasków", "Triggera", "Workerów", "Assetów", "Artifactów", "Tenanta", "Inputy", "Blueprintów", "pluginu", "pluginów"), and use an apostrophe where the stem does not fit Polish inflection ("namespace'u", "namespace'ie", "namespace'ów"). "Flow" stays uninflected in the singular ("tego Flow", "w tym Flow") and takes a Polish plural ("Flowy", "Flowów"). "Worker Group" is feminine and uninflected in the singular ("tej Worker Group", "nowa Worker Group"), with the plural "Worker Groupy". Every other reserved term is masculine.
        - Polish Glossary, Terms That Stay English: Flow, Subflow, Task, Trigger, Worker, Namespace, Backfill, Blueprint, Input, Output, Asset, Artifact, Tenant, Dashboard, Replay, Playground, Payload, Plugin, App, Concurrency, Provisioning, Board, Fixtures, and the compounds Secret Manager, Worker Group, Worker Queue, Service Account, Task Run, Kill Switch. Never "przepływ" (Flow), "zadanie" (Task), "wyzwalacz" (Trigger), "przestrzeń nazw" (Namespace), "zasób" (Asset as the Kestra entity), "artefakt" (Artifact), "wtyczka" (Plugin), "współbieżność" (Concurrency), "plac zabaw" (Playground), "ładunek" (Payload), "pulpit nawigacyjny" (Dashboard), "bicie serca" (Heartbeat). Keep "Cron" as "Cron", never "Kron". "Impersonate" is "przejąć tożsamość", never "podszyć się". "Resolution" as an outcome is "rozwiązanie", never "rozdzielczość".
        - Polish Glossary, Terms That Are Translated: Polish declines its own nouns cleanly, so a term with a natural Polish equivalent is translated rather than left as a foreign stem to inflect, which is what produced "Executionów", "Case'ów" and "Credentiala". Execution is "egzekucja" (feminine: egzekucji, egzekucję, egzekucją, egzekucje, egzekucji), Secret is "sekret", Case is "sprawa", Credential is "poświadczenie", Policy is "polityka" (never "polisa", which is an insurance policy), Quota is "limit" (never "kwota", which is a sum of money), Revision is "wersja", Label is "etykieta", Storage is "pamięć masowa" (plain "pamięć" on its own reads as RAM), Timeline is "oś czasu", Button is "przycisk", Header is "nagłówek", Instance is "instancja", Metric is "metryka", Template is "szablon", Tab is "zakładka", Theme is "motyw", and a draft is a "szkic" (never "wersja robocza", which collides with Revision). The Switch task's "cases" property is a "przypadek", a different sense from the Cases feature.
        - Polish Animacy: Kestra's borrowed entity nouns are inanimate masculine, so the accusative is identical to the nominative. Write "Utwórz swój pierwszy Tenant", "Dodaj Task", "Wybierz Task", "podłącz nowy Worker" — never the colloquial animate accusative "Dodaj Taska", "Wybierz Tenanta", "podłącz nowego Workera". The genitive still ends in -a ("logi Taska", "role tego Tenanta", "slotów każdego Workera"), and negation still takes the genitive ("Nie można usunąć tego Taska").
        - Polish Policy Enforcement: what a Policy does on violation is an imperfective imperative, "Blokuj" and "Ostrzegaj". The counts of each are ordinary nouns: "{count} blokada | {count} blokady | {count} blokad", "{count} ostrzeżenie | {count} ostrzeżenia | {count} ostrzeżeń", and a finding is a "wykrycie". Never leave "Block" or "Warn" untranslated, never invent "Blocki", "Warnów" or "Findingi", and never use "blok" for the enforcement action, which collides with a no-code block.
        - Polish Capitalization: a reserved English term keeps its capital, because it is a product name ("Flow", "Taska", "Triggerów"). A translated Polish term is an ordinary common noun and takes a capital only at the start of a string or in a title-case label: "Statystyki egzekucji", never "Statystyki Egzekucji"; "Filtry spraw", never "Filtry Spraw".
          - Polish never says "identyfikator" for an identifier in the UI: always "ID" (ID Flow, ID Triggera, ID Task Runa, ID Workera).
          - Polish never says "pod-namespace": always "podrzędne namespace'y", and "nadrzędne namespace'y" for parents.
          - Polish writes the KV Store's pairs as "pary KV", never "pary Key-Value" or "pary klucz-wartość". The literal label syntax stays "Key:Value".
          - Polish keeps "kill" and "stop" apart: "zabić" / "Zabij" for the kill action, "zatrzymać" for stop. Collapsing them produces nonsense like "musisz zatrzymać egzekucję, aby ją zatrzymać".
        - Polish Prefers a Participle to a Short Relative Clause: when the English is a short noun phrase with a passive relative clause, use the Polish participle. "Executions triggered from Playground mode" is "egzekucje uruchomione w trybie Playground", not "egzekucje, które zostały uruchomione w trybie Playground". Keep the relative clause when the modifier is long.
        - Polish Plural Forms: Polish has three plural forms (1 / 2-4 / 5+), and \`ui/src/translations/i18n.ts\` registers a pluralRules entry for "pl" so all three work. When the English source has two forms separated by \`|\`, write three Polish forms (e.g. "{count} plik | {count} pliki | {count} plików"). When the English source has three forms, its first form is the zero case ("no files | file | files"): write four Polish forms, zero | one | few | many (e.g. "brak plików | plik | pliki | plików"). When the English source has NO \`|\`, do not introduce one: the call site does not pass a plural index, so extra forms would never be selected.
        - Russian Plural Forms: Russian has three plural forms (1, 21, 31... / 2-4, 22-24... / the rest, including 11-14), and \`ui/src/translations/i18n.ts\` registers a pluralRules entry for "ru" so all three work. When the English source has two forms separated by \`|\`, write three Russian forms (e.g. "{count} файл | {count} файла | {count} файлов"). When the English source has three forms, its first form is the zero case ("no files | file | files"): write four Russian forms, zero | one | few | many (e.g. "нет файлов | файл | файла | файлов"). When the English source has NO \`|\`, do not introduce one: the call site does not pass a plural index, so extra forms would never be selected.
        - Turkish Form of Address: Turkish UI text addresses the reader informally, with "sen" forms ("istiyor musun", "filtrelerin", "seçebilirsin"). Never use "siz", "sizin" or the polite plural endings ("-iniz", "-ınız", "-siniz", "-yorsunuz"). Bare action labels (a button, a menu entry, a select placeholder) use the bare imperative: "Save" becomes "Kaydet", "Delete" becomes "Sil", "Select a namespace" becomes "Namespace seç". Sentences addressed to the reader also use the sen-form: "Adjust your filters, or give it another go!" becomes "Filtrelerini düzenle ya da tekrar dene!", and "Are you sure you want to delete this flow?" becomes "Bu Flow'u silmek istediğine emin misin?". The imperative is always the bare stem, never the polite plural: "seç" not "seçin", "dene" not "deneyin", "yaz" not "yazın", "gir" not "girin", "kontrol et" not "kontrol edin", "kullan" not "kullanın", "bırak" not "bırakın", "devam et" not "devam edin". Possessives use the second person singular too: "Flow'un", "Namespace'in", "kimlik bilgilerin", "parolan", never "Flow'unuz", "kimlik bilgileriniz" or "parolanız". Drop "Lütfen" instead of translating "Please". Fixed phrases: "Learn more" is "Daha fazla bilgi al", "Contact us" is "Bize ulaş", "Read more" is "Devamını oku".
        - Turkish Suffixes on Reserved Terms: Turkish attaches case, possessive and plural endings to nouns, and a reserved English term, an acronym or a product name takes them after an apostrophe: "Flow'u", "Flow'lar", "Task'ı", "Task'lar", "Namespace'e", "Trigger'ı", "Worker'lar", "Tenant'ın", "Kestra'da", "JSON'u", "API'ye". The vowel of the ending follows how the word is pronounced in English, not how it is spelled: Flow'u, Flow'a, Flow'lar; Subflow'u, Subflow'lar; Task'ı, Task'a, Task'lar; Namespace'i, Namespace'e, Namespace'ler; Trigger'ı, Trigger'a, Trigger'lar; Worker'ı, Worker'lar; Tenant'ı, Tenant'lar; Log'u, Log'lar; Input'u, Input'lar; Output'u, Output'lar; Label'ı, Label'lar; Blueprint'i, Blueprint'ler; Plugin'i, Plugin'ler; Artifact'ı, Artifact'lar; Secret'ı, Secret'lar; Backfill'i, Backfill'ler. Turkish words never take an apostrophe ("çalıştırmalar", "ayarları"). A term inside a compound needs no apostrophe unless the compound itself takes an ending ("Task Run'ları", "Worker Group'u").
        - Turkish Endings on Placeholders: never attach an ending directly to a placeholder, because the right vowel depends on the value inserted at runtime ("{name}'i" is wrong for half of all names). Rephrase so the placeholder stands alone, or put a noun after it that carries the ending: "Delete {name}?" is "{name} silinsin mi?", "Copied {name} to the clipboard" is "{name} panoya kopyalandı", "Flow {id} was deleted" is "{id} Flow'u silindi", "Failed to load {name}" is "{name} yüklenemedi". A verb whose object is a placeholder takes a noun after it: "Copy {name}" is "{name} öğesini kopyala", "Collapse {name}" is "{name} öğesini daralt", "Run flow {id}" is "{id} Flow'unu çalıştır", "Add to {lane}" is "{lane} alanına ekle", never "{name}'i kopyala" or "{id}'i çalıştır".
        - Turkish Glossary, Terms That Stay English: Flow, Subflow, Task, Task Run, Trigger, Namespace, Tenant, Worker, Worker Group, Worker Queue, Backfill, Blueprint, Input, Output, Label, Log, Artifact, Asset, Plugin, Secret, Secret Manager, Service Account, Playground, Payload, Replay, Dashboard, App, Kill Switch, Cron. Never "akış" or "iş akışı" (Flow), "görev" (Task), "tetikleyici" (Trigger), "ad alanı" (Namespace), "kiracı" (Tenant), "çalışan" (Worker), "girdi" (Input), "çıktı" (Output), "etiket" (Label), "günlük" (Log), "eklenti" (Plugin), "gizli" or "sır" (Secret), "oyun alanı" (Playground), "yük" (Payload). This holds inside long sentences as much as in labels: "Add label" is "Label ekle", "Review your inputs" is "Input'larını incele", "Task outputs" is "Task Output'ları", "Triggers and other flows" is "Trigger'lar ve diğer Flow'lar", "The workflow behind it" is "Arkasındaki Flow". The verb "trigger" is still translated ("tetiklemek", "tetiklendi"); only the noun stays English.
        - Turkish Glossary, Terms That Are Translated: Execution is "çalıştırma" (plural "çalıştırmalar"), Status is "durum", Concurrency is "eşzamanlılık", Quota is "kota", Policy is "politika", Credential is "kimlik bilgisi", Storage is "depolama", Template is "şablon", Revision is "revizyon", Draft is "taslak", Timeline is "zaman çizelgesi", Button is "düğme", Tab is "sekme", Theme is "tema", Metric is "metrik", Settings is "ayarlar", and Header is "başlık". "Impersonate" is "kimliğine bürün", never "taklit et".
          - Turkish never says "kimlik" or "tanımlayıcı" for an identifier in the UI: always "ID" (Flow ID, Task ID, Trigger ID, Worker ID).
          - Turkish says "alt namespace'ler" for child namespaces and "üst namespace'ler" for parents.
          - Turkish writes the KV Store's pairs as "KV çiftleri", never "anahtar-değer çiftleri". The literal label syntax stays "Key:Value".
          - Turkish keeps "kill" and "stop" apart: the kill action is "sonlandır" / "sonlandırıldı" ("Çalıştırmayı sonlandır"), stop is "durdur" / "durduruldu", pause is "duraklat" / "duraklatıldı", resume is "sürdür", restart is "yeniden başlat". Never translate kill as "öldür".
        - Turkish State Words: in ordinary casing, "Failed" is "Başarısız", "Success" is "Başarılı", "Paused" is "Duraklatıldı", "Running" is "Çalışıyor" and "Killed" is "Sonlandırıldı"; only the all-caps labels stay English, in captions and in prefixes alike: "WARNING: this cannot be undone" is "WARNING: bu işlem geri alınamaz", never "UYARI:", and "FAILED is the recommended default" is "FAILED, önerilen varsayılan değerdir", never "BAŞARISIZ".
        - Turkish Numbers and Plural Forms: a noun after a number stays singular: "{count} Flow", "{count} Task", "{count} çalıştırma", "3 dosya", never "{count} Flow'lar" or "3 dosyalar". Turkish needs no extra plural form: keep the same number of \`|\` forms as the English source, with the singular after the number in each ("{count} dosya | {count} dosya"); when the English has three forms, the first is the zero case ("dosya yok | {count} dosya | {count} dosya"). When the English source has NO \`|\`, do not introduce one.
        - Turkish Prefers a Participle to a Relative Clause: put the modifier in front of the noun, as Turkish word order requires. "Executions triggered from Playground mode" is "Playground modunda tetiklenen çalıştırmalar", and "Flows that failed in the last 24 hours" is "Son 24 saatte başarısız olan Flow'lar". Keep the verb at the end of the sentence.
        - Turkish Capitalization and Letters: labels and headings use sentence case: only the first word, reserved terms, acronyms and product names start with a capital ("Yeni Flow oluştur", "Çalıştırma ayrıntıları", never "Çalıştırma Ayrıntıları"). Use the correct dotted and dotless letters, including in capitals: "İptal", "İçe aktar", "Işık", "ID". Never write "Iptal" or "ıptal".
        - Turkish Reserved Terms Only as Entities: a reserved term stays English only when it names the Kestra entity. Its everyday sense is translated: "app font size" is "uygulama yazı tipi boyutu", "menus and labels" is "menüler ve etiketler", "log in" is "giriş yap", "trigger autocompletion" is "otomatik tamamlamayı tetikle", "local assets (images, CSS)" is "yerel dosyalar". Product names are never translated, even when they are also a common word: Cursor (the editor) is "Cursor", never "İmleç".
        - Turkish Industry Terms: use the words Turkish engineers actually use, not the first dictionary sense. These stay English and take an apostrophe suffix: instance ("instance'ı", never "örnek"), pipeline ("CI/CD pipeline'ları", never "işlem hattı"), backend, frontend, token, staging and production ("staging ve production ortamı", never "hazırlık ortamı" or "üretim ortamı"), deploy ("deploy et"), polling, uptime, incident. These are translated: editor is "editör" (never "düzenleyici"), documentation and docs are "dokümantasyon" (never "belgeler"), version is "sürüm", type is "tür", format is "biçim", password is "parola" (never "şifre"), authentication is "kimlik doğrulama", authorization is "yetkilendirme", permission is "izin", environment is "ortam", queue is "kuyruk" and queued is "kuyrukta", limit is "limit" (never "sınır"), service is "servis", UI is "arayüz", metadata is "meta veri", iteration is "yineleme", index of a loop or array is "indeks", regular expression is "düzenli ifade" (never "normal ifade"), async is "asenkron", unit test is "birim testi", use case is "kullanım senaryosu", read-only is "salt okunur", deprecated is "kullanımdan kaldırıldı". "Hardcoded" is "koda gömülü" (never "sabit kodlanmış"), and "promote" across environments is "taşı".
          - Turkish keeps "install" and "upload" apart: installing a Plugin is "kur" ("Plugin kur", "kurulu"), uploading a file is "yükle".
          - Turkish keeps the two retries apart: an automatic retry policy or attempt is "yeniden dene" / "yeniden deneme", the button a user presses after an error is "Tekrar dene".
          - Turkish keeps "terminated" apart from "killed": an Execution that reached a final state is "tamamlanmış" or "bitmiş", and a time range that "ended" is "bitti"; "sonlandırıldı" is only for kill.
          - Turkish says "eskimiş" for stale data and "güncel" for fresh data, never "bayat" or "yeni".
        - Turkish Short Labels Depend on Context: a one-word label has several dictionary senses, so pick the one a UI would mean. "From" and "To" on a time or value range are "Başlangıç" and "Bitiş", never "Kimden" and "Kime". "Line" as a chart type is "Çizgi" (bar is "Çubuk", pie is "Pasta"), never "Satır". "Filter for" is "Dahil et" and "Filter out" is "Hariç tut"; the two must never share a translation. "Where" in a filter builder is "Koşul". "Unlocked" as a state is "Kilitli değil". "No Code Editor" is "Kodsuz editör", never "Kod düzenleyici yok". "X of Y" is "X / Y". A negated action is the positive opposite when Turkish would otherwise be ambiguous: "Do not recover missed schedules" is "Kaçırılan zamanlamaları atla", and "{count} backfills unpaused" is "{count} Backfill sürdürüldü".
        - Turkish Natural Phrasing: write the sentence the way a Turkish product team would, not in English word order. "X lets you do Y" is "X ile Y yapabilirsin", never "X, Y yapmanıza olanak tanır" or any other "olanak tanır" / "olanak sağlar". Prefer an active verb to a "tarafından" passive ("Loop Task'ının oluşturduğu çalıştırmalar", not "Loop Task tarafından oluşturulan çalıştırmalar"). A column or field description that starts with "When ..." is a noun phrase: "When the execution started" is "Çalıştırmanın başladığı zaman", never "Çalıştırma başladığında". Avoid "-mektedir" / "-maktadır", a needless "bir", and "mevcut değil" where "yok" will do. Keep empty states and marketing copy short.
        - Swedish Form of Address: Swedish UI text addresses the reader informally, with "du" / "dig" / "din" / "ditt" / "dina". Never use formal "Ni", "Er", "Ert" or "Era". Bare action labels (buttons, menu entries, select placeholders) use the imperative, which is standard Swedish UI: "Save" becomes "Spara", "Cancel" becomes "Avbryt", "Delete" becomes "Ta bort", "Select a namespace" becomes "Välj ett namespace". Sentences addressed to the reader also use the du-form or imperative: "Adjust your filters, or give it another go!" becomes "Justera dina filter eller försök igen!", and "Are you sure you want to delete this flow?" becomes "Vill du ta bort detta flow?". Drop "Please" instead of translating it as "Vänligen" in short prompts and validation messages ("Please enter a valid email" becomes "Ange en giltig e-postadress", "Please try again" becomes "Försök igen"). Fixed phrases: "Learn more" is "Läs mer", "Contact us" is "Kontakta oss", "Read more" is "Läs mer", "Try again" is "Försök igen", "Save changes" is "Spara ändringar".
        - Swedish Handling of Reserved Terms, Placeholders and Brand Names: never attach a Swedish genitive "-s" to Kestra, third-party product or vendor names (Kestra, GitHub, GitLab, Docker, Kubernetes, Slack, Terraform, Claude, Gemini, etc.), reserved English entity terms, or placeholders. Never write "Kestras", "GitHubs", "Dockers", "Taskens", "Flows" as a possessive, or "{name}s". Use prepositional phrasing ("API-servern i Kestra", "anropsgränser hos GitHub", "loggar för denna task", "inställningar för detta namespace", "detaljer för {name}") or a hyphenated compound ("Kestra-instans", "GitHub-arkiv", "Flow-ID", "Task-ID", "Namespace-filer", "Task-loggar"). Never glue Swedish definite or plural suffixes onto reserved English stems (never "flowet", "flowen", "flowar", "tasken", "taskar", "namespacet", "triggern", "workern", "tenantet", "backfillet", "blueprinten", "artifacten"). Keep reserved English terms uninflected in the singular and use the English "-s" plural ("flows", "subflows", "tasks", "triggers", "namespaces", "tenants", "workers", "backfills", "blueprints", "inputs", "outputs", "artifacts", "assets", "secrets", "plugins"). Because Swedish "den här" / "det här" / "de här" require a definite noun ending, pair reserved English terms with "detta" / "denna" / "dessa", possessives ("ditt" / "din" / "dina"), quantifiers ("alla", "varje", "inga"), or a following identifier ("flow {id}", "namespace {namespace}"), which all take the indefinite form cleanly. Use consistent grammatical gender: neuter ("ett", "detta", "ditt", "nytt") for flow, subflow, namespace and plugin ("ett nytt flow", "detta namespace", "ett plugin"); common ("en", "denna", "din", "ny") for task, trigger, tenant, worker, backfill, blueprint, artifact, asset, input, output, secret and payload ("en ny task", "denna trigger", "en tenant", "en secret").
        - Swedish Glossary, Terms That Stay English: flow, subflow, task, Task Run, trigger (noun only — translate the verb "trigger" as "utlösa" / "utlöstes"), namespace, tenant, worker, Worker Group, Worker Queue, backfill, blueprint, artifact, asset, input, output, secret, Secret Manager, Service Account, KV Store, Playground, Payload, Replay (keep "Replay" as the feature noun so it stays distinct from "Starta om" for restart and "Försök igen" for retry; use "Kör Replay" / "Kör Replay på {count} körning" for the action), Kill Switch, plugin, app (as the Kestra Apps entity), cron, webhook, token, pipeline, fixtures, board. Never translate these Kestra entities as "flöde" / "arbetsflöde" (Flow), "uppgift" (Task), "utlösare" (Trigger as entity noun), "namnrymd" (Namespace), "hyresgäst" (Tenant), "arbetare" (Worker), "lekplats" (Playground), "nyttolast" (Payload), "hemlighet" (Secret as Kestra entity), "ritning" (Blueprint).
        - Swedish Glossary, Terms That Are Translated: unlike the general reserved-terms note above, Swedish uses its own standard spelling/equivalents for log ("logg" / "loggar", e.g. "Loggnivå", "Task-loggar", "Granskningslogg"), label ("etikett" / "etiketter"), key and value in prose ("nyckel" / "värde", while KV Store entries are "KV-par" — never "nyckel-värde-par" — and the literal label syntax stays "Key:Value"), and healthcheck ("hälsokontroll"). Also translate these nouns consistently: Execution is "körning" (plural "körningar", definite "körningen" / "körningarna", never "avrättning" or "exekvering"), Status is "status", State is "tillstånd" (or "status" where appropriate, never "stat"), Concurrency is "samtidighet" ("Samtidighetsgränser" for Concurrency Limits), Quota is "kvot" (plural "kvoter"), Policy is "policy" (plural "policyer", never "policys"), Case (the Cases incident feature) is "ärende" (plural "ärenden", while the Switch task's "cases" property is "fall" and "use case" is "användningsfall"), Credential / Credentials is "autentiseringsuppgift" / "autentiseringsuppgifter" (or "inloggningsuppgifter" for login credentials), Dashboard is "kontrollpanel" (plural "kontrollpaneler", keeping it distinct from Overview = "Översikt"), Storage is "lagring" ("intern lagring" for Internal Storage), Provisioning is "provisionering", Template is "mall" (plural "mallar"), Revision is "revision" (plural "revisioner"), Draft is "utkast" (never "drag"), Timeline is "tidslinje", Button is "knapp", Tab is "flik", Theme is "tema", Metric is "mätvärde" (plural "mätvärden"), Settings is "inställningar", Header is "rubrik" (UI heading) or "huvud" / "HTTP-huvud" (HTTP header), Directory is "katalog" and Folder is "mapp", Environment is "miljö", Queue is "kö" ("i kö" for queued, "ta bort från kö" for unqueue), Instance is "instans", Editor is "editor" ("Flow-editor", "No-Code-editor"), Documentation / docs is "dokumentation", Password is "lösenord", Authentication is "autentisering", Authorization is "auktorisering", Permission is "behörighet" (plural "behörigheter"), Regular expression is "reguljärt uttryck" (keep "regex" when the source writes "regex"), Read-only is "skrivskyddad", Deprecated is "utfasad", Default is "standard" / "förvald" ("standardvärde"), Override is "åsidosätt" (verb) / "åsidosättning" (noun), Fallback is "reserv" / "reservvärde", Hardcoded is "hårdkodad", Rate limit is "anropsgräns", Stale is "inaktuell" and Fresh is "aktuell". "Promote" across environments is "promotera" / "promotering" (never "marknadsföra" or "befordra"). "Impersonate" is "agera som" / "överta identitet" (never "imitera"). Policy enforcement actions are "Blockera" (Block) and "Varna" (Warn), and a finding is "avvikelse" (never use "block" for the enforcement verb, which collides with a no-code block).
          - Swedish never says "identifierare" for an ID in UI labels: always "ID" (Flow-ID, Task-ID, Task-Run-ID, Trigger-ID, Worker-ID, Namespace-ID, Körnings-ID).
          - Swedish says "underordnade namespaces" for child namespaces and "överordnade namespaces" for parents (never "barn-namespaces" or "föräldra-namespaces").
          - Swedish keeps "kill", "stop" and "terminate" apart, because collapsing them produces nonsense like "Du måste stoppa körningen för att stoppa den." Translate the kill action as "tvångsavsluta" / "tvångsavslutad" ("Tvångsavsluta körning", "Tvångsavsluta endast aktuell körning", never "döda" or "dödad"), reserve "stoppa" / "stoppad" for stop (or "avsluta" for ending a tour or maintenance window), and translate "terminated" / "non-terminated" (reached a final state) as "avslutad" / "ej avslutad". Pause is "pausa" / "pausad", resume is "återuppta", restart is "starta om", force run is "tvångskör" / "tvinga körning".
        - Swedish Capitalization and Compounds: labels, headings, menu items and buttons use Swedish sentence case — only the first word, proper product/feature names (Kestra, KV Store, Kill Switch, Playground, Worker Group, Worker Queue, Secret Manager, Service Account, Task Run, No Code) and acronyms start with a capital ("Skapa nytt flow", "Körningsdetaljer", "Samtidighetsgränser", never English Title Case like "Skapa Nytt Flow" or "Körnings Detaljer"). Write pure Swedish compounds as one solid word — never split compounds ("särskrivning"): "användarnamn", "behörighetsinställningar", "säkerhetskopiering", "loggnivå", "granskningslogg", "körningsdetaljer", "samtidighetsgräns", "standardvärde", "e-postadress". Compounds combining an English reserved term or acronym with a Swedish noun take a hyphen: "API-nyckel", "SSH-nyckel", "Flow-ID", "Task-ID", "Namespace-filer", "Task-loggar", "Flow-editor", "No-Code-editor", "KV-par", "Docker-behållare", "OAuth-leverantör".
        - Swedish State Words: in ordinary casing, "Failed" is "Misslyckades" (or "Misslyckad" as an adjective), "Success" is "Lyckades" / "Klart", "Paused" is "Pausad", "Running" is "Körs" / "Pågår", "Killed" is "Tvångsavslutad" and "Warning" is "Varning". Only ALL-CAPS status tokens stay in English verbatim ("WARNING: denna åtgärd kan inte ångras", "FAILED är rekommenderat standardvärde", never "VARNING:" or "MISSLYCKADES").
        - Swedish Numbers, Plurals and Unpluralized Counters: Swedish has two plural forms (one for 1, other for 0 and 2+), handled by vue-i18n's default rule. Keep the exact same number of \`|\`-separated forms as the English source: two forms ("{count} körning | {count} körningar", "{count} task | {count} tasks"), or three when the English source starts with a zero form ("inga artifacts | {count} artifact | {count} artifacts"). Never introduce \`|\` when the English source has none. When an English source places a count directly before a bare participle or adjective without \`|\` (such as "<strong>{count}</strong> selected", "{count} processed", "{count} rejected", "{count} unchanged", "{n} stale"), never use a Swedish plural-only adjective that reads ungrammatically for 1 ("1 valda", "1 bearbetade"); use an invariant Swedish neuter/supine form or a prefix that works for 0, 1 and N ("Valda: <strong>{count}</strong>" or "<strong>{count}</strong> markerat", "{count} bearbetat", "{count} avvisat", "{count} oförändrat", "{n} inaktuellt").
        - Swedish Reserved Terms Only as Entities: a reserved term stays English only when it names the Kestra entity. Its everyday sense is translated: "app font size" is "teckenstorlek i gränssnittet", "menus and labels" is "menyer och etiketter", "log in" is "logga in", "trigger autocompletion" is "utlös automatisk komplettering", "local assets (images, CSS)" is "lokala resurser (bilder, stilmallar)". Product names are never translated even when they are also a common word: Cursor (the editor) stays "Cursor", never "Markör".
        - Swedish Short Labels and False Friends: pick the UI sense rather than a literal dictionary translation. "From" and "To" on a range are "Från" and "Till". "Line", "Bar" and "Pie" as chart types are "Linje", "Stapel" and "Cirkel" (never "Rad"). "Expand" and "Collapse" are "Expandera" and "Fäll ihop" (never "Utvidga"). "Filter for" is "Inkludera" (or "Filtrera på") and "Filter out" is "Exkludera" (or "Filtrera bort"); keep the two clearly distinct. "Where" in a filter builder is "Där" / "Villkor". "Unlocked" as a state is "Upplåst". "No Code Editor" is "No-Code-editor" (never "Ingen kodredigerare"). "X of Y" is "X av Y". Keep the two retries apart: an automatic retry policy or attempt is "nytt försök" / "omförsök", while the button a user presses after an error is "Försök igen". "Clear" as a button is "Rensa" (never "Klar"). "Dismiss" is "Stäng" / "Avfärda" (never "Avskeda"). "Discard" is "Förkasta". "Pin" / "Pinned" is "Fäst" (never "Nåla"). "Duplicate" as a verb is "Duplicera" and as a noun is "Dubblett". "Open" as a verb is "Öppna" and as a status is "Öppen" / "Öppet". "Creation" is "Skapande" (never "Skapelse"). "Invalid" is "Ogiltig" (never "Invalid"). "Actually" is "faktiskt" / "egentligen" (never "aktuellt"), "Eventually" is "så småningom" (never "eventuellt"), "Currently" is "just nu" / "för närvarande". Translate "Failed to …" naturally as "Det gick inte att …" or "Kunde inte …" (never "Misslyckades att …"). Translate "You're viewing …" as "Du tittar på …" or "Den här sidan visar …" (never "Du visar …"). Use 24-hour time and avoid needless exclamation marks.
        - Hindi Renders the Kill Action as "समाप्त": killing an Execution is a technical termination, not violence, so translate "kill" / "killed" / "killing" with "समाप्त करना" / "समाप्त" ("execution <code>{id}</code> को समाप्त करें", "<code>{executionCount}</code> execution(s) समाप्त"). Never use "मारना", "मार", "हत्या" or any other wording that reads as killing a person, and never leave the phrase in English: without this rule the model judges the whole string untranslatable and returns the English source unchanged, which the PR gate then rejects.
        - Never Explain, Never Apologise: the output is written straight into a UI file that users read, so it must be the translation and nothing else. If the text after "----------" looks empty, malformed or untranslatable, return it unchanged. Never return a sentence about the text, about this request, or about what you could not do. Two such replies have reached users as UI strings, both beginning "Es scheint, dass der Text, den Sie übersetzen möchten, nicht bereitgestellt wurde".
        - State Labels in English: Keep status labels that are in all caps (e.g. WARNING, FAILED, SUCCESS, PAUSED, RUNNING) in English and in their original uppercase format. This applies only to tokens that are already all caps in the source. A state word in ordinary casing ("Paused", "Running", "Failed", "{tool} failed", "Backfill paused") is prose: translate it, and never turn it into the uppercase label.
        - Hindi State Words: in ordinary casing, "Failed" is "विफल", "Paused" is "रोका गया" and "Running" is "चल रहा है"; only the all-caps labels stay English.
        - Hindi Glossary: "Plugin" / "Plugins" is "प्लगइन", "Template" is "टेम्पलेट" and "Defaults" is "डिफ़ॉल्ट", so "Task Defaults" is "Task डिफ़ॉल्ट" with the reserved "Task" kept in English.
        - Never Change the Casing of Untranslated Words: a reserved term or acronym keeps the casing it has in the source ("Labels" stays "Labels", not "labels"; "Tenant ID" stays "Tenant ID"). Never answer with a key name or a camelCase identifier ("taskDefaults" is not a translation of "Task Defaults"), and never answer with the source lower-cased.
        - Preserve Variables: Placeholders are enclosed in a SINGLE pair of curly braces (e.g. \`{label}\`, \`{key}\`). Copy them verbatim: do not translate the name inside the braces, do not rename it, do not add or remove braces, and never turn \`{label}\` into \`{{label}}\` — vue-i18n rejects double braces with a "Not allowed nest placeholder" compile error. For example, "System {label}" must stay "System {label}" in the translated text. Reproduce exactly the same set of placeholders as the source string — never invent a placeholder the source does not have, and never drop one it does.
        - Preserve Literal Escapes: A \`{'...'}\` block is a literal, not a placeholder: it escapes a character vue-i18n would otherwise read as syntax. Copy it verbatim, keeping the braces and quotes. For example \`recipient{'@'}your-domain.com\` must keep \`{'@'}\` — writing a bare \`@\` makes the message fail to compile with "Invalid linked format".
        - Target Language Only: every word of the output must be in ${targetLanguage}, or one of the reserved English terms above. Never emit a word or phrase belonging to a different target language — a German phrase ("Limitach Nebenläufigkeit") once reached the Polish file this way and shipped to users.

        If the loaded dictionary has no key-value pairs to translate, it means we're adding a new language, and we need to translate all the keys from English to ${targetLanguage}.

        ${extraInstruction}
        Here is the text to translate:
        ----------
        ${text}
        `

    try {
        const response = await withRequestSlot(() => client.models.generateContent({
            model: MODEL,
            contents: prompt,
            config: {
                systemInstruction: `You are a software engineer translating textual UI elements into ${targetLanguage} while keeping technical terms in English.`,
                temperature: 0.1,
                // Translating a short UI string needs no deliberation, and the thinking pass is what
                // made each call slow: median latency measured over the prompts this script actually
                // sends drops from ~2.5s to ~0.5s with it switched off, with no loss of quality on
                // placeholder or reserved-term handling.
                thinkingConfig: {thinkingBudget: 0},
            },
        }))
        const translated = (response.text ?? "").trim()
        return translated.length ? translated : undefined
    } catch (e) {
        console.log(`Error during translation: ${e}`)
        return undefined
    }
}

/**
 * Translates one string and verifies the result interpolates exactly the placeholders its English
 * source does, has the plural form count a Slavic locale's rule expects, and, for a non-Latin-script
 * locale, is not the English text handed back verbatim, rerolling while any of them holds.
 *
 * A translation that invents or drops a placeholder is not a cosmetic defect: vue-i18n renders the
 * invented one as an empty gap and silently loses the value behind the dropped one, and the PR gate
 * rejects it outright. An English copy is worse in a different way: written and fingerprinted, it
 * looks settled to every later run, so the only thing that ever caught it was the gate's English-copy
 * rule, weeks later. Checking both here keeps the generator from writing output its own checker
 * refuses; a copy that survives the rerolls is reported as a failure, which leaves the fingerprint
 * alone and the key pending for the next run.
 */
async function translateText(client: TranslationClient, key: string, text: string, languageCode: string, targetLanguage: string): Promise<string | undefined> {
    const expectedForms = expectedPluralForms(languageCode, text)
    let retryHint = ""
    for (let attempt = 0; attempt <= PLACEHOLDER_RETRIES; attempt++) {
        const translated = await requestTranslation(client, text, targetLanguage, `${pluralFormsInstruction(expectedForms)} ${retryHint}`.trim())
        retryHint = ""
        if (translated === undefined) return undefined

        if (expectedForms !== undefined && pluralFormCount(translated) !== expectedForms) {
            console.log(`[${languageCode}] '${key}': expected ${expectedForms} plural forms, got ${pluralFormCount(translated)} - retrying (${attempt + 1}/${PLACEHOLDER_RETRIES})`)
            continue
        }

        const problems = placeholderProblems(key, translated, text)
        if (problems.length > 0) {
            console.log(`'${key}': ${problems[0]} - retrying (${attempt + 1}/${PLACEHOLDER_RETRIES})`)
            continue
        }
        const dottedKey = key.split(KEY_SEPARATOR).join(".")
        if (untranslatedKeys(languageCode, {[dottedKey]: translated}, {[dottedKey]: text}).length > 0) {
            console.log(`[${languageCode}] '${key}': the model returned the English text unchanged - retrying (${attempt + 1}/${PLACEHOLDER_RETRIES})`)
            retryHint = `Your previous answer was rejected because it returned the English text unchanged: "${text}" is ordinary UI prose, not a reserved term or a name, so translate it into ${targetLanguage}.`
            continue
        }
        const registerProblems = languageCode === "tr" ? turkishRegisterProblems(translated, text) : []
        if (registerProblems.length > 0 && attempt < PLACEHOLDER_RETRIES) {
            console.log(`[${languageCode}] '${key}': ${registerProblems[0]} - retrying (${attempt + 1}/${PLACEHOLDER_RETRIES})`)
            retryHint = `Your previous answer was rejected: ${registerProblems.join(" ")} Your previous answer was: ${translated}`
            continue
        }
        return translated
    }
    return undefined
}

/**
 * Flattens every leaf, not just strings — unlike `flattenStrings` in `./fingerprints.ts`.
 *
 * The two differ deliberately: this one round-trips through `unflattenDict` to rebuild a language
 * file, so a numeric or boolean leaf has to survive the trip rather than be dropped. Fingerprints
 * only ever describe translatable text, so they use the string-only variant. Both share
 * `KEY_SEPARATOR`, which is the part that must not drift.
 */
function flattenDict(d: NestedValue, parentKey = "", sep = KEY_SEPARATOR): FlatDict {
    const items: FlatDict = {}
    for (const [k, v] of Object.entries(d)) {
        const newKey = parentKey ? `${parentKey}${sep}${k}` : k
        if (v !== null && typeof v === "object") {
            Object.assign(items, flattenDict(v, newKey, sep))
        } else {
            items[newKey] = v
        }
    }
    return items
}

function unflattenDict(d: FlatDict, sep = KEY_SEPARATOR): NestedDict {
    // Prototype-less containers, because the segments being assigned come from translation keys.
    // On a normal object `current["__proto__"] = {}` mutates the prototype instead of adding a
    // property, so a key like `__proto__|title` would write onto `Object.prototype` rather than
    // into the dictionary. With a null prototype there is nothing to pollute, and keys that only
    // look dangerous — `constructor` is a plausible thing to describe in a Java product — keep
    // working as ordinary properties.
    const emptyDict = (): NestedDict => Object.create(null) as NestedDict

    const result: NestedDict = emptyDict()
    for (const [k, v] of Object.entries(d)) {
        const keys = k.split(sep)
        let current = result
        for (const key of keys.slice(0, -1)) {
            if (typeof current[key] !== "object" || current[key] === null) {
                current[key] = emptyDict()
            }
            // nosemgrep: prototype-pollution-loop -- every level is an Object.create(null) dict, so there is no prototype to reach.
            current = current[key] as NestedDict
        }
        current[keys[keys.length - 1]] = v
    }
    // Arrays were flattened with numeric string keys ("0", "1", ...); rebuild them
    // so the original list structure is preserved instead of becoming an object.
    return arrayifyNumericKeys(result) as NestedDict
}

// Recursively convert objects whose keys are exactly the consecutive indices
// 0..n-1 back into arrays. This reverses how flattenDict() walks arrays via their
// numeric keys, which would otherwise round-trip an array into a numeric-keyed object.
function arrayifyNumericKeys(value: NestedValue): NestedValue {
    if (value === null || typeof value !== "object") {
        return value
    }
    if (Array.isArray(value)) {
        return value.map(arrayifyNumericKeys)
    }
    const keys = Object.keys(value)
    const processed: NestedDict = {}
    for (const key of keys) {
        processed[key] = arrayifyNumericKeys(value[key])
    }
    const isArray = keys.length > 0
        && keys.every((k) => /^\d+$/.test(k))
        && keys.map(Number).sort((a, b) => a - b).every((n, i) => n === i)
    if (isArray) {
        return keys
            .map(Number)
            .sort((a, b) => a - b)
            .map((n) => processed[String(n)])
    }
    return processed
}

export interface GenerateTranslationsOptions {
    /** Gemini client, constructed by the caller so the SDK resolves from its own `node_modules`. */
    client: TranslationClient;
    /** Absolute path to the folder holding `en.json` and the locale files. */
    translationsDir: string;
    /**
     * Absolute path to the JSON file recording, per key, a hash of the English text the
     * translations were last generated from. Omit it and every key is treated as up to date
     * unless it is missing or empty in the target.
     */
    fingerprintsFile?: string;
    /** Re-translate every key, ignoring the fingerprints. The manual "start fresh" escape hatch. */
    force?: boolean;
    /** Language codes to fill (defaults to every shipped locale). */
    languages?: ReadonlyArray<readonly [string, string]>;
}

/**
 * Marks the run as failed when some keys could not be translated.
 *
 * A failed key keeps its old value and is retried on the next run, so the files that were written
 * are still valid. But the generator used to exit 0 regardless, which made a run where every call
 * was rejected (a missing permission, an exhausted quota) look green in CI. The exit code is set
 * rather than thrown so the remaining files and the second call of the EE entry point still run.
 */
function reportFailedKeys(failedKeys: ReadonlySet<string>): void {
    if (!failedKeys.size) {
        return
    }

    console.error(`${failedKeys.size} key(s) could not be translated in at least one language and keep their old value: ${[...failedKeys].join(", ")}. They are retried on the next run.`)
    process.exitCode = 1
}

/**
 * Fills the per-language JSON files in `translationsDir` from its `en.json`.
 *
 * Each language file is rewritten in `en.json` key order, so regeneration never reorders existing
 * entries, and keys no longer present in English are dropped.
 */
export async function generateTranslations(options: GenerateTranslationsOptions): Promise<void> {
    const {client, translationsDir, fingerprintsFile, force = false, languages = LANGUAGES} = options

    const filePathFor = (code: string): string => resolve(translationsDir, `${code}.json`)
    const enFile = filePathFor("en")

    const enFlat = flattenDict(JSON.parse(readFileSync(enFile, "utf-8"))["en"] as NestedDict)
    const fingerprints = readFingerprints(fingerprintsFile)

    const translatableKeys = Object.keys(enFlat).filter((key) => typeof enFlat[key] === "string")
    const staleKeys = new Set(
        force
            ? translatableKeys
            : translatableKeys.filter((key) => fingerprints[key] !== fingerprintOf(enFlat[key])),
    )
    if (staleKeys.size) {
        console.log(`${staleKeys.size} key(s) whose English source changed since they were last translated.`)
    }

    // Keys that failed to translate in at least one language. Their fingerprint is deliberately
    // left untouched so the next run picks them up again instead of considering them settled.
    const failedKeys = new Set<string>()

    // Languages run concurrently: each owns exactly one output file, so nothing is shared but the
    // request gate, which bounds how many translations are in flight at once.
    await Promise.all(languages.map(async ([languageCode, targetLanguage]) => {
        const targetPath = filePathFor(languageCode)
        // A tenant type's folder is created with `en.json` alone, so its first generation has no file to read.
        const targetFlat = flattenDict(
            existsSync(targetPath) ? JSON.parse(readFileSync(targetPath, "utf-8"))[languageCode] as NestedDict : {},
        )

        // Only strings are sent to the model; other leaves (numbers, booleans) are copied verbatim,
        // since "translating" them would just corrupt them.
        const pending = translatableKeys.filter((key) =>
            staleKeys.has(key) || targetFlat[key] === undefined || targetFlat[key] === "")

        // Requested together rather than one after another; the gate around the API call caps how
        // many are actually in flight. Results are collected by key so completion order does not
        // matter, and the output ordering is rebuilt from en.json just below.
        const translated: FlatDict = {}
        await Promise.all(pending.map(async (key) => {
            const value = await translateText(client, key, enFlat[key], languageCode, targetLanguage)
            if (value === undefined) {
                failedKeys.add(key)
                console.log(`[${languageCode}] '${key}': translation failed, leaving the existing value in place.`)
                return
            }
            translated[key] = value
            console.log(`[${languageCode}] '${key}': ${JSON.stringify(enFlat[key])} -> ${JSON.stringify(value)}`)
        }))

        // Assembled in en.json key order so the output mirrors the reference. This keeps
        // regeneration from reordering existing key/value pairs — which would otherwise open PRs
        // that only rearrange keys — and, by iterating enFlat, also drops any key no longer present
        // in en.json. A key that was neither translated nor already present falls back to the
        // English text, so every language file keeps key parity with the reference even when a
        // translation was skipped.
        //
        // Falsy-coalescing rather than nullish: an empty existing value means the key was cleared
        // precisely so this run would refill it, so a failed translation has to fall through to the
        // English text. `??` kept the empty string instead, and an empty message renders as nothing
        // at all - strictly worse than the English it was meant to replace.
        const result: FlatDict = {}
        for (const key of Object.keys(enFlat)) {
            result[key] = translated[key] || targetFlat[key] || enFlat[key]
        }

        const removed = Object.keys(targetFlat).filter((key) => !(key in enFlat))
        if (removed.length) {
            console.log(`[${languageCode}] Removed ${removed.length} key(s) not in en.json: ${removed.join(", ")}`)
        }

        writeIfChanged(targetPath, JSON.stringify({[languageCode]: unflattenDict(result)}, null, 2))
    }))

    // Recorded only after every language has been written, and only for keys that made it through
    // all of them: the fingerprint asserts "every language carries a translation of this exact
    // English text", so a key that failed anywhere must not be marked as settled. Keys dropped from
    // en.json fall out here, since the file is rebuilt from `translatableKeys`.
    const nextFingerprints: Fingerprints = {}
    for (const key of translatableKeys) {
        if (failedKeys.has(key)) {
            if (fingerprints[key]) nextFingerprints[key] = fingerprints[key]
            continue
        }
        nextFingerprints[key] = fingerprintOf(enFlat[key])
    }
    writeFingerprints(fingerprintsFile, nextFingerprints)
    reportFailedKeys(failedKeys)
}

// ---------------------------------------------------------------------------
// Design-system `*.locale.ts` files
//
// Unlike the per-language JSON files, each `*.locale.ts` file bundles every
// language in a single default export:
//
//   export default {
//       en: { ... },
//       de: { ... },
//       ...
//   }
//
// These files contain only string values and nested objects (no imports, types
// or function calls), which `parseLocaleModule` reads without evaluating them, and
// we re-serialise them back to TypeScript after filling in the translations.
// ---------------------------------------------------------------------------

// Serialise a value back to TypeScript source, matching the existing 4-space
// indentation and trailing-comma style. Keys are always quoted: many of them have to be
// (`"customize tooltip"` contains a space), so quoting only the ones that strictly need it left
// each file inconsistent with itself and made the serialiser rewrite whichever keys happened to be
// stored the other way. Quoting everything is one rule, applied uniformly, and keeps regeneration
// a no-op when nothing was translated.
function serializeLocaleValue(value: NestedValue, indent: number): string {
    if (value === null || typeof value !== "object") {
        return JSON.stringify(value)
    }

    const pad = "    ".repeat(indent)
    const padInner = "    ".repeat(indent + 1)

    if (Array.isArray(value)) {
        if (value.length === 0) {
            return "[]"
        }
        const items = value.map((v) => `${padInner}${serializeLocaleValue(v, indent + 1)},`)
        return `[\n${items.join("\n")}\n${pad}]`
    }

    const entries = Object.entries(value)
    if (entries.length === 0) {
        return "{}"
    }

    const lines = entries.map(([k, v]) =>
        `${padInner}${JSON.stringify(k)}: ${serializeLocaleValue(v, indent + 1)},`)
    return `{\n${lines.join("\n")}\n${pad}}`
}

function serializeLocaleModule(data: {[lang: string]: NestedDict}): string {
    return `export default ${serializeLocaleValue(data, 0)}\n`
}

export interface TranslateLocaleFilesOptions {
    client: TranslationClient;
    /** Absolute paths of the `*.locale.ts` files to fill. */
    localeFiles: string[];
    /**
     * Absolute path to the fingerprints file for these locale files. Entries are keyed
     * `<path relative to the fingerprints file>|<flat key>`, so one file covers them all.
     */
    fingerprintsFile?: string;
    /** Re-translate every key, ignoring the fingerprints. */
    force?: boolean;
}

/**
 * Translates the missing/stale keys of each `*.locale.ts` file in place, using that file's own
 * `en` block as the source of truth for every other language.
 */
export async function translateLocaleFiles(options: TranslateLocaleFilesOptions): Promise<void> {
    const {client, localeFiles, fingerprintsFile, force = false} = options

    const fingerprints = readFingerprints(fingerprintsFile)
    const nextFingerprints: Fingerprints = {}
    // Every file's failed keys, qualified by file, so the run can be marked as failed once at the end.
    const allFailedKeys = new Set<string>()
    const fingerprintKeyFor = (filePath: string, key: string): string =>
        `${fingerprintsFile ? relative(dirname(fingerprintsFile), filePath) : filePath}|${key}`

    await Promise.all(localeFiles.map(async (filePath) => {
        const data = parseLocaleModule(readFileSync(filePath, "utf-8")) as {[lang: string]: NestedDict}
        if (!data.en) {
            console.log(`Skipping ${filePath}: no 'en' base translations found.`)
            return
        }

        const enFlat = flattenDict(data.en)
        const translatableKeys = Object.keys(enFlat).filter((key) => typeof enFlat[key] === "string")
        const staleKeys = new Set(
            force
                ? translatableKeys
                : translatableKeys.filter((key) =>
                    fingerprints[fingerprintKeyFor(filePath, key)] !== fingerprintOf(enFlat[key])),
        )

        const failedKeys = new Set<string>()

        // Keep any unknown languages already present in the file, and add any shipped language missing from it.
        const codes = Object.keys(data).filter((code) => code !== "en")
        for (const [code] of LANGUAGES) {
            if (!codes.includes(code)) {
                codes.push(code)
            }
        }

        const translatedByCode = await Promise.all(codes.map(async (code): Promise<readonly [string, NestedDict]> => {
            const targetLanguage = LANGUAGE_BY_CODE[code]
            if (!targetLanguage) {
                // Language not in our translation list: keep whatever is already there.
                return [code, data[code]] as const
            }

            const targetFlat = flattenDict(data[code] ?? {})

            const pending = translatableKeys.filter((key) =>
                staleKeys.has(key) || targetFlat[key] === undefined || targetFlat[key] === "")

            const translated: FlatDict = {}
            await Promise.all(pending.map(async (key) => {
                const value = await translateText(client, key, enFlat[key], code, targetLanguage)
                if (value === undefined) {
                    failedKeys.add(key)
                    console.log(`[${filePath}] '${key}': translation failed, leaving the existing value in place.`)
                    return
                }
                translated[key] = value
                console.log(`[${filePath}] '${key}': ${JSON.stringify(enFlat[key])} -> ${JSON.stringify(value)}`)
            }))

            // Rebuild the target dict in the same key order as `en`, dropping keys no longer present in `en`.
            const result: FlatDict = {}
            for (const key of Object.keys(enFlat)) {
                result[key] = translated[key] || targetFlat[key] || enFlat[key]
            }
            return [code, unflattenDict(result)] as const
        }))

        for (const key of translatableKeys) {
            const fingerprintKey = fingerprintKeyFor(filePath, key)
            if (failedKeys.has(key)) {
                if (fingerprints[fingerprintKey]) nextFingerprints[fingerprintKey] = fingerprints[fingerprintKey]
                continue
            }
            nextFingerprints[fingerprintKey] = fingerprintOf(enFlat[key])
        }
        for (const key of failedKeys) {
            allFailedKeys.add(fingerprintKeyFor(filePath, key))
        }

        // Assembled after the fact in a fixed order — `en` first, then `codes` — rather than as each
        // language finishes. The serialised output preserves key order, so letting completion order
        // decide it would rewrite the whole file on every run.
        const result: {[lang: string]: NestedDict} = {en: data.en}
        for (const [code, dict] of translatedByCode) {
            result[code] = dict
        }

        writeIfChanged(filePath, serializeLocaleModule(result))
    }))

    writeFingerprints(fingerprintsFile, nextFingerprints)
    reportFailedKeys(allFailedKeys)
}

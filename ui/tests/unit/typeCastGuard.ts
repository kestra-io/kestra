import {readFileSync, readdirSync} from "node:fs"
import {join, relative, sep} from "node:path"

const DOUBLE_CAST = /\bas\s+(unknown|any)\s+as\b/
const TEST_OR_STORY = /\.(spec|test|stories)\.[cm]?[jt]sx?$/
const SOURCE = /\.(vue|[cm]?[jt]sx?)$/
const SKIPPED_DIRS = new Set(["node_modules", "dist", "__tests__", "openapi"])

const sources = (dir: string): string[] =>
    readdirSync(dir, {withFileTypes: true}).flatMap((entry) => {
        const full = join(dir, entry.name)
        if (entry.isDirectory()) return SKIPPED_DIRS.has(entry.name) ? [] : sources(full)
        return SOURCE.test(entry.name) && !TEST_OR_STORY.test(entry.name) && !entry.name.endsWith(".d.ts") ? [full] : []
    })

export const findDoubleCasts = (base: string, dirs: string[]): string[] =>
    dirs.flatMap(sources).flatMap((file) =>
        readFileSync(file, "utf8")
            .split("\n")
            .flatMap((line, i) => (DOUBLE_CAST.test(line) ? [`${relative(base, file).split(sep).join("/")}:${i + 1}`] : [])),
    )

export const countByFile = (hits: string[]): Record<string, number> =>
    hits.reduce<Record<string, number>>((counts, hit) => {
        const file = hit.slice(0, hit.lastIndexOf(":"))
        counts[file] = (counts[file] ?? 0) + 1
        return counts
    }, {})

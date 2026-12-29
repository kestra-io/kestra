import {readFileSync, readdirSync} from "node:fs"
import {join, relative, sep} from "node:path"

const SUPPRESSION = /(?:eslint|oxlint|stylelint)-disable|@ts-(?:ignore|nocheck|expect-error)|design-system-disable-(?:next-line|start)/

const TEST_FILE = /\.(spec|test|stories)\.[jt]sx?$/

const sources = (dir: string): string[] =>
    readdirSync(dir, {withFileTypes: true}).flatMap((entry) => {
        const full = join(dir, entry.name)
        if (entry.isDirectory()) return sources(full)
        return /\.(vue|[jt]sx?|s?css)$/.test(entry.name) && !TEST_FILE.test(entry.name) ? [full] : []
    })

export const findSuppressions = (base: string, dirs: string[]): string[] =>
    dirs.flatMap(sources).flatMap((file) =>
        readFileSync(file, "utf8")
            .split("\n")
            .flatMap((line, i) => (SUPPRESSION.test(line) ? [`${relative(base, file).split(sep).join("/")}:${i + 1}`] : [])),
    )

import {readFileSync, readdirSync} from "node:fs"
import {join, relative, sep} from "node:path"

const KEL_CLASS = /(?<![\w-])kel-[a-z][\w-]*/

const COMMENT = /\/\*[\s\S]*?\*\/|<!--[\s\S]*?-->|^\s*\/\/.*$/gm

const blank = (text: string): string => text.replace(/[^\n]/g, "")

const sources = (dir: string): string[] =>
    readdirSync(dir, {withFileTypes: true}).flatMap((entry) => {
        const full = join(dir, entry.name)
        if (entry.isDirectory()) return sources(full)
        return /\.(vue|css|scss|ts|js)$/.test(entry.name) && !/\.(spec|test|stories)\.[jt]s$/.test(entry.name) ? [full] : []
    })

export const kelClassLines = (source: string): number[] =>
    source
        .replace(COMMENT, blank)
        .split("\n")
        .flatMap((line, i) => (KEL_CLASS.test(line) ? [i + 1] : []))

export const findKelClasses = (base: string, dirs: string[]): string[] =>
    dirs.flatMap(sources).flatMap((file) => {
        const path = relative(base, file).split(sep).join("/")
        return kelClassLines(readFileSync(file, "utf8")).map((line) => `${path}:${line}`)
    })

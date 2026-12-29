import {readFileSync, readdirSync} from "node:fs"
import {basename, join} from "node:path"

const files = (dir: string): string[] =>
    readdirSync(dir, {withFileTypes: true}).flatMap((entry) => {
        const full = join(dir, entry.name)
        if (entry.name === "node_modules") return []
        return entry.isDirectory() ? files(full) : [full]
    })

const mentions = (paths: string[]): Set<string> =>
    new Set(paths.flatMap((path) => readFileSync(path, "utf8").match(/\bKs[A-Z]\w*/g) ?? []))

export const uncoveredComponents = (roots: string[]) => {
    const all = roots.flatMap(files)
    const components = [...new Set(all.filter((path) => /\/components\/.*\/Ks\w+\.vue$/.test(path)).map((path) => basename(path, ".vue")))].sort()
    const storied = mentions(all.filter((path) => /\.stories\.[jt]sx?$/.test(path)))
    const tested = mentions(all.filter((path) => /\.(spec|test)\.[jt]sx?$/.test(path)))
    return {
        components,
        withoutStory: components.filter((name) => !storied.has(name)),
        withoutTest: components.filter((name) => !tested.has(name)),
    }
}

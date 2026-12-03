import fs from "node:fs"
import path from "node:path"
import {describe, expect, it, vi} from "vitest"
import config from "../tsdown.config"

vi.mock("tsdown", () => ({defineConfig: (userConfig: unknown) => userConfig}))

const pkg = JSON.parse(fs.readFileSync(path.resolve(__dirname, "../package.json"), "utf8")) as {exports: Record<string, string>}

describe("package exports", () => {
    // The published exports are generated from the build entries, so a subpath without one is dropped from the release.
    it("builds every script entry point the package exports", () => {
        const exported = Object.entries(pkg.exports)
            .filter(([, target]) => target.endsWith(".ts"))
            .map(([subpath, target]) => [subpath, target.replace(/^\.\//, "")])
        const built = Object.entries((config as {entry: Record<string, string>}).entry)
            .map(([name, file]) => [name === "index" ? "." : `./${name}`, file])

        expect(Object.fromEntries(built)).toEqual(Object.fromEntries(exported))
    })
})

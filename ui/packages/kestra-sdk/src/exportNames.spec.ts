/// <reference types="vite/client" />
import {describe, expect, it} from "vitest"

const modules = import.meta.glob<Record<string, unknown>>(["./generated/*.ts", "!./generated/kestra.schemas.ts", "!./generated/runtime.ts", "!./generated/index.ts", "!./generated/client-config.ts"], {eager: true})

describe("SDK contract", () => {
    it("keeps the operation names of every subpath", () => {
        const names = Object.fromEntries(
            Object.entries(modules).map(([file, exported]) => [file.replace("./generated/", "").replace(".ts", ""), Object.keys(exported).sort()]),
        )

        expect(names).toMatchSnapshot()
    })
})

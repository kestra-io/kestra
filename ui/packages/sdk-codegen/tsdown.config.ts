import {defineConfig} from "tsdown"

// Two entries for two environments: the Orval preset runs under Node during generation,
// the runtime runs in the browser. Node emits .mjs/.d.mts, browser emits .js/.d.ts.
export default defineConfig([
    {
        entry: {index: "src/index.ts"},
        platform: "node",
        format: ["esm"],
        dts: true,
        // Cleans dist once; the browser config below must not, or it would wipe this output.
        clean: true,
        deps: {
            neverBundle: [/^node:/, /^orval$/, /^@orval\//],
        },
    },
    {
        entry: {runtime: "src/runtime.ts"},
        platform: "browser",
        format: ["esm"],
        dts: true,
        clean: false,
    },
])

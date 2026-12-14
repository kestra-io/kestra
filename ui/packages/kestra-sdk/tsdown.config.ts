import {defineConfig} from "tsdown"
import {readdirSync} from "fs"
import {join} from "path"

// One bundle entry per generated tag file, so consumers can import `@kestra-io/kestra-sdk/executions`, `/flows`, ...
const NOT_AN_ENTRY = new Set(["index.ts", "kestra.schemas.ts", "runtime.ts", "client-config.ts"])
export const sdkEntries = Object.fromEntries(
    readdirSync(join(import.meta.dirname, "src/generated"))
        .filter(f => f.endsWith(".ts") && !NOT_AN_ENTRY.has(f))
        .map(f => [f.replace(/\.ts$/, ""), `src/generated/${f}`]),
)

export default defineConfig({
    platform: "browser",
    entry: {
        "index": "src/index.ts",
        "all": "src/all.ts",
        "client": "src/client.ts",
        ...sdkEntries,
    },
    format: ["esm"],
    // The runtime is inlined, so the SDK stays self-contained and sdk-codegen stays a devDependency.
    deps: {
        alwaysBundle: [/^@kestra-io\/sdk-codegen/],
    },
    dts: {
        // Use the tsc resolver so it honors tsconfig `moduleResolution: "bundler"` when resolving the
        // bundled runtime's types.
        resolver: "tsc",
        sourcemap: true,
    },
    sourcemap: "hidden",
    // Rewrites this package.json's `exports` map from the entries above on every build. The committed
    // map is regenerated (and committed) whenever the SDK is regenerated; a plain build is idempotent.
    exports: true,
    clean: true,
})

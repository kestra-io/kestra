import {registerHooks} from "node:module"

// Tools still on the TS 6 compiler API get @typescript/typescript6; TS 7.1 only exports `version` from its root.
// The root devDependency `@typescript/old` (same version as typescript, never 6) keeps TS 6 off `.bin/tsc`; drop it, this package and both scripts once tools support TS 7.
const url = import.meta.resolve("@typescript/typescript6")

registerHooks({
    resolve: (specifier, context, nextResolve) =>
        specifier === "typescript" ? {url, format: "commonjs", shortCircuit: true} : nextResolve(specifier, context),
})

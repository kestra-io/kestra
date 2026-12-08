import {defineConfig} from "tsdown"

export default defineConfig({
    entry: {
        index: "src/index.ts",
        "vue-flow-utils": "src/vue-flow-utils.ts",
        "flow-yaml-utils": "src/utils/flowYamlUtils.ts",
    },
    platform: "browser",
    exports: {
        enabled: "ci-only",
        customExports: {"./standalone.css": "./dist/standalone.css"},
    },
    copy: [{from: "src/standalone.css", to: "dist"}],
    fromVite: true,
    dts: {generator: "tsgo", tsgo: {runExternalCode: true}},
    deps: {
        neverBundle: ["@vue/reactivity"],
    },
})

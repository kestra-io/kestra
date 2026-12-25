import * as path from "node:path"
import {defineConfig} from "orval"
import {kestraContractClient} from "./contract"
import {transformKestraSpec} from "./transforms"

export interface KestraOrvalOptions {
    /** Absolute path of the OpenAPI spec. */
    specPath: string
    /** Absolute path of the directory the per-tag files are written to. It is emptied first. */
    outputDir: string
    /** Import specifier of the runtime, as the generated files will write it. */
    runtime?: string
    /** SDK-specific spec changes, applied in memory before the shared ones. */
    customizeSpec?: (document: Record<string, unknown>) => void
}

/** The Orval configuration every Kestra SDK is generated with: one file per tag under the SDK contract. */
export function defineKestraOrvalConfig({specPath, outputDir, runtime = "@kestra-io/sdk-codegen/runtime", customizeSpec}: KestraOrvalOptions) {
    return defineConfig({
        kestra: {
            input: {
                target: specPath,
                override: {
                    transformer: (spec) => transformKestraSpec(spec, customizeSpec),
                },
            },
            output: {
                mode: "tags",
                client: kestraContractClient({runtime, specPath}),
                headers: true,
                target: path.join(outputDir, "kestra.ts"),
                clean: true,
                urlEncodeParameters: true,
                override: {
                    useTypeOverInterfaces: true,
                    mutator: {path: runtime, name: "kestraFetch"},
                    paramsSerializer: {path: runtime, name: "kestraQuerySerializer"},
                    // Orval's encoder for a root-array multipart body references an undeclared variable.
                    formData: {path: runtime, name: "kestraFormData"},
                    fetch: {
                        includeHttpResponseReturnType: false,
                        runtimeImplementationStyle: "shared",
                    },
                },
            },
        },
    })
}

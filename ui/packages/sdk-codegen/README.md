# @kestra-io/sdk-codegen

The shared package behind every Kestra JS/TS SDK. It has two entry points, one per lifecycle:

| Import | Lifecycle | Contents |
|--------|-----------|----------|
| `@kestra-io/sdk-codegen` | generation time (`devDependency`) | `defineKestraOrvalConfig`, the [Orval](https://orval.dev) configuration that turns a Kestra OpenAPI spec into the SDK contract, plus the pieces it is made of (`kestraContractClient`, `contractName`, `transformKestraSpec`) |
| `@kestra-io/sdk-codegen/runtime` | bundled into each SDK | the fetch client the generated operations call: `createConfigureClient`, `client`, the QueryFilter query serializer, the multipart encoder, the stream envelope and the error types |

`orval` is a peer dependency pinned to an exact version: the builder rewrites the code Orval's own
fetch client emits, so a new Orval version is adopted here, with the export-name snapshots of every SDK
as the check.

## The SDK contract

Whatever the spec says, a generated SDK exposes:

- one module per API tag, plus `shared` (`OPENAPI_SPEC_HASH` and the tenant helpers) and `index` (every
  operation, for an `/all` entry);
- each operation as `name(parameters, options)`, resolving to the response body or throwing;
- `parameters` flat: path, query and header parameters and the body side by side, `tenant` optional and
  defaulting to the one `setSelectedTenant` holds;
- an operation without parameters as `name(options)`;
- names from `contractName`: the leading `get` is dropped, and an `operationId` Micronaut numbered
  (`get_1`) keeps its bare name in a `<tag>-admin` module.

A stream operation (`text/event-stream`) resolves to an async iterable of `{id?, event?, data}`, `data`
parsed as JSON when it is JSON. An event without `data`, such as Kestra's closing `id: end`, is yielded
too. Pass `{reconnect: false}` to own reconnection; otherwise the stream reconnects with `Last-Event-ID`.

## Generating an SDK

```ts
// orval.config.ts
import path from "node:path"
import {defineKestraOrvalConfig} from "@kestra-io/sdk-codegen"

export default defineKestraOrvalConfig({
    specPath: path.resolve(import.meta.dirname, "openapi.yml"),
    outputDir: path.resolve(import.meta.dirname, "src/generated"),
})
```

`customizeSpec(document)` changes the spec in memory before the shared transforms run; a checked-in
spec is never edited to get past the generator. `runtime` replaces the import specifier the generated
files use for the runtime, for an SDK that vendors it.

## Runtime

```ts
import {createConfigureClient} from "@kestra-io/sdk-codegen/runtime"

export const configureClient = createConfigureClient()

const client = configureClient({baseUrl: "https://kestra.example.com", headers: {Authorization: "Bearer ..."}})
client.interceptors.request.use((request) => request)
client.interceptors.response.use((response) => response)
client.interceptors.error.use((error) => error)
```

`configureClient` replaces the configuration, drops every interceptor and returns the one client of the
SDK build. A failed call throws a `KestraProblemError` when the server answered an RFC 9457 problem, and
an `Error` carrying `status` otherwise.

### Enterprise-only routes

`client-sdk` ships every operation, OSS and Enterprise alike, so a call to an Enterprise-only one
against an OSS server ends in a 404 that looks like a missing resource. Pass `createConfigureClient` an
`enterprise` argument to turn it into a typed error:

```ts
export const configureClient = createConfigureClient({
    // the method and the templated OpenAPI path, e.g. "/api/v1/{tenant}/audit-logs/search"
    matchRoute: (method, path) => ENTERPRISE_ONLY_ROUTES[`${method} ${path}`],
    docsUrl: (feature) => `https://kestra.io/docs/enterprise-edition/${feature}`,
    contactSalesUrl: (feature) => `https://kestra.io/contact-sales?feature=${feature}`,
})
```

The `X-Kestra-Edition` and `X-Kestra-Route-Matched` headers Kestra sets on every 404 decide which error
is thrown: `EnterpriseFeatureError` on an OSS server, `SdkVersionMismatchError` on an EE server that
does not know the route. A 404 with `X-Kestra-Route-Matched: true` is a real lookup miss and stays one.
`SdkVersionMismatchError` does not extend `EnterpriseFeatureError`, since the two call for opposite
advice. Building `ENTERPRISE_ONLY_ROUTES` is left to the SDK that needs it.

## Consumers

| Consumer | How it depends on this package |
|----------|-------------------------------|
| `@kestra-io/kestra-sdk` (OSS UI, this monorepo) | npm workspace |
| `@kestra-io/kestra-sdk` (EE UI, `kestra-ee`) | npm workspace pointing at this package |
| `client-sdk` | GitHub Release tarball URL |

## Releasing

The package is not published to npm. Bump `version` in a normal commit, then run the
[`publish-sdk-codegen.yml`](../../../.github/workflows/publish-sdk-codegen.yml) workflow. It type
checks, packs, and creates a GitHub Release with the tarball, which `client-sdk` pins by URL.

`dist/` is built by `tsdown` and git-ignored. There is no `prepare` script, which would run on every
`npm ci`; `prepublishOnly` builds it when packing, and `ui/scripts/ensure-sdk.mjs` builds it for the
workspace consumers.

## Development

```bash
npm run build
```

```bash
npm run check:types
```

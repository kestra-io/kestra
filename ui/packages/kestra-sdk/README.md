# @kestra-io/kestra-sdk (OSS)

The JS/TS client for the Kestra **OSS** API, generated from the backend's own OpenAPI spec and
living **in the same repo, on the same commit** as the backend it describes.

- **Generated from:** `io.kestra:webserver` → `./gradlew :webserver:generateOpenapiSpec` → `openapi.yml`
- **Generator:** [Orval](https://orval.dev) with its fetch client, configured by the shared
  [`@kestra-io/sdk-codegen`](../sdk-codegen) preset (tenant-aware, flat-parameter operations).
- **Committed:** the generated code under [`src/generated`](src/generated) **is checked into git**. This
  decouples the fast (npm) build from the Gradle/backend build — `npm run dev`, `build`, and
  `check:types` never need a Java toolchain.

The package keeps the name `@kestra-io/kestra-sdk` because that is the specifier plugins import to
reach the app's client (auth + routing).

## Entry points

| Import | Contents |
| --- | --- |
| `@kestra-io/kestra-sdk` | `useClient` / `configureClient` / `setMockClient`, and every generated **type** |
| `@kestra-io/kestra-sdk/<tag>` | the operations of one tag, e.g. `/flows`, `/executions` |
| `@kestra-io/kestra-sdk/all` | every operation at once — named exports, plus the namespace as `default` |
| `@kestra-io/kestra-sdk/client` | the configured `client`: its config, `buildUrl` and interceptors |
| `@kestra-io/kestra-sdk/shared` | `OPENAPI_SPEC_HASH` and the tenant helpers |

The root entry exports **no operations**: re-exporting the generated operations there put all of them
in the app's initial graph. Reach an operation through its tag, or through `/all` if one import is
preferable to several.

## Regenerating the SDK

Only needed when the OSS API changes. From `ui/`:

```bash
npm run generate:sdk
```

That is the **only** path that invokes Gradle. It: generates `openapi.yml` (Gradle) → hashes it and
compares against the `OPENAPI_SPEC_HASH` already committed in `src/generated/shared.ts` → if
they match, the committed SDK is already correct for the current spec and the rest is skipped; if
they differ, builds the shared preset → runs `orval` (generate + hash-stamp) →
bundles `dist/`. This makes `generate:sdk` cheap to run speculatively (e.g. after any backend change)
since a no-op spec diff short-circuits before the expensive steps. Commit the resulting
`src/generated/` changes (and the regenerated `package.json` `exports` map) when it does regenerate.

Everyday commands never regenerate: `ui/scripts/ensure-sdk.mjs` (the `predev` / `prebuild` /
`precheck:types` hook) only bundles the already-committed `src/generated` into `dist/` when `dist/` is
missing.

## Drift detection

The generated SDK exports `OPENAPI_SPEC_HASH` (`sha256(openapi.yml)[:16]`, stamped by the shared
preset at generation time — no external bin). Drift is caught **at dev time, not in CI**: on the
first `configureClient` call in a dev build, `dev-freshness.ts` fetches the backend's live spec,
hashes it the same way, and warns if the committed SDK is behind. The check is guarded by
`import.meta.env.DEV` + a dynamic import, so it is tree-shaken out of production builds entirely.

## Runtime

`src/index.ts` binds the shared `createConfigureClient()` from
`@kestra-io/sdk-codegen/runtime` (bundled into `dist/`, not a runtime dependency) and keeps the
app-only `useClient()` / `setMockClient()` — an axios-like facade over fetch that shares the same
interceptors, so existing `useClient().get/post(...)` call sites are unchanged. The EE SDK reuses
these by relative import.

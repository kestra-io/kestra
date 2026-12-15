# Kestra threat model

Kestra is an event-driven workflow orchestrator. This file mirrors `SECURITY.md` at the repository root and adds the detail the scanner needs. Where the two disagree, `SECURITY.md` wins.

## What this project does and where untrusted input enters

Flow authors write YAML flows whose tasks run scripts, commands and plugin code. Executing code written by someone who may create or edit a flow is the product, not a vulnerability.

Untrusted input enters through:

- The REST API and the Micronaut server (`webserver/`): every controller, filter and error handler, and the endpoints that are reachable without authentication (`@AnonymousAccess`).
- Webhook triggers (`/api/v1/main/executions/webhook/{namespace}/{id}/{key}`), which are authenticated only by a key in the URL.
- Flow inputs, trigger payloads and execution outputs, rendered with the Pebble templating engine (`core/.../runners/pebble/`).
- Files: uploaded inputs, internal storage (`storage-local/`, `core/.../storages/`) and namespace files. Paths, URIs and archives are all attacker-shaped.
- The plugin loader and downloader (`core/.../plugins/`).
- Authentication: the basic-auth filter (`webserver/.../filter/AuthenticationFilter.java`, `BasicAuthService`) and the CSRF filter.
- The web UI (`ui/`): rendering of flow, execution, log and output data.
- Server-side HTTP made on behalf of a user (the `http()` Pebble function, plugin HTTP clients, webhook and notification calls).

## Who is trusted

- Anonymous: anyone who can reach the server. They may hit only the endpoints marked anonymous (login, config, health, a webhook with its key).
- Authenticated user: in OSS this is the configured basic-auth user, who is an administrator. OSS has no RBAC and no multi-tenancy: tenant, user and role checks belong to the Enterprise Edition, which is not in this repository.
- Flow author: can run arbitrary code on the worker. Everything a flow author can do through a task is out of scope.
- Operator: whoever sets the configuration, the database and the host. Trusted.

## Components that matter most / least

Most:

- `webserver/`: authentication and CSRF filters, routing and anonymous endpoints, input validation, error responses that leak data.
- Pebble rendering and its restrictions (`ProtectedVariables`, `RenderLimits`, the allowed functions, filters and tests): a template must not reach the Java runtime, the file system, environment variables or secrets it was not given.
- Storage and file paths: path traversal, absolute or `..` paths, symlinks and archive extraction (`storage-local/`, namespace files, `LocalStorage`).
- Server-side requests triggered by a non-author: SSRF through the API, webhooks and metadata fetches.
- Secret handling: secrets must not appear in logs, API responses, execution outputs or error messages shown to anyone without access.
- Plugin loading and download: integrity checks, repository handling, classloading.
- The UI: stored or reflected XSS, unsafe HTML or Markdown rendering, open redirects.
- Deserialization and YAML parsing of data that comes from the API (flows, inputs, executions).

Less: `executor/`, `scheduler/`, `worker/`, `queue*/`, `jdbc*/` and the repositories. They are reachable mainly through flows, or by someone who already controls the database or the host.

Out of scope: tests and fixtures, `e2e*/`, `jmh-benchmarks/`, `charts/`, `docker/`, `build/`, `node_modules/`, generated code, and the plugins (separate repositories under `kestra-io/plugin-*`).

## How to exercise it

The scanner environment has no network.

- Run a server: `kestra-app start` starts `server local` (H2 database, local storage) on `http://localhost:8080` with basic auth `admin@kestra.io` / `Admin1234!`. `kestra-app stop` and `kestra-app status` do the rest. The server log is `/tmp/kestra-app.log`. Use it for any reproducer that needs a running instance, as `SECURITY.md` requires.
- The server comes from the published `develop` image, not from `/src`. If a finding depends on a commit newer than that image, run it from the source: `./gradlew --offline writeExecutableJar` and start the file it writes (see `executableDir` in `build.gradle`).
- Tests: `./gradlew --offline :<module>:test --tests '<class>'`, for example `:webserver:test`, `:core:test`, `:storage-local:test`. Run only the tests you need: the full suite takes hours. Webserver tests start an embedded server.
- The UI is source only: `ui/node_modules` is not installed.

## How you rate severity

Report only findings that a stated attacker can demonstrate against a running instance.

- Critical: unauthenticated RCE, authentication bypass, or reading or writing secrets or storage without credentials.
- High: a non-author causing code execution or arbitrary file read or write outside internal storage; SSRF from an unauthenticated or low-privilege position that reaches internal services; secrets exposed to someone who should not see them; a Pebble sandbox escape that reaches the host from a template a non-author can influence.
- Medium: stored XSS in the UI, path traversal limited to internal storage, information disclosure of non-secret internal data, a denial of service from a single small unauthenticated request.
- Low: hardening gaps with no demonstrated impact.

Confidence, from 1 to 5: 5 is a reproduction that ran against `kestra-app`. 3 is a test or reasoning that shows the path but was not run end to end. 1 is a code reading only. State the confidence on every report.

## Anything to leave alone

- Code or commands run by a flow, a task or a plugin, when the attacker needs permission to create or edit that flow.
- Data the attacker's role already reaches through another path.
- Insecure settings chosen by an administrator, and anything that needs a compromised host, database or internal storage.
- Denial of service that needs authenticated, legitimate use at a scale an administrator would see, such as large executions, many flows or big inputs.
- A check that looks missing in one place but is enforced in another layer, unless the exploit works end to end.
- Findings in third-party dependencies without a demonstrated path through Kestra code.
- Anything that exists only in the Enterprise Edition.

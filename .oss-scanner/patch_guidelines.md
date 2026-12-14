# How we would like patches made

## Size and scope of a fix

- Fix the root cause where the check belongs: the filter, the shared service or the helper. Do not patch only the reported call site.
- When sibling routes or code paths miss the same check, fix them in the same patch.
- Reuse the existing controls in the module before writing a new one.
- Do not refactor, rename or reformat unrelated code. Do not add a dependency.
- Do not add a rate limit or a log line as the fix when a missing check is the cause.
- Keep build outputs out of the patch: `build/`, `.gradle/`, `ui/node_modules/`.

## Code style

- Follow the surrounding code and `AGENTS.md` at the repository root.
- Java: no new comments unless the reason is not obvious from the code. Do not describe the vulnerability or the report in a comment.
- Do not add an author tag or an AI attribution to source files.

## Tests

- Add a regression test that fails before the fix and passes after it, in the nearest existing test class of the module.
- Drive the public interface (the HTTP route, the flow, the Pebble expression) and assert what a caller sees.
- Run only the touched test class: `./gradlew --offline :<module>:test --tests '<class>'`.

## Branch and commit message

- Against the `develop` branch, one fix per patch.
- Conventional commit subject, lowercase, under 72 characters, for example `fix(webserver): reject traversal in namespace file paths`.
- Keep the subject and body neutral. Do not put exploit details in the commit message.

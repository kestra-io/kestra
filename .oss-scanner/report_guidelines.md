# How we would like reports written

## Layout and length

- One or two pages per report.
- Sections, in order: Summary, Severity and confidence, Attacker position, Affected code, Reproduction, Impact, Suggested fix.
- Summary: two or three sentences saying what an attacker can do and through which entry point.

## What every report should state

- The commit of `develop` that the finding applies to.
- The attacker's starting position: unauthenticated, the basic-auth user, a webhook key holder, or someone on the same network.
- The entry point: HTTP method and route, webhook, flow input, or file.
- A reproduction a maintainer can run as is, against a Kestra instance they start themselves: exact `curl` requests or flow YAML, with the expected and the observed result. `kestra-app start` is the quickest way in the scanner image.
- Whether the reproduction ran. If it did not run, say the finding comes from reading the source.
- A confidence from 1 to 5, on the scale in the threat model, and what is missing when it is below 5.
- The configuration the exploit needs, when it differs from the defaults.
- For a defense-in-depth finding, the control that still stops the loss.

## Style

- One root cause per report. List every affected route.
- Title starts with the area in brackets, for example `[webserver] ...`, `[pebble] ...`, `[storage] ...`.
- Plain, factual language for a security-literate reader. Do not explain common vulnerability classes.
- Say clearly when the impact is inferred and not demonstrated.
- Code, requests and stack traces in code blocks, trimmed to the frames inside this repository.
- Use invented identifiers, `example.com` hosts and obviously fake tokens.

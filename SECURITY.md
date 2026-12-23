# Security Policy

## Supported Versions

We provide security updates for:

- The `latest` release
- All actively supported LTS versions (see [release policy](https://kestra.io/docs/releases) for the current list)

Unsupported versions won't receive patches, please upgrade to a supported one before reporting an issue tied to it.

## Reporting a Vulnerability

Please report security vulnerabilities through **GitHub Security Advisories**, not public issues or PRs:

👉 [Report a vulnerability](https://github.com/kestra-io/kestra/security/advisories/new)

This opens a private draft advisory visible only to maintainers, so details stay confidential until we're ready to disclose.

If you're unable to use GitHub for any reason, you can email us instead at **security@kestra.io**, but the GitHub flow is preferred since it keeps everything in one place.

### What to include

Every report must demonstrate the vulnerability against a running Kestra instance. Pointing at a line of code and explaining why it looks unsafe is not enough: Kestra has several layers (authentication filters, RBAC, tenant isolation, input validation, storage guards) and a check that seems to be missing in one place is often enforced in another.

- **A working exploit.** The exact requests, flow YAML or script an attacker would use, run against a Kestra instance you started yourself, with the output that proves it worked (the leaked data, the file written, the action performed without permission). A `curl` sequence or a small script is ideal.
- **The attacker's starting point.** Who the attacker is (unauthenticated, a user with a given role or permission, a flow author, someone on the same network) and what they gain that their access did not already give them.
- **The setup you tested on.** Kestra version or commit, edition (OSS or Enterprise), deployment mode, and any non-default configuration the exploit relies on.
- **The impact**, in concrete terms, and your severity assessment if you have one (a CVSS vector is welcome but not required).

Source references are welcome as supporting material, next to the exploit, not in place of it.

### What is not a vulnerability

Kestra is an orchestrator: running code written by flow authors is what it is built to do. The following are expected behavior and will be closed:

- Code, scripts or commands executed by a flow, a task or a plugin, when the attacker needs permission to create or edit that flow.
- Access to data that the attacker's role already grants through another path (for example reading a file through a flow task when the same user could read it with the API).
- Issues that require an administrator to set an insecure configuration, or that require an already compromised host, database or internal storage.
- Denial of service that requires authenticated, legitimate use of a feature at a scale an administrator would see and stop (large executions, many flows, big inputs), unless a single small request causes it.
- Missing security headers, banner or version disclosure, and other findings from automated scanners without a demonstrated impact.

### Reports we will close without investigation

We read every report, but we will close a report without further analysis when it:

- describes a vulnerability found by reading the source code, without a reproduction against a running instance;
- only reproduces in a unit test, a modified build or by calling internal classes directly, rather than through a path an attacker can reach (the API, the UI, a flow definition, a webhook);
- was produced by an automated tool or an AI assistant and was not validated by its submitter.

If your report was closed for one of these reasons and you can then demonstrate the issue, reply on the advisory with the exploit and we will reopen it.

### Guidelines

- Please don't disclose the issue publicly (blog, social media, public issue, etc.) until we've published the advisory or given you the go-ahead.
- Give us a reasonable amount of time to investigate and patch before disclosure. We aim to move fast, see our commitment below.
- If you have reproduced a behavior but are not sure whether it is a security issue, report it privately anyway, we'd rather triage a false positive than miss a real one.

## Our Commitment

- We'll acknowledge new reports within **2 business days**.
- We'll keep you updated as we validate, fix, and prepare a release.
- Once a fix is released, we coordinate disclosure with you: affected customers are notified directly before the advisory goes public, and we credit you in the published advisory (or keep you anonymous, your call).

## Acknowledgments

We're happy to publicly credit anyone who reports a vulnerability responsibly, in the advisory itself and/or release notes. Let us know in your report if you'd prefer to stay anonymous instead.

Thanks for helping keep Kestra secure.
# Getting Support for Triumph Test Gate

Triumph Test Gate is free, Apache License 2.0 open-source software. It has no release yet.

- **A red gate or a failed recording:** start with [troubleshooting](../docs-site/modules/ROOT/pages/troubleshooting.adoc). It leads from the message in the build output to the cause.
- **Everything runs although you expected a scoped run:** see [escalations](../docs-site/modules/ROOT/pages/escalations.adoc).
- **Other documentation:** [docs-site](../docs-site/modules/ROOT/pages/index.adoc), in particular [getting started](../docs-site/modules/ROOT/pages/getting-started.adoc) and [known limitations](../docs-site/modules/ROOT/pages/known-limitations.adoc).
- **Bug reports and feature requests:** [GitHub Issues](https://github.com/TriumphInteractive/triumph-test-gate/issues). A test that should have been selected and was not is always a bug, unless it is a documented limitation. Attach the build output from `> Task :testGatePlan` on, `build/test-gate/selection.json`, and `build/test-gate/receipt.json`, and after a tripped kill-switch `.test-gate/killswitch.json`. Read each file and the output first: they contain class names, file paths, and commit ids of your project, and they can contain values of system properties that the gate compares. Don't attach the whole directory, which also has the graph of all your classes.
- **Security vulnerabilities:** report privately through [GitHub Security Advisories](https://github.com/TriumphInteractive/triumph-test-gate/security/advisories/new). See [SECURITY.md](../SECURITY.md).

Community support has no response time guarantee. For commercial support, use the [Triumph Interactive contact page](https://www.triumphinteractive.com/contact).

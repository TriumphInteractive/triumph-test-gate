# GitHub Copilot Repository Instructions

Read and follow [AGENTS.md](../AGENTS.md), [docs/CONTRACTS.md](../docs/CONTRACTS.md), and [CONTRIBUTING.md](../CONTRIBUTING.md) before making changes.

- Anything uncertain escalates to a full run. Never skip a test silently.
- Production configurations and archives stay identical with and without the plugin.
- Every fix needs a test that fails before it and passes after it, with real inputs instead of mocks of our own types.
- Never use em dashes or en dashes. Use hyphens, colons, commas, or parentheses.
- Never claim more than what a test in this repository proves.
- Never commit local absolute paths, credentials, or private data.

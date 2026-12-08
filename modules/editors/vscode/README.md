# Salad for VS Code

Open a Scala file in a trusted workspace. The extension starts `salad format --lsp` and `salad lint --lsp`. Both servers use the current buffer. Lint diagnostics appear in Problems as you edit, without saving.

Choose **Format Document With... → Salad** to format the current buffer. To format on save, select `lqhuang.salad` as your Scala default formatter and enable `editor.formatOnSave`.

Each workspace folder uses its own `salad.json`. Standalone files use `salad.json` in their parent directory. The servers read this file at startup. After changing it, run **Developer: Reload Window** to apply the new configuration.

The extension needs a Salad binary that supports `--lsp`. On first use, the installed extension downloads a native binary for the extension host from `lqhuang/salad`. Set `salad.downloadChannel` to `stable` (default) or `beta` (includes prereleases). Use **Salad: Update Binary** to refresh the cached copy and restart the servers. If your release channel has no compatible binary, install or build Salad locally.

**Local binary:** Set `salad.useBundledArtifact` to `false` in user or remote user settings. Only then does `salad.executablePath` apply: give an absolute path on the extension host, or leave it empty to search `PATH`. Local mode never downloads an executable.

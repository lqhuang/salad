# Salad for VS Code

Open a Scala file in a trusted workspace. Choose **Format Document With... -> Salad** to format the current buffer. To format on save, select `lqhuang.salad` as your Scala default formatter and enable `editor.formatOnSave`. Lint diagnostics appear in Problems on open and save. Each workspace folder uses its own `salad.json`; standalone files use their parent directory.

The installed extension downloads a native binary for the extension host from `lqhuang/salad` on first use. Set `salad.downloadChannel` to `stable` (default) or `beta` (includes prereleases). Use **Salad: Update Binary** to refresh the cached copy. Until matching release assets exist, install or build Salad locally.

**Local binary:** Set `salad.useBundledArtifact` to `false` in user or remote user settings. Only then does `salad.executablePath` apply: give an absolute path on the extension host, or leave it empty to search `PATH`. Local mode never downloads an executable.

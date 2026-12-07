# Salad

Salad formats and lints Scala 3 using tree-sitter, without compiling user code or resolving types and symbols. The formatter uses indentation (default) or braces. Both profiles keep `def answer = 42` bare and use Scala 3 control-flow keywords: `if ready then` and `while ready do`.

## Build and run

The four Mill modules live under `modules/salad/`, with matching Scala packages under `salad.*`.

- `core` loads the Scala grammar
- `formatter` and `linter` each depend on `core`
- `cli` combines both commands.

From this checkout, run `./mill 'modules.salad.__.test'` for all JVM tests (requires a C compiler `cc`, or `CC` from host to compile the pinned `tree-sitter-scala` 0.26.13 grammar). Run `./mill modules.salad.cli.nativeImage` to build the native CLI. Mill downloads GraalVM 25 and builds for this machine's CPU (`-march=native`). The executable is `out/modules/salad/cli/nativeImage.dest/native-executable`, the examples below call it `salad`.

```sh
salad fmt --check src/      # report files that would change
salad fmt src/              # rewrite changed .scala files
salad fmt - < Example.scala # read stdin, write stdout
```

With no paths, `fmt` scans the current directory recursively. Limit the path to your source tree to avoid including generated or vendored Scala files. Exit status 0 means success, 1 means `--check` found changes, and 2 means a configuration, parsing, formatting, or I/O error. Salad checks all inputs before starting any writes. File replacements are atomic, not a transaction across files.

## Connect an editor over LSP

Use the same native executable as a Language Server Protocol (LSP) server. Configure your editor to launch either or both commands for the `scala` language ID, each with its own standard input and output:

```sh
salad format --lsp   # whole-document formatting (salad fmt --lsp also works)
salad lint --lsp     # lint diagnostics on open and change
```

Both servers use the open buffer, including unsaved edits. The formatter returns an edit only when the text changes. The linter replaces its diagnostics on each change and clears them on close. Neither server writes source files or applies lint fixes.

Start each process in the project directory that contains `salad.json`, or pass `--config path`. Each process reads its configuration once at startup. Restart it after changing the configuration. Do not pass file paths, `-`, or batch flags such as `--check` and `--fix` with `--lsp`. The editor sends full document text over the protocol, and positions count UTF-16 units.

## Choose a profile

Place `salad.json` in the current working directory or pass `--config path`. Formatting settings are `profile` (`indentation` or `braces`) and `indentWidth` (2 or 4 spaces, default 2). Linter settings belong under `lint`.

```json
{ "profile": "braces", "indentWidth": 4 }
```

## Lint and apply conservative fixes

The recommended pipeline formats first, then applies lint fixes:

```sh
salad fmt src/ && salad lint --fix src/
salad lint src/                    # lints only, never formats
salad lint --fail-on-warning src/  # fail on warnings as well as errors
salad lint --format json src/      # JSON diagnostic array on stdout
```

Without paths, lint recursively scans the working directory. Paths are deduplicated and symlinks are not followed. Limit scans to source directories to avoid generated or vendored files. Lint parses independently: a formatter's unsupported conversion does not necessarily prevent linting that file.

The two default rules are `RedundantFinalObject` and `RedundantCaseClassVal`, both warnings with safe fixes. The latter only removes an unannotated, unmodified `val` from the first case-class parameter list. All other policies and approximate rules require explicit opt-in. No approximate rule can fix code, even when enabled at error severity.

```json
{
  "profile": "indentation",
  "lint": {
    "rules": {
      "NoNull": "error",
      "NoVar": "warning",
      "PartialGet": "warning",
      "RedundantFinalObject": "off",
      "ParameterNumber": { "severity": "warning", "options": { "maximum": 6 } },
      "ForbiddenImport": {
        "severity": "error",
        "options": { "prefixes": ["sun"] }
      }
    }
  }
}
```

A string setting is `error`, `warning`, or `off`. An object accepts `severity` (default `error` when explicitly configured) and `options`. Omitted rules retain their defaults. Unknown IDs, settings, and options are errors, including options on disabled rules. Both commands validate the shared configuration.

Suppress explicit rules with a reason:

```scala
// salad:ignore-file NoVar -- mutable test fixtures

// salad:ignore NoNull,PartialGet -- external API contract checked by the caller
def adapt() = external.getOrElse(null)
```

`ignore` covers the next named syntax node and its descendants, not the enclosing scope or following siblings. Stacked directives apply to the same next node. `ignore-file` must precede the first code node. Line and block comments are supported. Invalid directives, unknown IDs, missing reasons, and missing targets fail the command. There is no blanket suppression or disable/enable region. File-level metrics need file-wide suppression.

Exit status is 0 without remaining errors, 1 for remaining errors (or warnings with `--fail-on-warning`), and 2 for configuration, parsing, fix validation, or I/O failures. `--fix` reports remaining findings at their updated locations. Before writes, Salad validates every input and proposed output, rejects overlapping fixes, reparses, and checks fix stability. A parse failure blocks all writes. File replacements are atomic individually, not across the batch, a later write-time I/O failure can leave earlier files updated.

Text and JSON diagnostics go to stdout, operational errors go to stderr. JSON includes path, rule ID, severity, message, approximation flag, source range, and an optional edit. Lines and columns are one-based, columns and edit offsets count UTF-8 bytes. Ranges have exclusive ends. Output is sorted by file, starting byte, rule ID, and ending byte.

`lint -` reads stdin and prints diagnostics. `lint --fix -` writes corrected source to stdout and remaining text diagnostics to stderr, it cannot be combined with `--format json`.

## MVP limits

Salad handles class, trait, object, and method bodies, `if`/`else`, `while`, `match` cases, and `for` comprehensions. This is a block formatter, not a line-wrapping or import-sorting tool. Some valid programs still require an unsupported conversion, such as a braced lambda argument in the indentation profile. Salad reports the location instead of partially rewriting the file. It reparses proposed output and checks that formatting it again is stable. These checks do not replace the Scala compiler or the project's tests.

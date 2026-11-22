# Salad

Salad formats Scala 3 blocks using indentation (default) or braces. Both profiles keep `def answer = 42` bare and use Scala 3 control-flow keywords: `if ready then` and `while ready do`.

## Build and run

From this checkout, run `./mill salad.test` for the JVM tests. Set `JAVA_HOME` to a GraalVM 25 installation and run `./build-native.sh`. The executable is `out/native/salad`.

```sh
out/native/salad fmt --check src/      # report files that would change
out/native/salad fmt src/              # rewrite changed .scala files
out/native/salad fmt - < Example.scala # read stdin, write stdout
```

With no paths, `fmt` scans the current directory recursively. Limit the path to your source tree to avoid including generated or vendored Scala files. Exit status 0 means success, 1 means `--check` found changes, and 2 means a configuration, parsing, formatting, or I/O error. Salad checks all inputs before starting any writes; file replacements are atomic, not a transaction across files.

## Choose a profile

Place `salad.json` in the current working directory or pass `--config path`. The only settings are `profile` (`indentation` or `braces`) and `indentWidth` (2 or 4 spaces, default 2).

```json
{"profile": "braces", "indentWidth": 4}
```

## MVP limits

Salad handles class, trait, object, and method bodies, `if`/`else`, `while`, `match` cases, and `for` comprehensions. This is a block formatter, not a line-wrapping or import-sorting tool. Some valid programs still require an unsupported conversion, such as a braced lambda argument in the indentation profile. Salad reports the location instead of partially rewriting the file. It reparses proposed output and checks that formatting it again is stable. These checks do not replace the Scala compiler or the project's tests.

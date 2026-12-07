package salad.cli

import salad.formatter.{Formatter, Profile}
import salad.linter.{LintConfig, Linter, Severity}

import java.io.{IOException, InputStream, PrintStream}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, NoSuchFileException, Path}
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.{ATOMIC_MOVE, REPLACE_EXISTING}
import java.nio.file.attribute.{BasicFileAttributes, PosixFileAttributeView}
import scala.jdk.CollectionConverters.*
import scala.util.Using

object Main {
  private val commands = Set("fmt", "format", "lint")
  private val usage = "Usage: salad fmt [--check] [--config path] [paths or -]\n" +
    "       salad lint [--fix] [--fail-on-warning] [--format text|json] [--config path] [paths or -]\n" +
    "       salad format --lsp [--config path]\n" +
    "       salad lint --lsp [--config path]\n" +
    "fmt and format are aliases."
  private[cli] case class Layout(profile: Profile, indentWidth: Int, lint: LintConfig)

  def main(args: Array[String]): Unit = {
    val status = run(args.toIndexedSeq, Path.of("").toAbsolutePath.normalize(), System.in, System.out, System.err)
    if (status != 0) sys.exit(status)
  }

  private[salad] def run(args: Seq[String], cwd: Path, in: InputStream, out: PrintStream, err: PrintStream): Int =
    try {
      if (args == Seq("--help") || (args.headOption.exists(commands) && args.tail == Seq("--help"))) {
        out.println(usage)
        return 0
      }
      if (!args.headOption.exists(commands)) throw new IllegalArgumentException(usage)
      val lint = args.head == "lint"
      var lsp = false
      var check = false
      var fix = false
      var failOnWarning = false
      var outputFormat = Option.empty[String]
      var config = Option.empty[Path]
      val inputs = Vector.newBuilder[String]
      var rest = args.tail.toList
      var options = true
      while (rest.nonEmpty) {
        rest match {
          case "--lsp" :: tail if options =>
            lsp = true
            rest = tail
          case "--check" :: tail if options && !lint =>
            check = true
            rest = tail
          case "--fix" :: tail if options && lint =>
            fix = true
            rest = tail
          case "--fail-on-warning" :: tail if options && lint =>
            failOnWarning = true
            rest = tail
          case "--format" :: format :: tail if options && lint && Set("text", "json")(format) =>
            outputFormat = Some(format)
            rest = tail
          case "--format" :: _ if options && lint =>
            throw new IllegalArgumentException("--format requires text or json")
          case "--config" :: path :: tail if options && !path.startsWith("-") && config.isEmpty =>
            config = Some(cwd.resolve(path))
            rest = tail
          case "--config" :: _ if options =>
            throw new IllegalArgumentException("--config requires one path and can only be used once")
          case "--" :: tail if options =>
            options = false
            rest = tail
          case arg :: _ if options && arg.startsWith("-") && arg != "-" =>
            throw new IllegalArgumentException(s"unknown option: $arg")
          case arg :: tail =>
            inputs += arg
            rest = tail
          case Nil => ()
        }
      }

      val paths = inputs.result()
      if (lsp && (paths.nonEmpty || check || fix || failOnWarning || outputFormat.nonEmpty))
        throw new IllegalArgumentException("--lsp accepts only --config path, not batch options or input paths")
      if (paths.contains("-") && paths != Vector("-"))
        throw new IllegalArgumentException("stdin (-) cannot be combined with other inputs")
      val layout = readLayout(config.getOrElse(cwd.resolve("salad.json")), optional = config.isEmpty)

      if (lsp) return SaladLanguageServer.run(lint, layout, in, out)
      if (lint) return runLint(paths, cwd, in, out, err, layout.lint, fix, failOnWarning, outputFormat.getOrElse("text"))

      if (paths == Vector("-")) {
        val source = at("<stdin>")(UTF_8.newDecoder().decode(ByteBuffer.wrap(in.readAllBytes())).toString)
        val formatted = format("<stdin>", source, layout)
        if (!check) out.write(formatted.getBytes(UTF_8))
        if (check && formatted != source) {
          err.println("<stdin>: needs formatting")
          1
        } else 0
      } else {
        val changed = (if (paths.isEmpty) Vector(".") else paths)
          .flatMap(path => scalaFiles(cwd.resolve(path).normalize()))
          .distinct
          .sortBy(_.toString)
          .flatMap { path =>
            val label = if (path.startsWith(cwd)) cwd.relativize(path).toString else path.toString
            val source = at(label)(Files.readString(path, UTF_8))
            val formatted = format(label, source, layout)
            Option.when(formatted != source)((path, label, formatted))
          }
        if (check) {
          changed.foreach { case (_, label, _) => err.println(s"$label: needs formatting") }
          if (changed.nonEmpty) 1 else 0
        } else {
          changed.foreach { case (path, label, formatted) => at(label)(replace(path, formatted)) }
          0
        }
      }
    } catch {
      case e: (IllegalArgumentException | IOException | java.io.UncheckedIOException) =>
        err.println(s"salad: ${e.getMessage}")
        2
    }

  private def readLayout(path: Path, optional: Boolean): Layout = at(path.toString) {
    val json = try Some(Files.readString(path, UTF_8))
    catch { case _: NoSuchFileException if optional && Files.notExists(path, NOFOLLOW_LINKS) => None }
    val value = try json.fold[ujson.Value](ujson.Obj())(text => ujson.read(text, trace = false))
    catch { case e: ujson.ParsingFailedException => throw new IllegalArgumentException(s"invalid JSON: ${e.getMessage}") }
    value match {
      case obj: ujson.Obj =>
        obj.value.keysIterator.find(key => !Set("profile", "indentWidth", "lint")(key)).foreach { key =>
          throw new IllegalArgumentException(s"unknown config key: $key")
        }
        val profile = obj.value.get("profile") match {
          case None | Some(ujson.Str("indentation")) => Profile.Indentation
          case Some(ujson.Str("braces")) => Profile.Braces
          case _ => throw new IllegalArgumentException("profile must be \"braces\" or \"indentation\"")
        }
        val indentWidth = obj.value.get("indentWidth") match {
          case None | Some(ujson.Num(2)) => 2
          case Some(ujson.Num(4)) => 4
          case _ => throw new IllegalArgumentException("indentWidth must be 2 or 4")
        }
        Layout(profile, indentWidth, LintConfig.fromJson(obj.value.getOrElse("lint", ujson.Obj())))
      case _ => throw new IllegalArgumentException("expected a JSON object")
    }
  }

  private def runLint(paths: Vector[String], cwd: Path, in: InputStream, out: PrintStream, err: PrintStream,
      config: LintConfig, fix: Boolean, failOnWarning: Boolean, outputFormat: String): Int = {
    val stdin = paths == Vector("-")
    require(!(stdin && fix && outputFormat == "json"), "--fix - cannot be combined with --format json")
    val inputs = if (stdin) {
      Vector((Option.empty[Path], "<stdin>", at("<stdin>")(UTF_8.newDecoder().decode(ByteBuffer.wrap(in.readAllBytes())).toString)))
    } else {
      (if (paths.isEmpty) Vector(".") else paths).flatMap(p => scalaFiles(cwd.resolve(p).normalize()))
        .distinct.sortBy(_.toString).map { path =>
          val label = if (path.startsWith(cwd)) cwd.relativize(path).toString else path.toString
          (Some(path), label, at(label)(Files.readString(path, UTF_8)))
        }
    }
    // Analyze every input and proposed output before the first write.
    val results = inputs.map { (path, label, source) =>
      val result = at(label)(Linter.lint(source, config, fix))
      (path, label, source, result)
    }
    if (fix) results.foreach { (path, label, source, result) =>
      path match {
        case Some(p) if result.source != source => at(label)(replace(p, result.source))
        case None => out.write(result.source.getBytes(UTF_8))
        case _ => ()
      }
    }
    val diagnostics = results.flatMap((_, label, _, result) => result.diagnostics.map(label -> _))
    if (outputFormat == "json") {
      out.println(ujson.write(ujson.Arr.from(diagnostics.map { (path, d) =>
        ujson.Obj("path" -> path, "ruleId" -> d.ruleId, "severity" -> d.severity.label, "message" -> d.message,
          "line" -> d.line, "column" -> d.column, "endLine" -> d.endLine, "endColumn" -> d.endColumn,
          "startByte" -> d.startByte, "endByte" -> d.endByte, "approximate" -> d.approximate,
          "fix" -> d.fix.fold[ujson.Value](ujson.Null)(e => ujson.Obj(
            "startByte" -> e.startByte, "endByte" -> e.endByte, "replacement" -> e.replacement)))
      })))
    } else {
      val stream = if (stdin && fix) err else out
      diagnostics.foreach { (path, d) =>
        stream.println(s"$path:${d.line}:${d.column}: ${d.severity.label} ${d.ruleId}: ${d.message}")
      }
    }
    if (diagnostics.exists((_, d) => d.severity == Severity.Error || failOnWarning)) 1 else 0
  }

  private def scalaFiles(path: Path): Vector[Path] = {
    val attrs = Files.readAttributes(path, classOf[BasicFileAttributes], NOFOLLOW_LINKS)
    if (attrs.isDirectory) {
      Using.resource(Files.walk(path)) { entries =>
        entries.iterator().asScala
          .filter(p => p.getFileName.toString.endsWith(".scala") && Files.isRegularFile(p, NOFOLLOW_LINKS))
          .toVector
      }
    } else if (attrs.isRegularFile && path.getFileName.toString.endsWith(".scala")) Vector(path)
    else throw new IllegalArgumentException(s"$path: expected a regular .scala file or directory")
  }

  private def format(label: String, source: String, layout: Layout): String =
    try Formatter.format(source, layout.profile, layout.indentWidth)
    catch { case e: IllegalArgumentException => throw new IllegalArgumentException(s"$label:${e.getMessage}", e) }

  private def at[A](label: String)(body: => A): A =
    try body
    catch {
      case e: (IOException | IllegalArgumentException) =>
        throw new IllegalArgumentException(s"$label: ${e.getMessage}", e)
    }

  private def replace(path: Path, formatted: String): Unit = {
    val tmp = Files.createTempFile(path.getParent, ".salad-", ".tmp")
    try {
      Files.writeString(tmp, formatted, UTF_8)
      val posix = Files.getFileAttributeView(path, classOf[PosixFileAttributeView], NOFOLLOW_LINKS)
      if (posix != null) Files.setPosixFilePermissions(tmp, posix.readAttributes().permissions())
      Files.move(tmp, path, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally Files.deleteIfExists(tmp)
  }
}

package salad.cli

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import utest.*

object LintCliTests extends TestSuite:
  private def fixture(test: Path => Unit): Unit =
    val cwd = Files.createTempDirectory("salad-lint-test-")
    try test(cwd)
    finally Using.resource(Files.walk(cwd)) { paths =>
      paths.iterator().asScala.toVector.reverse.foreach(Files.delete)
    }

  private def run(cwd: Path, args: Seq[String], source: String = ""): (Int, String, String) =
    val out = new ByteArrayOutputStream
    val err = new ByteArrayOutputStream
    val status = Main.run(args, cwd, new ByteArrayInputStream(source.getBytes(UTF_8)),
      new PrintStream(out, false, UTF_8), new PrintStream(err, false, UTF_8))
    (status, out.toString(UTF_8), err.toString(UTF_8))

  val tests = Tests {
    test("LSP mode rejects batch inputs and never writes files") {
      fixture { cwd =>
        val source = "final object A { val x = 1 }\n"
        val file = Files.writeString(cwd.resolve("A.scala"), source)
        assert(run(cwd, Seq("format", "-"), source) == run(cwd, Seq("fmt", "-"), source))
        for args <- Seq(Seq("fmt", "--lsp", "--check"), Seq("format", "--lsp", "A.scala"),
            Seq("lint", "--lsp", "-"), Seq("lint", "--lsp", "--fix"),
            Seq("lint", "--fail-on-warning", "--lsp"), Seq("lint", "--format", "text", "--lsp")) do
          val (status, out, err) = run(cwd, args)
          assert(status == 2, out.isEmpty, err.contains("--lsp"), Files.readString(file) == source)
      }
    }

    test("safe fixes compile and preserve case class access copy and runtime result") {
      for source <- Seq(
        "final object Sample { case class C(val x: Int)(val y: Int); def result: Int = { val c = C(19)(23); c.copy()(c.y).x + c.y } }\n",
        "final object Sample:\n  case class C(val x: Int)(val y: Int)\n  def result: Int =\n    val c = C(19)(23)\n    c.copy()(c.y).x + c.y\n"
      ) do fixture { cwd =>
        val file = Files.writeString(cwd.resolve("Sample.scala"), source)
        val library = Path.of(classOf[Option[?]].getProtectionDomain.getCodeSource.getLocation.toURI)
        def evaluate(stage: String): AnyRef =
          val classes = Files.createDirectory(cwd.resolve(stage))
          val reporter = dotty.tools.dotc.Main.process(Array("-classpath", library.toString, "-d", classes.toString, file.toString))
          assert(!reporter.hasErrors)
          Using.resource(new java.net.URLClassLoader(Array(classes.toUri.toURL), getClass.getClassLoader)) { loader =>
            val cls = loader.loadClass("Sample$")
            cls.getMethod("result").invoke(cls.getField("MODULE$").get(null))
          }
        assert(evaluate("before") == Integer.valueOf(42))
        assert(run(cwd, Seq("lint", "--fix", "Sample.scala")) == (0, "", ""))
        assert(Files.readString(file) != source)
        assert(evaluate("after") == Integer.valueOf(42))
      }
    }

    test("lint checks without formatting and warnings only fail on request") {
      fixture { cwd =>
        val original = "final object A {  val x=1 }\n"
        val file = Files.writeString(cwd.resolve("A.scala"), original)
        val (status, stdout, stderr) = run(cwd, Seq("lint", "A.scala"))
        assert(status == 0, stdout.contains("A.scala:1:1: warning RedundantFinalObject"), stderr.isEmpty)
        assert(Files.readString(file) == original)
        assert(run(cwd, Seq("lint", "--fail-on-warning", "A.scala"))._1 == 1)
        assert(run(cwd, Seq("lint", "--fix", "--fail-on-warning", "A.scala")) == (0, "", ""))
        assert(Files.readString(file) == "object A {  val x=1 }\n")
        assert(run(cwd, Seq("lint", "--fix", "A.scala")) == (0, "", ""))
      }
    }

    test("JSON is deterministic and describes remaining errors after fixes") {
      fixture { cwd =>
        Files.writeString(cwd.resolve("salad.json"), """{"lint":{"rules":{"NoNull":"error"}}}""")
        val file = Files.writeString(cwd.resolve("A.scala"), "final object A { val x = null }\n")
        val (status, stdout, stderr) = run(cwd, Seq("lint", "--fix", "--format", "json", ".", "A.scala"))
        val diagnostics = ujson.read(stdout).arr
        assert(status == 1, stderr.isEmpty, diagnostics.size == 1)
        val d = diagnostics.head
        assert(d("path").str == "A.scala", d("ruleId").str == "NoNull", d("severity").str == "error")
        assert(d("startByte").num == 19, d("column").num == 20, d("fix") == ujson.Null, !d("approximate").bool)
        assert(Files.readString(file) == "object A { val x = null }\n")
        assert(run(cwd, Seq("lint", "--format", "json"))._2 == stdout)
      }
    }

    test("parse or suppression failures prevent every write") {
      fixture { cwd =>
        val original = "final object A\n"
        val good = Files.writeString(cwd.resolve("A.scala"), original)
        val bad = cwd.resolve("Z.scala")
        for invalid <- Seq("object Z { val x = }", "// salad:ignore Typo -- reason\nobject Z") do
          Files.writeString(bad, invalid)
          val (status, stdout, stderr) = run(cwd, Seq("lint", "--fix", "."))
          assert(status == 2, stdout.isEmpty, stderr.contains("Z.scala:"))
          assert(Files.readString(good) == original, Files.readString(bad) == invalid)
      }
    }

    test("format then fix uses one configuration and preserves formatter checks") {
      fixture { cwd =>
        Files.writeString(cwd.resolve("salad.json"), """{"profile":"indentation","indentWidth":4,"lint":{"rules":{"NoVar":"warning"}}}""")
        val file = Files.writeString(cwd.resolve("A.scala"), "final object A { var x = 1 }\n")
        assert(run(cwd, Seq("fmt", "A.scala")) == (0, "", ""))
        val result = run(cwd, Seq("lint", "--fix", "A.scala"))
        assert(result._1 == 0, result._2.contains("NoVar"), result._3.isEmpty)
        assert(Files.readString(file) == "object A:\n    var x = 1\n")
        assert(run(cwd, Seq("fmt", "--check", "A.scala")) == (0, "", ""))
      }
    }

    test("stdin separates fixed source from diagnostics") {
      fixture { cwd =>
        Files.writeString(cwd.resolve("salad.json"), """{"lint":{"rules":{"NoNull":"error"}}}""")
        val (status, stdout, stderr) = run(cwd, Seq("lint", "--fix", "-"), "final object A { val x = null }\n")
        assert(status == 1, stdout == "object A { val x = null }\n", stderr.contains("<stdin>:1:20: error NoNull"))
        val checked = run(cwd, Seq("lint", "--format", "json", "-"), "val x = null")
        assert(checked._1 == 1, checked._3.isEmpty, ujson.read(checked._2).arr.size == 1)
        assert(run(cwd, Seq("lint", "--fix", "--format", "json", "-"))._1 == 2)
        assert(run(cwd, Seq("lint", "-", "."))._1 == 2)
      }
    }

    test("explicit config overrides defaults and invalid options prevent writes") {
      fixture { cwd =>
        val original = "final object A\n"
        val file = Files.writeString(cwd.resolve("A.scala"), original)
        Files.writeString(cwd.resolve("salad.json"), """{"lint":{"rules":{"RedundantFinalObject":"off"}}}""")
        Files.writeString(cwd.resolve("other.json"), """{"lint":{"rules":{"RedundantFinalObject":"error"}}}""")
        assert(run(cwd, Seq("lint", "A.scala")) == (0, "", ""))
        assert(run(cwd, Seq("lint", "--config", "other.json", "A.scala"))._1 == 1)
        for args <- Seq(Seq("--check"), Seq("--format", "xml"), Seq("--config", "missing.json"), Seq("--config")) do
          val result = run(cwd, Seq("lint", "--fix") ++ args ++ Seq("A.scala"))
          assert(result._1 == 2, result._2.isEmpty, result._3.nonEmpty)
          assert(Files.readString(file) == original)
        Files.writeString(cwd.resolve("salad.json"), """{"lint":{"rules":{"NoTypo":"error"}}}""")
        assert(run(cwd, Seq("lint", "--fix", "A.scala"))._1 == 2)
        assert(Files.readString(file) == original)
      }
    }

    test("recursive discovery deduplicates paths and does not follow symlinks") {
      fixture { cwd =>
        val dir = Files.createDirectory(cwd.resolve("src"))
        val original = "final object A\n"
        val file = Files.writeString(dir.resolve("A.scala"), original)
        Files.writeString(dir.resolve("Ignore.txt"), original)
        Files.createSymbolicLink(dir.resolve("Link.scala"), file)
        val result = run(cwd, Seq("lint", "--format", "json", "src", "src/A.scala"))
        assert(result._1 == 0, ujson.read(result._2).arr.size == 1)
        assert(run(cwd, Seq("lint", "src/Link.scala"))._1 == 2)
        assert(Files.readString(file) == original)
      }
    }

    test("braced and indented given definitions compile and lint identically") {
      fixture { cwd =>
        Files.writeString(cwd.resolve("salad.json"), """{"lint":{"rules":{"PublicMethodType":"error"}}}""")
        val library = Path.of(classOf[Option[?]].getProtectionDomain.getCodeSource.getLocation.toURI)
        for (name, source) <- Seq(
          "Braced.scala" -> "trait Foo { def f: Int }\ngiven foo: Foo with { def f = 1 }\n",
          "Indented.scala" -> "trait Foo:\n  def f: Int\ngiven foo: Foo with\n  def f = 1\n"
        ) do
          val file = Files.writeString(cwd.resolve(name), source)
          val classes = Files.createDirectory(cwd.resolve(name + "-classes"))
          val reporter = dotty.tools.dotc.Main.process(Array("-classpath", library.toString, "-d", classes.toString, file.toString))
          assert(!reporter.hasErrors)
          val (status, stdout, stderr) = run(cwd, Seq("lint", "--format", "json", name))
          val diagnostics = ujson.read(stdout).arr
          assert(status == 1, stderr.isEmpty, diagnostics.size == 1, diagnostics.head("ruleId").str == "PublicMethodType")
      }
    }
  }

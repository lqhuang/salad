package salad.cli

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import utest.*

object MainTests extends TestSuite:
  private val compact = "object Café { val lunch = \"🥗\" }\n"
  private val indentation = "object Café:\n  val lunch = \"🥗\"\n"
  private val braces = "object Café {\n  val lunch = \"🥗\"\n}\n"

  private def fixture(test: Path => Unit): Unit =
    val cwd = Files.createTempDirectory("salad-cli-test-")
    try test(cwd)
    finally Using.resource(Files.walk(cwd)) { files =>
      files.iterator().asScala.toVector.reverse.foreach(Files.delete)
    }

  private def run(cwd: Path, args: Seq[String], source: String = ""): (Int, String, String) =
    val out = new ByteArrayOutputStream
    val err = new ByteArrayOutputStream
    val in = new ByteArrayInputStream(source.getBytes(UTF_8))
    val status = Main.run("fmt" +: args, cwd, in, new PrintStream(out, false, UTF_8), new PrintStream(err, false, UTF_8))
    (status, out.toString(UTF_8), err.toString(UTF_8))

  private def checkCompilesAfterFormat(source: String): Unit = fixture { cwd =>
    val file = Files.writeString(cwd.resolve("Input.scala"), source)
    val library = Path.of(classOf[Option[?]].getProtectionDomain.getCodeSource.getLocation.toURI)
    def compiles(stage: String): Boolean =
      val classes = Files.createDirectory(cwd.resolve(stage))
      !dotty.tools.dotc.Main.process(Array("-classpath", library.toString, "-d", classes.toString, file.toString)).hasErrors

    assert(compiles("original"))
    val (status, stdout, stderr) = run(cwd, Seq("Input.scala"))
    assert((status, stdout, stderr) == (0, "", ""))
    assert(compiles("formatted"))
    assert(Files.readString(file) == source)

    Files.writeString(cwd.resolve("salad.json"), """{"indentWidth":4}""")
    assert(run(cwd, Seq("Input.scala")) == (0, "", ""))
    assert(Files.readString(file) == source.replace("\n  ", "\n    "))
    assert(compiles("four-space"))
    assert(run(cwd, Seq("--check", "Input.scala")) == (0, "", ""))
  }

  val tests = Tests {
    test("compiler validates indentation profile") {
      test("enum cases") { checkCompilesAfterFormat("enum Color:\n  case Red, Blue\n") }
      test("extension method") { checkCompilesAfterFormat("extension (n: Int)\n  def doubled: Int = n * 2\n") }
      test("given ordering") { checkCompilesAfterFormat("given Ordering[Int] with\n  def compare(x: Int, y: Int): Int = Integer.compare(x, y)\n") }
      test("match type") { checkCompilesAfterFormat("type Element[X] = X match\n  case List[t] => t\n  case _ => X\n") }
      test("colon lambda") { checkCompilesAfterFormat("val doubled = List(1, 2).map:\n  n => n * 2\n") }
    }

    test("recursive check leaves inputs untouched and reports overlapping paths once") {
      fixture { cwd =>
        val nested = Files.createDirectories(cwd.resolve("src").resolve("nested"))
        val file = Files.writeString(nested.resolve("Café.scala"), compact)
        val ignored = Files.writeString(nested.resolve("other.txt"), compact)
        val relative = cwd.relativize(file).toString
        assert(run(cwd, Seq("--check", "src", relative)) == (1, "", s"$relative: needs formatting${System.lineSeparator()}"))
        assert(Files.readString(file) == compact)
        assert(run(cwd, Seq.empty) == (0, "", ""))
        assert(Files.readString(file) == indentation, Files.readString(ignored) == compact)
        assert(run(cwd, Seq("--check", "src")) == (0, "", ""))
      }
    }

    test("stdin uses cwd config with an explicit override and no check output on stdout") {
      fixture { cwd =>
        Files.writeString(cwd.resolve("salad.json"), """{"profile":"braces"}""")
        Files.writeString(cwd.resolve("override.json"), """{"profile":"indentation"}""")
        assert(run(cwd, Seq("-"), indentation) == (0, braces, ""))
        assert(run(cwd, Seq("--config", "override.json", "-"), braces) == (0, indentation, ""))
        val (status, stdout, stderr) = run(cwd, Seq("--check", "-"), indentation)
        assert(status == 1, stdout.isEmpty, stderr.contains("<stdin>: needs formatting"))
      }
    }

    test("indentWidth applies to output and rejects invalid values and misspelled keys") {
      fixture { cwd =>
        val config = cwd.resolve("salad.json")
        Files.writeString(config, """{"indentWidth":4}""")
        assert(run(cwd, Seq("-"), compact) == (0, "object Café:\n    val lunch = \"🥗\"\n", ""))
        for (json, message) <- Seq(
          """{"indentWidth":3}""" -> "indentWidth must be 2 or 4",
          """{"indentWidth":"4"}""" -> "indentWidth must be 2 or 4",
          """{"indentWitdh":4}""" -> "unknown config key: indentWitdh"
        ) do
          Files.writeString(config, json)
          val (status, stdout, stderr) = run(cwd, Seq("-"), compact)
          assert(status == 2, stdout.isEmpty, stderr.contains(s"salad.json: $message"))
      }
    }

    test("invalid and missing explicit configs fail before writing") {
      fixture { cwd =>
        val file = Files.writeString(cwd.resolve("Input.scala"), compact)
        val config = cwd.resolve("config.json")
        for text <- Seq(None, Some("{"), Some("""{"profile":"unknown"}""")) do
          text.foreach(Files.writeString(config, _))
          val (status, stdout, stderr) = run(cwd, Seq("--config", "config.json", "Input.scala"))
          assert(status == 2, stdout.isEmpty, stderr.contains("config.json:"), Files.readString(file) == compact)
      }
    }

    test("formatter failure includes a source location and stops the batch before writes") {
      fixture { cwd =>
        val good = Files.writeString(cwd.resolve("A.scala"), compact)
        val invalid = "object B {\n  val x = \n}\n"
        val bad = Files.writeString(cwd.resolve("B.scala"), invalid)
        val (status, stdout, stderr) = run(cwd, Seq("."))
        assert(status == 2, stdout.isEmpty, stderr.matches("(?s).*B\\.scala:[0-9]+:[0-9]+:.*"))
        assert(Files.readString(good) == compact, Files.readString(bad) == invalid)
      }
    }
  }

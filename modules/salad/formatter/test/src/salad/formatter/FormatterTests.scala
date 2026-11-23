package salad.formatter

import utest.*

object FormatterTests extends TestSuite:
  val tests = Tests {
    test("nested profiles round trip") {
      val compact = "object Café { def f = { val x = read(); x match { case 1 => if (ready) { log(); 42 } else 0; case _ => 7 } }; def emoji = \"🥗\" }"
      val indent = """object Café:
                     |  def f =
                     |    val x = read()
                     |    x match
                     |      case 1 =>
                     |        if ready then
                     |          log()
                     |          42
                     |        else 0
                     |      case _ => 7
                     |  def emoji = "🥗"
                     |""".stripMargin
      val formatted = Formatter.format(compact, Profile.Indentation)
      assert(formatted == indent)
      val braces = Formatter.format(indent, Profile.Braces)
      assert(braces.contains("if ready then {"), Formatter.format(braces, Profile.Braces) == braces,
        Formatter.format(braces, Profile.Indentation) == indent)
    }
    test("loops") {
      val src = "for { x <- xs; y <- ys } yield x + y\nwhile (ready) { read(); write() }"
      val expected = "for\n  x <- xs\n  y <- ys\nyield x + y\nwhile ready do\n  read()\n  write()\n"
      assert(Formatter.format(src, Profile.Indentation) == expected)
      val braces = Formatter.format(expected, Profile.Braces)
      assert(braces.startsWith("for {"), braces.contains("while ready do {"), Formatter.format(braces, Profile.Indentation) == expected)
    }
    test("unsupported argument block") {
      val error = assertThrows[IllegalArgumentException](Formatter.format("object X {\n  val y = xs.map { x => x + 1 }\n}", Profile.Indentation))
      assert(error.getMessage.startsWith("2:"))
    }
  }

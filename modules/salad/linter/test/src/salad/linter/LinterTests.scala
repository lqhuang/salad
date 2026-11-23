package salad.linter

import java.nio.charset.StandardCharsets.UTF_8
import utest.*

object LinterTests extends TestSuite:
  private def config(id: String, options: ujson.Obj = ujson.Obj()): LintConfig =
    val rules = ujson.Obj.from(Linter.rules.map(r => r.id -> ujson.Str("off")))
    rules(id) = ujson.Obj("severity" -> "error", "options" -> options)
    LintConfig.fromJson(ujson.Obj("rules" -> rules))

  private case class Example(id: String, bad: String, good: String, count: Int = 1, options: ujson.Obj = ujson.Obj())
  private val examples = Vector(
    Example("NoNull", "val x = null", "val x = \"null\""),
    Example("NoVar", "var x = 1", "val x = 1"),
    Example("NoReturn", "def f: Int = { return 1 }", "def f: Int = 1"),
    Example("NoThrow", "def f = throw error", "def f = error"),
    Example("NoWhile", "def f = { while ready do work() }", "def f = work()"),
    Example("NoDefaultArguments", "def f(x: Int = 1) = x", "def f(x: Int) = x"),
    Example("NoImplicitParameters", "def f(using x: Int) = x", "def f(x: Int) = x"),
    Example("NoStructuralType", "type T = A { def f: Int }", "trait T { def f: Int }"),
    Example("NoTypeProjection", "type T = A#B", "type T = a.B"),
    Example("NoWildcardImport", "import a.*", "import a.B"),
    Example("NoBlockImport", "def f = { import a.B; 1 }", "import a.B\ndef f = 1"),
    Example("NoForLoop", "def f = for x <- xs do use(x)", "def f = for x <- xs yield use(x)"),
    Example("NoFinalize", "def finalize(): Unit = ()", "def finish(): Unit = ()"),
    Example("NoClone", "def clone(): C = this", "def copy(): C = this"),
    Example("NoAbstractClass", "abstract class C", "trait C"),
    Example("FinalCaseClass", "case class C(x: Int)", "final case class C(x: Int)"),
    Example("RedundantFinalObject", "final object C", "final class C"),
    Example("RedundantCaseClassVal", "case class C(val x: Int)", "class C(val x: Int)"),
    Example("PublicMethodType", "def f = 1", "def f: Int = 1"),
    Example("ParameterNumber", "def f(a: Int)(b: Int) = a", "def f(a: Int) = a", options = ujson.Obj("maximum" -> 1)),
    Example("MethodLength", "def f = {\n  1\n}", "def f = 1", options = ujson.Obj("maximum" -> 1)),
    Example("NumberOfMethods", "class C { def a = 1; def b = 2 }", "class C { def a = 1 }", options = ujson.Obj("maximum" -> 1)),
    Example("NumberOfTypes", "class A\nclass B", "class A { class B }"),
    Example("ClassNames", "class badName", "class GoodName"),
    Example("LocalOverloading", "def f(a: Int) = a\ndef f(a: String) = a", "def f(a: Int) = a\ndef g(a: String) = a", count = 2),
    Example("CaseClassCopy", "case class C(x: Int) { def copy() = this }", "class C { def copy() = this }"),
    Example("ProtectedInObject", "object C { protected def f = 1 }", "class C { protected def f = 1 }"),
    Example("BooleanIf", "val x = if ready then true else false", "val x = if ready then true else other"),
    Example("CompareSameSyntax", "val x = a == a", "val x = a == b"),
    Example("NoLiteralFinalVal", "final val x = 3", "final val x: Int = 3"),
    Example("ForbiddenImport", "import scala.collection.mutable.Map", "import scala.collection.immutable.Map"),
    Example("CyclomaticComplexity", "def f = if ready then 1 else 2", "def f = 1", options = ujson.Obj("maximum" -> 1)),
    Example("MagicNumber", "def f = use(42)", "val answer = 42"),
    Example("RepeatedStringLiteral", "val a = \"hello\"; val b = \"hello\"", "val a = \"hello\"; val b = \"world\""),
    Example("BooleanComparison", "val x = flag == true", "val x = flag == other"),
    Example("EmptyObject", "object Empty {}", "object Full { val x = 1 }"),
    Example("ImplicitDefinitions", "implicit val x: Int = 1", "given Int = 1"),
    Example("LowercasePatternMatch", "val x = v match { case foo => 1 }", "val x = v match { case `foo` => 1 }"),
    Example("DuplicateWildcardImport", "import a.*\nimport a.B", "import a.*\nimport a.B as C"),
    Example("EnumDerivesCanEqual", "enum Color { case Red }", "enum Color derives CanEqual { case Red }"),
    Example("CatchThrowable", "def f = try work() catch { case e: Throwable => recover(e) }", "def f = value match { case e: Throwable => recover(e) }"),
    Example("EmptyInterpolation", "val x = s\"hello\"", "val x = s\"hello $name\""),
    Example("ScalaApp", "object A extends App", "object A extends Program"),
    Example("Enumeration", "object A extends Enumeration", "enum A { case B }"),
    Example("JavaURLConstructors", "val x = new java.net.URL(url)", "val x = new URI(url)"),
    Example("GlobalExecutionContext", "val x = ExecutionContext.global", "val x = executor.global"),
    Example("EqualsHashCode", "class A { def equals(other: Any) = true }", "class A { def equals(other: Any) = true; def hashCode() = 1 }"),
    Example("AsInstanceOf", "val x = a.asInstanceOf[B]", "val x = a.cast[B]"),
    Example("IsInstanceOf", "val x = a.isInstanceOf[B]", "val x = a.isEmpty"),
    Example("PartialGet", "val x = a.get", "val x = a.getOrElse(1)"),
    Example("IterablePartial", "val x = a.head", "val x = a.headOption"),
    Example("ToString", "val x = a.toString", "val x = a.show"),
    Example("Equals", "val x = a.equals(b)", "val x = a == b"),
    Example("OrNull", "val x = a.orNull", "val x = a.getOrElse(b)"),
    Example("TripleQuestionMark", "def f = ???", "def ??? = 1"),
    Example("ExplicitAny", "val x: Any = a", "val x = a"),
    Example("ExplicitAnyVal", "val x: AnyVal = a", "val x: Int = a"),
    Example("ExplicitNothing", "def f: Nothing = error", "def f = error"),
    Example("ThreadSleep", "val x = Thread.sleep(1)", "val x = scheduler.sleep(1)"),
    Example("Println", "val x = println(a)", "val x = logger.println(a)"),
    Example("GetOrElseNull", "val x = a.getOrElse(null)", "val x = a.getOrElse(default)"),
    Example("FilterSize", "val x = xs.filter(p).size", "val x = xs.map(p).size"),
    Example("FilterEmpty", "val x = xs.filterNot(p).isEmpty", "val x = xs.isEmpty"),
    Example("FilterHeadOption", "val x = xs.filter(p).headOption", "val x = xs.find(p)"),
    Example("CollectHeadOption", "val x = xs.collect(p).headOption", "val x = xs.collectFirst(p)"),
    Example("FindExists", "val x = xs.find(p).isDefined", "val x = xs.exists(p)"),
    Example("MapFlatten", "val x = xs.map(p).flatten", "val x = xs.flatMap(p)"),
    Example("ReverseIterator", "val x = xs.reverse.iterator", "val x = xs.reverseIterator"),
    Example("ReverseFind", "val x = xs.reverse.find(p)", "val x = xs.find(p)"),
    Example("SortFilter", "val x = xs.sorted.filter(p)", "val x = xs.filter(p).sorted"),
    Example("SortedHead", "val x = xs.sortBy(p).headOption", "val x = xs.headOption"),
    Example("SortedLast", "val x = xs.sorted.last", "val x = xs.last"),
    Example("DropTake", "val x = xs.drop(1).take(2)", "val x = xs.take(2).drop(1)"),
    Example("MapGetOrElse", "val x = xs.get(k).getOrElse(v)", "val x = xs.getOrElse(k, v)"),
    Example("MapContains", "val x = xs.get(k).nonEmpty", "val x = xs.contains(k)"),
    Example("MapDistinctSize", "val x = xs.map(p).distinct.size", "val x = xs.size"),
    Example("ReverseTakeReverse", "val x = xs.reverse.take(2).reverse", "val x = xs.take(2).reverse")
  )

  val tests = Tests {
    test("every registered rule has positive and negative cases in both layouts") {
      assert(examples.map(_.id).toSet == Linter.rules.map(_.id).toSet)
      assert(Linter.rules.map(_.id).distinct.size == Linter.rules.size)
      for example <- examples; braces <- Seq(true, false) do
        def wrap(s: String) = if braces then s"object Fixture {\n$s\n}\n" else "object Fixture:\n" + s.linesIterator.map("  " + _).mkString("\n") + "\n"
        // NumberOfTypes measures file-level definitions rather than members of the wrapper.
        val bad = if example.id == "NumberOfTypes" then example.bad else wrap(example.bad)
        val good = if example.id == "NumberOfTypes" then example.good else wrap(example.good)
        val settings = config(example.id, example.options)
        val findings = Linter.lint(bad, settings).diagnostics
        assert((example.id, braces, findings.size) == (example.id, braces, example.count))
        assert(findings.forall(d => d.ruleId == example.id && d.severity == Severity.Error))
        val clean = Linter.lint(good, settings).diagnostics
        assert((example.id, braces, clean) == (example.id, braces, Vector.empty))
        val decoys = "// " + example.bad.replace('\n', ' ') + "\nval text = " + ujson.write(ujson.Str(example.bad))
        // Metric and naming policies can intentionally flag the wrapper or declaration itself.
        if !Set("NumberOfTypes", "NumberOfMethods", "ClassNames", "MethodLength", "ParameterNumber", "CyclomaticComplexity")(example.id) then
          assert(Linter.lint(wrap(decoys), settings).diagnostics.isEmpty)
    }

    test("defaults exclude policy and approximate rules") {
      val result = Linter.lint("var x = null\ndef f: Int = { return x.get }\n")
      assert(result.diagnostics.isEmpty)
      assert(Linter.rules.filter(_.defaultSeverity != Severity.Off).map(_.id).toSet == Set("RedundantFinalObject", "RedundantCaseClassVal"))
      for example <- examples if Linter.rules.find(_.id == example.id).get.approximate do
        val result = Linter.lint(example.bad, config(example.id), fix = true)
        assert(result.source == example.bad, result.diagnostics.nonEmpty)
        assert(result.diagnostics.forall(d => d.approximate && d.fix.isEmpty && d.message.contains("approximate")))
    }

    test("safe fixes preserve comments unicode and reach a fixed point") {
      val source = "// 🥗\r\nfinal /* keep */ object Café {\r\n  case class C(val /* keep too */ x: Int)(val y: Int)\r\n}\r\n"
      val expected = "// 🥗\r\n/* keep */ object Café {\r\n  case class C(/* keep too */ x: Int)(val y: Int)\r\n}\r\n"
      val result = Linter.lint(source, fix = true)
      assert(result.source == expected, result.diagnostics.isEmpty)
      assert(Linter.lint(result.source, fix = true) == result)
      val excluded = "case class C(private val x: Int)(val y: Int)\ncase class D(override val x: Int)\n"
      assert(Linter.lint(excluded, fix = true).source == excluded)
    }

    test("locations are UTF-8 byte columns and spans") {
      val source = "val café = \"🥗\"; val x = null\n"
      val d = Linter.lint(source, config("NoNull")).diagnostics.head
      val offset = "val café = \"🥗\"; val x = ".getBytes(UTF_8).length
      assert(d.line == 1, d.column == offset + 1, d.startByte == offset, d.endByte == offset + 4)
      val large = "// " + "🥗" * 2050 + "\n" + source
      assert(Linter.lint(large, config("NoNull")).diagnostics.head.line == 2)
    }

    test("next-node suppressions include descendants but not siblings") {
      val source = "// salad:ignore NoNull -- external API\ndef f = { val x = null; x }\nval y = null\n"
      val found = Linter.lint(source, config("NoNull")).diagnostics
      assert(found.size == 1, found.head.line == 3)
      val fixes = "// salad:ignore RedundantFinalObject -- compatibility\nfinal object A\nfinal object B\n"
      val fixed = Linter.lint(fixes, fix = true).source
      assert(fixed.endsWith("final object A\nobject B\n"))
    }

    test("file-wide suppressions and multiple directives") {
      val source = "// salad:ignore-file NoNull,NoVar -- fixtures\n/* salad:ignore-file RedundantFinalObject -- source parity */\nfinal object A { var x = null }\n"
      val settings = LintConfig.fromJson(ujson.read("""{"rules":{"NoNull":"error","NoVar":"error"}}"""))
      val result = Linter.lint(source, settings, fix = true)
      assert(result.source == source, result.diagnostics.isEmpty)
      val stacked = "// salad:ignore NoNull -- fixture\n// salad:ignore NoVar -- fixture\nvar x = null\n"
      assert(Linter.lint(stacked, settings).diagnostics.isEmpty)
    }

    test("invalid suppressions fail even for disabled rules") {
      for source <- Seq(
        "// salad:ignore NoNull -- reason\n", "// salad:ignore Typo -- reason\nval x = 1",
        "// salad:ignore NoNull\nval x = 1", "// salad:ignore NoNull --  \nval x = 1",
        "// salad:disable NoNull -- reason\nval x = 1", "val x = 1\n// salad:ignore-file NoNull -- reason\n",
        "// salad:ignore * -- reason\nval x = 1"
      ) do assertThrows[IllegalArgumentException] { Linter.lint(source) }
    }

    test("invalid configuration is rejected") {
      for json <- Seq(
        "null", "[]", """{"rule":{}}""", """{"rules":{"typo":"error"}}""",
        """{"rules":{"NoNull":true}}""", """{"rules":{"NoNull":"warn"}}""",
        """{"rules":{"NoNull":{"options":{"maximum":1}}}}""",
        """{"rules":{"MethodLength":{"options":{"maximum":-1}}}}""",
        """{"rules":{"MethodLength":{"options":{"maximum":1.5}}}}""",
        """{"rules":{"ClassNames":{"options":{"pattern":"["}}}}""",
        """{"rules":{"MagicNumber":{"options":{"ignore":["oops"]}}}}""",
        """{"rules":{"ForbiddenImport":{"options":{"prefixes":[""]}}}}"""
      ) do assertThrows[IllegalArgumentException] { LintConfig.fromJson(ujson.read(json)) }
    }

    test("syntax errors fail even when all rules are disabled") {
      assertThrows[IllegalArgumentException] { Linter.lint("object A { val x = }", config("NoNull")) }
    }

    test("metric boundaries and nested ownership") {
      val source = "def f = { def inner = if a && b then 1 else 2; 1 }"
      val complexity = Linter.lint(source, config("CyclomaticComplexity", ujson.Obj("maximum" -> 2))).diagnostics
      assert(complexity.size == 1, complexity.head.startByte == 10)
      assert(Linter.lint(source, config("CyclomaticComplexity", ujson.Obj("maximum" -> 3))).diagnostics.isEmpty)
      val parameters = "def f(a: Int)(using b: B, c: C) = a"
      assert(Linter.lint(parameters, config("ParameterNumber", ujson.Obj("maximum" -> 3))).diagnostics.isEmpty)
      assert(Linter.lint(parameters, config("ParameterNumber", ujson.Obj("maximum" -> 2))).diagnostics.size == 1)
      val nested = "class C { def f = { def local = 1; 1 }; class D { def g = 2 } }"
      assert(Linter.lint(nested, config("NumberOfMethods", ujson.Obj("maximum" -> 1))).diagnostics.isEmpty)
      assert(Linter.lint("val x = { class Local; 1 }\nclass Top", config("NumberOfTypes")).diagnostics.isEmpty)
      assert(Linter.lint("package p { class A; class B }", config("NumberOfTypes")).diagnostics.size == 1)
    }

    test("public method policy ignores private and local methods but covers extensions") {
      val source = "object A { private def p = 1; protected def q = 1; def f: Int = { def local = 1; local }; override def g = 1 }"
      assert(Linter.lint(source, config("PublicMethodType")).diagnostics.size == 1)
      assert(Linter.lint(source, config("PublicMethodType", ujson.Obj("ignoreOverride" -> true))).diagnostics.isEmpty)
      val extension = "extension (x: Int)\n  def doubled = x * 2\n"
      assert(Linter.lint(extension, config("PublicMethodType")).diagnostics.size == 1)
    }

    test("constructor modifiers and later parameter lists are not rewritten") {
      for source <- Seq("case class C(x: Int)(val y: Int)", "case class C(private val x: Int)",
          "case class C(override val x: Int)", "case class C(@deprecated val x: Int)",
          "case class C(var x: Int)", "class C(val x: Int)", "sealed case class C(x: Int)") do
        assert(Linter.lint(source, fix = true).source == source)
      assert(Linter.lint("sealed case class C(x: Int)", config("FinalCaseClass")).diagnostics.isEmpty)
      val nested = "case class C(x: Int) { def f = { def copy() = 1; copy() } }"
      assert(Linter.lint(nested, config("CaseClassCopy")).diagnostics.isEmpty)
    }

    test("import paths match complete segments including selectors and renames") {
      val settings = config("ForbiddenImport", ujson.Obj("prefixes" -> ujson.Arr("a.b")))
      for source <- Seq("import a.b.C", "import a.b.{C, D}", "import z.X, a.b.C", "import a.b.C as D") do
        assert(Linter.lint(source, settings).diagnostics.size == 1)
      for source <- Seq("import a.{b, c}", "import a.{b as other}", "import a.b as other") do
        assert(Linter.lint(source, settings).diagnostics.size == 1)
      for source <- Seq("import a.bc.C", "import a.c.B", "val s = \"import a.b.C\"") do
        assert(Linter.lint(source, settings).diagnostics.isEmpty)
      assert(Linter.lint("import a.{B as C, *}", config("NoWildcardImport")).diagnostics.size == 1)
      assert(Linter.lint("export a.*", config("NoWildcardImport")).diagnostics.isEmpty)
    }

    test("integer policy respects signs bases suffixes and named constants") {
      val settings = config("MagicNumber")
      for source <- Seq("def f = use(-1, 0x2L, 1, 2)", "val x = -42", "val x: Long = 0xFFL") do
        assert(Linter.lint(source, settings).diagnostics.isEmpty)
      val findings = Linter.lint("def f = use(3, -3, 0xFF, 1_000L)", settings).diagnostics
      assert(findings.size == 4)
      assert(Linter.lint("def f = use(0x2a)", config("MagicNumber", ujson.Obj("ignore" -> ujson.Arr("42")))).diagnostics.isEmpty)
    }

    test("approximate selectors do not promise symbol identity or safe rewrites") {
      val custom = "class Box { def get = 1 }; val x = new Box().get"
      val result = Linter.lint(custom, config("PartialGet"), fix = true)
      assert(result.diagnostics.size == 1, result.diagnostics.head.approximate, result.source == custom)
      assert(Linter.lint("val x = xs.distinct.size", config("MapDistinctSize")).diagnostics.isEmpty)
      assert(Linter.lint("val x = xs.reverse.take(2).map(f).reverse", config("ReverseTakeReverse")).diagnostics.isEmpty)
      assert(Linter.lint("val x = xs /* a */ .filter(p) /* b */ .size", config("FilterSize")).diagnostics.size == 1)
    }

    test("declaration and literal variants use syntax rather than spelling searches") {
      for source <- Seq("class C(var x: Int)", "trait C { var x: Int }") do
        assert(Linter.lint(source, config("NoVar")).diagnostics.size == 1)
      assert(Linter.lint("class C(x: Int = 3)", config("NoDefaultArguments")).diagnostics.size == 1)
      assert(Linter.lint("val x = call(value = 3)", config("NoDefaultArguments")).diagnostics.isEmpty)
      for literal <- Seq("3", "-3L", "1.5", "true", "'a'", "\"hello\"") do
        assert(Linter.lint(s"final val x = $literal", config("NoLiteralFinalVal")).diagnostics.size == 1)
      val repeated = "val x = \"a\"; val y = \"a\""
      assert(Linter.lint(repeated, config("RepeatedStringLiteral", ujson.Obj("maximum" -> 2))).diagnostics.isEmpty)
      assert(Linter.lint("val x = \"\"; val y = \"\"", config("RepeatedStringLiteral")).diagnostics.isEmpty)
      assert(Linter.lint("val x = s\"a\"; val y = s\"a\"", config("RepeatedStringLiteral")).diagnostics.isEmpty)
      for source <- Seq("val f = _ == _", "val x = a == b", "val x = a + a") do
        assert(Linter.lint(source, config("CompareSameSyntax")).diagnostics.isEmpty)
      for source <- Seq("import scala.concurrent.ExecutionContext.Implicits.global", "import scala.concurrent.ExecutionContext.{global}") do
        assert(Linter.lint(source, config("GlobalExecutionContext")).diagnostics.size == 1)
    }

    test("backticked identifiers match declaration and import rules without confusing constructors") {
      assert(Linter.lint("class C { override def `clone`(): C = this }", config("NoClone")).diagnostics.size == 1)
      assert(Linter.lint("class C { override def `finalize`(): Unit = () }", config("NoFinalize")).diagnostics.size == 1)
      assert(Linter.lint("case class C(x: Int) { def `copy`() = this }", config("CaseClassCopy")).diagnostics.size == 1)
      assert(Linter.lint("object O { def f(a: Int) = a; def `f`(a: String) = a }", config("LocalOverloading")).diagnostics.size == 2)
      val ctors = "class C(x: Int) { def this() = this(0); def this(s: String) = this(s.length); def `this` = 1 }"
      assert(Linter.lint(ctors, config("LocalOverloading")).diagnostics.isEmpty)
      assert(Linter.lint(ctors, config("PublicMethodType")).diagnostics.size == 1)
      assert(Linter.lint("class C { def `equals`(other: Any) = true }", config("EqualsHashCode")).diagnostics.size == 1)
      assert(Linter.lint("class C { def `equals`(other: Any) = true; def `hashCode`() = 1 }", config("EqualsHashCode")).diagnostics.isEmpty)
      assert(Linter.lint("def f = `???`", config("TripleQuestionMark")).diagnostics.size == 1)
      val forbidden = config("ForbiddenImport", ujson.Obj("prefixes" -> ujson.Arr("scala.collection.mutable", "a.b")))
      for source <- Seq("import _root_.scala.collection.mutable.Map", "import scala.collection.`mutable`.Map", "import a.{`b` as other}") do
        assert(Linter.lint(source, forbidden).diagnostics.size == 1)
    }

    test("block import exemption stops at local template boundaries") {
      val settings = config("NoBlockImport")
      for allowed <- Seq(
        "def outer = { class C { import a.B; def f = 1 }; 1 }",
        "def outer =\n  class C:\n    import a.B\n    def f = 1\n  1\n",
        "def outer = { given foo: Foo with { import a.B; def f = 1 }; foo }",
        "def outer =\n  given foo: Foo with\n    import a.B\n    def f = 1\n  foo\n",
        "def outer = { val x = new Foo { import a.B; def f = 1 }; x }",
        "def outer = { enum E { import a.B; case A }; 1 }"
      ) do assert(Linter.lint(allowed, settings).diagnostics.isEmpty)
      for blocked <- Seq(
        "def outer = { class C { def f = { import a.B; 1 } }; 1 }",
        "def outer =\n  class C:\n    def f =\n      import a.B\n      1\n  1\n",
        "def outer = { given foo: Foo with { def f = { import a.B; 1 } }; foo }",
        "def outer =\n  import a.B\n  1\n"
      ) do assert(Linter.lint(blocked, settings).diagnostics.size == 1)
    }

    test("parameter number covers Scala 3 trait, enum, and enum-case constructors") {
      val max1 = config("ParameterNumber", ujson.Obj("maximum" -> 1))
      val max2 = config("ParameterNumber", ujson.Obj("maximum" -> 2))
      for twoParams <- Seq(
        "trait T(x: Int, y: Int)",
        "trait T(x: Int)(using y: Int)",
        "enum E(x: Int, y: Int) { case A extends E(1, 2) }",
        "enum E(x: Int, y: Int):\n  case A extends E(1, 2)\n",
        "enum E { case A(x: Int, y: Int) }",
        "enum E:\n  case A(x: Int)(using y: Int)\n"
      ) do
        assert(Linter.lint(twoParams, max1).diagnostics.size == 1)
        assert(Linter.lint(twoParams, max2).diagnostics.isEmpty)
      assert(Linter.lint("enum E(x: Int) { case A(y: Int) extends E(y) }", max1).diagnostics.isEmpty)
    }

    test("equivalent braced and indented constructs produce matching findings") {
      val pairs = Seq(
        ("PublicMethodType", ujson.Obj(), 1,
          "trait Foo { def f: Int }\ngiven foo: Foo with { def f = 1 }\n",
          "trait Foo:\n  def f: Int\ngiven foo: Foo with\n  def f = 1\n"),
        ("PublicMethodType", ujson.Obj(), 1,
          "trait Foo { def f: Int }\ngiven Foo { def f = 1 }\n",
          "trait Foo:\n  def f: Int\ngiven Foo:\n  def f = 1\n"),
        ("PublicMethodType", ujson.Obj(), 1,
          "extension (x: Int) { def doubled = x * 2 }\n",
          "extension (x: Int)\n  def doubled = x * 2\n"),
        ("BooleanIf", ujson.Obj(), 1,
          "val x = if (ready) { true } else { false }\n",
          "val x =\n  if ready then\n    true\n  else\n    false\n"),
        ("NoForLoop", ujson.Obj(), 1,
          "def f = for (x <- xs) { use(x) }\n",
          "def f =\n  for x <- xs do\n    use(x)\n"),
        ("NoWhile", ujson.Obj(), 1,
          "def f = while (ready) { work() }\n",
          "def f =\n  while ready do\n    work()\n"),
        ("CatchThrowable", ujson.Obj(), 1,
          "def f = try { work() } catch { case e: Throwable => recover(e) }\n",
          "def f =\n  try\n    work()\n  catch\n    case e: Throwable => recover(e)\n"),
        ("NumberOfMethods", ujson.Obj("maximum" -> 1), 1,
          "enum E { case A; def a = 1; def b = 2 }\n",
          "enum E:\n  case A\n  def a = 1\n  def b = 2\n"),
        ("CaseClassCopy", ujson.Obj(), 1,
          "case class C(x: Int) { def copy() = this }\n",
          "case class C(x: Int):\n  def copy() = this\n"),
        ("ProtectedInObject", ujson.Obj(), 1,
          "object O { class Inner { protected def ok = 1 }; protected def bad = 2 }\n",
          "object O:\n  class Inner:\n    protected def ok = 1\n  protected def bad = 2\n"),
        ("CyclomaticComplexity", ujson.Obj("maximum" -> 2), 1,
          "def f(x: Int) = { if (x > 0) { if (x > 1) 1 else 2 } else 3 }\n",
          "def f(x: Int) =\n  if x > 0 then\n    if x > 1 then 1 else 2\n  else 3\n"),
        ("LocalOverloading", ujson.Obj(), 2,
          "object O { class C { def f(a: Int) = a; def f(a: String) = a } }\n",
          "object O:\n  class C:\n    def f(a: Int) = a\n    def f(a: String) = a\n"),
        ("LowercasePatternMatch", ujson.Obj(), 1,
          "val x = v match { case foo => 1; case Bar => 2 }\n",
          "val x = v match\n  case foo => 1\n  case Bar => 2\n"),
        ("EnumDerivesCanEqual", ujson.Obj(), 1,
          "enum Color(x: Int) extends Base { case Red extends Color(1) }\n",
          "enum Color(x: Int) extends Base:\n  case Red extends Color(1)\n"),
        ("DuplicateWildcardImport", ujson.Obj(), 1,
          "package p { import a.*; import a.B }\n",
          "package p:\n  import a.*\n  import a.B\n")
      )
      for (ruleId, options, expected, braced, indented) <- pairs do
        val settings = config(ruleId, options)
        val bracedFindings = Linter.lint(braced, settings).diagnostics
        val indentedFindings = Linter.lint(indented, settings).diagnostics
        assert((ruleId, bracedFindings.map(_.ruleId)) == (ruleId, Vector.fill(expected)(ruleId)))
        assert((ruleId, indentedFindings.map(_.ruleId)) == (ruleId, Vector.fill(expected)(ruleId)))
    }

    test("lowercase pattern match, enum derives CanEqual, and duplicate wildcard import edge cases") {
      val lc = config("LowercasePatternMatch")
      for bad <- Seq(
        "val x = v match { case foo => 1 }",
        "val x = v match { case foo if foo > 0 => 1 }",
        "val x = v match { case café => 1 }",
        "val x = xs.map { case elem => elem }"
      ) do assert(Linter.lint(bad, lc).diagnostics.size == 1)
      for good <- Seq(
        "val x = v match { case Foo => 1 }",
        "val x = v match { case `foo` => 1 }",
        "val x = v match { case _ => 1 }",
        "val x = v match { case foo: Int => 1 }",
        "val x = v match { case foo @ Bar(_) => 1 }",
        "val x = v match { case Some(foo) => 1 }",
        "val x = v match { case (a, b) => 1 }",
        "val x = v match { case \"foo\" => 1 }"
      ) do assert(Linter.lint(good, lc).diagnostics.isEmpty)

      val eq = config("EnumDerivesCanEqual")
      for bad <- Seq(
        "enum Color { case Red, Blue }",
        "enum Color derives Show { case Red }",
        "enum Color(x: Int) extends Base derives Show:\n  case Red extends Color(1)\n"
      ) do
        val res = Linter.lint(bad, eq, fix = true)
        assert(res.source == bad, res.diagnostics.size == 1, res.diagnostics.head.approximate)
      for good <- Seq(
        "enum Color derives CanEqual { case Red }",
        "enum Color derives scala.CanEqual { case Red }",
        "enum Color derives _root_.scala.CanEqual { case Red }",
        "enum Color derives Show, `CanEqual` { case Red }",
        "enum Color derives scala /* keep */ .CanEqual:\n  case Red\n"
      ) do assert(Linter.lint(good, eq).diagnostics.isEmpty)

      val dup = config("DuplicateWildcardImport")
      for bad <- Seq(
        "import a.*\nimport a.B",
        "import a.B\nimport a.*",
        "import a._\nimport a.B",
        "import a.*\nimport a.{B, C}",
        "import a.*\nimport a.*",
        "import a.*, a.*",
        "import a.B, a.*",
        "import a.{B, *}",
        "import a.`b`.*\nimport a.b.C"
      ) do assert(Linter.lint(bad, dup).diagnostics.size == 1)
      for good <- Seq(
        "import a.*\nimport a.B as C",
        "import a.*\nimport a.{B as C}",
        "import a.*\nimport a.{B as _}",
        "import a.{B as _, *}",
        "import a.{B as C, *}",
        "import a.*\nimport a.given",
        "import a.*\nimport a.given Foo",
        "import a.given\nimport a.B",
        "import a.{given, *}",
        "import a.*\nimport a.b.C",
        "object A { import p.* }\nobject B { import p.X }",
        "object O { import p.*; def f = { import p.X; 1 } }"
      ) do assert(Linter.lint(good, dup).diagnostics.isEmpty)
    }
  }

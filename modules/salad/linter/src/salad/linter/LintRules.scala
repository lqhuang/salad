package salad.linter

import org.treesitter.TSNode

final case class LintRule private[salad] (
    id: String, description: String, upstream: String,
    approximate: Boolean = false, defaultSeverity: Severity = Severity.Off,
    options: Map[String, ujson.Value] = Map.empty,
    private[salad] val matches: (LintDocument, TSNode, Map[String, ujson.Value]) => Boolean,
    private[salad] val correction: (LintDocument, TSNode) => Option[LintEdit] = (_, _) => None
)

private[salad] object LintRules:
  import LintDocument.*

  private def kind(id: String, kinds: Set[String], description: String, upstream: String): LintRule =
    LintRule(id, description, upstream, matches = (_, n, _) => kinds(n.getType))

  private def selection(id: String, names: Set[String], description: String, upstream: String): LintRule =
    LintRule(id, description, upstream, approximate = true,
      matches = (d, n, _) => d.selected(n).exists((_, name) => names(name)))

  private def chain(id: String, inner: Set[String], outer: Set[String], suggestion: String, upstream: String): LintRule =
    LintRule(id, suggestion, upstream, approximate = true,
      matches = (d, n, _) => d.selected(n).exists { (receiver, name) =>
        outer(name) && d.method(receiver).exists((_, method) => inner(method))
      })

  private def limit(id: String, kinds: Set[String], maximum: Int, description: String, upstream: String)
      (measure: (LintDocument, TSNode) => Int): LintRule =
    LintRule(id, description, upstream, options = Map("maximum" -> ujson.Num(maximum)),
      matches = (d, n, opts) => kinds(n.getType) && measure(d, n) > opts("maximum").num.toInt)

  private def params(n: TSNode): Vector[TSNode] = children(n)
    .filter(c => Set("parameters", "class_parameters")(c.getType)).flatMap(named)

  private def members(n: TSNode): Vector[TSNode] =
    children(n).filter(c => Set("template_body", "enum_body")(c.getType)).flatMap(named)

  private def isCase(n: TSNode): Boolean = n.getType == "class_definition" && token(n, "case").nonEmpty

  private def finalObject(n: TSNode): Boolean = n.getType == "final" &&
    n.getParent.getType == "modifiers" && n.getParent.getParent.getType == "object_definition"

  private def redundantVal(d: LintDocument, n: TSNode): Boolean =
    if n.getType != "val" || n.getParent.getType != "class_parameter" then false
    else
      val param = n.getParent
      val list = param.getParent
      val owner = list.getParent
      isCase(owner) && children(owner).find(_.getType == "class_parameters").exists(_.equals(list)) &&
        !children(list).exists(c => Set("implicit", "using")(c.getType)) &&
        !children(param).exists(c => Set("modifiers", "annotation")(c.getType))

  private val templateContainers = Set("template_body", "with_template_body", "enum_body", "package_clause", "compilation_unit")

  private def localMethod(n: TSNode): Boolean =
    ancestors(n).takeWhile(a => !types(a.getType)).exists(a =>
      functions(a.getType) || Set("val_definition", "var_definition", "lambda_expression", "block", "indented_block")(a.getType))

  private def booleanBranch(d: LintDocument, n: TSNode): Boolean =
    if n.getType == "boolean_literal" then true
    else Set("block", "indented_block", "parenthesized_expression")(n.getType) &&
      named(n).size == 1 && booleanBranch(d, named(n).head)

  val all: Vector[LintRule] = Vector(
    kind("NoNull", Set("null_literal"), "Avoid literal null, including null comparisons", "Scalastyle Null; WartRemover Null (literal subset)"),
    LintRule("NoVar", "Avoid mutable variable declarations and parameters", "Scalastyle Var; WartRemover Var",
      matches = (_, n, _) => n.getType == "var"),
    kind("NoReturn", Set("return_expression"), "Avoid explicit return", "WartRemover Return"),
    kind("NoThrow", Set("throw_expression"), "Avoid explicit throw", "WartRemover Throw"),
    kind("NoWhile", Set("while_expression", "do_while_expression"), "Avoid while loops", "WartRemover While"),
    LintRule("NoDefaultArguments", "Avoid default parameter values", "WartRemover DefaultArguments",
      matches = (_, n, _) => Set("parameter", "class_parameter")(n.getType) && field(n, "default_value").nonEmpty),
    LintRule("NoImplicitParameters", "Avoid implicit or using parameter clauses", "WartRemover ImplicitParameter",
      matches = (_, n, _) => Set("parameters", "class_parameters")(n.getType) &&
        children(n).exists(c => Set("implicit", "using")(c.getType))),
    kind("NoStructuralType", Set("structural_type", "refinement"), "Avoid structural type refinements", "Scalastyle StructuralType"),
    kind("NoTypeProjection", Set("projected_type"), "Avoid type projections", "Scalafix TypeProjection"),
    LintRule("NoWildcardImport", "Avoid wildcard imports", "Scalastyle Imports",
      matches = (_, n, _) => n.getType == "namespace_wildcard" && ancestors(n).exists(_.getType == "import_declaration")),
    LintRule("NoBlockImport", "Keep imports outside expression blocks", "Scalastyle BlockImport",
      matches = (_, n, _) => n.getType == "import_declaration" &&
        ancestors(n).takeWhile(a => !templateContainers(a.getType) && !types(a.getType)).exists(a =>
          Set("block", "indented_block", "lambda_expression")(a.getType) || functions(a.getType))),
    LintRule("NoForLoop", "Use for comprehensions with yield instead of for loops", "Scalastyle ForLoop",
      matches = (_, n, _) => n.getType == "for_expression" && token(n, "yield").isEmpty),
    LintRule("NoFinalize", "Do not declare a finalize method", "Scalastyle NoFinalize",
      matches = (d, n, _) => functions(n.getType) && d.name(n) == "finalize"),
    LintRule("NoClone", "Do not declare a clone method", "Scalastyle NoClone",
      matches = (d, n, _) => functions(n.getType) && d.name(n) == "clone"),
    LintRule("NoAbstractClass", "Prefer traits to abstract classes", "Scalastyle AbstractClass",
      matches = (d, n, _) => n.getType == "class_definition" && d.modifiers(n)("abstract")),
    LintRule("FinalCaseClass", "Declare case classes final or sealed", "WartRemover FinalCaseClass",
      matches = (d, n, _) => isCase(n) && !d.modifiers(n).exists(Set("final", "sealed"))),
    LintRule("RedundantFinalObject", "The final modifier on an object is redundant", "Scalafix FinalObjectWarn",
      defaultSeverity = Severity.Warning, matches = (_, n, _) => finalObject(n), correction = (d, n) => d.deleteToken(n)),
    LintRule("RedundantCaseClassVal", "The val modifier on this first-list case class parameter is redundant", "Scalafix RedundantCaseClassVal (class subset)",
      defaultSeverity = Severity.Warning, matches = (d, n, _) => redundantVal(d, n), correction = (d, n) => d.deleteToken(n)),
    LintRule("PublicMethodType", "Add an explicit return type to a non-private, non-protected method", "Scalastyle PublicMethodsHaveType",
      options = Map("ignoreOverride" -> ujson.Bool(false)), matches = (d, n, opts) =>
        n.getType == "function_definition" && d.rawName(n) != "this" && !localMethod(n) && field(n, "return_type").isEmpty &&
          !d.modifiers(n).exists(Set("private", "protected")) && !(opts("ignoreOverride").bool && d.modifiers(n)("override"))),
    limit("ParameterNumber", functions ++ Set("class_definition", "trait_definition", "enum_definition", "full_enum_case"), 8, "Parameter count exceeds maximum", "Scalastyle ParameterNumber")((_, n) => params(n).size),
    limit("MethodLength", Set("function_definition"), 50, "Method span exceeds maximum lines, including comments and blanks", "Scalastyle MethodLength")(
      (_, n) => n.getEndPoint.getRow - n.getStartPoint.getRow + 1),
    limit("NumberOfMethods", types, 30, "Direct method count exceeds maximum", "Scalastyle NumberOfMethodsInType")(
      (_, n) => members(n).count(c => functions(c.getType))),
    limit("NumberOfTypes", Set("compilation_unit"), 1, "Top-level type count exceeds maximum (companions count separately)", "Scalastyle NumberOfTypes; Scalafix SeparateEachFileWarn")(
      (_, n) => descendants(n).count(c => types(c.getType) &&
        ancestors(c).forall(a => Set("compilation_unit", "package_clause", "template_body")(a.getType)))),
    LintRule("ClassNames", "Type name does not match the configured pattern", "Scalastyle ClassNames",
      options = Map("pattern" -> ujson.Str("[A-Z][A-Za-z0-9]*")), matches = (d, n, opts) =>
        types(n.getType) && !d.name(n).matches(opts("pattern").str)),
    LintRule("LocalOverloading", "Multiple direct methods have the same name; inherited overloads are not checked", "WartRemover Overloading (local syntactic subset)",
      matches = (d, n, _) => functions(n.getType) && d.rawName(n) != "this" &&
        named(n.getParent).count(c => functions(c.getType) && d.rawName(c) != "this" && d.name(c) == d.name(n)) > 1),
    LintRule("CaseClassCopy", "Do not define copy directly in a case class", "Scalafix CaseClassExplicitCopy",
      matches = (d, n, _) => functions(n.getType) && d.name(n) == "copy" &&
        n.getParent.getType == "template_body" && isCase(n.getParent.getParent)),
    LintRule("ProtectedInObject", "Protected member declared directly in an object", "Scalafix ProtectedInObject",
      matches = (_, n, _) => n.getType == "protected" &&
        ancestors(n).find(a => types(a.getType)).exists(_.getType == "object_definition")),
    LintRule("BooleanIf", "Both if branches are boolean literals; review whether the conditional is needed", "Scalastyle RedundantIf",
      matches = (d, n, _) => n.getType == "if_expression" &&
        field(n, "consequence").exists(booleanBranch(d, _)) && field(n, "alternative").exists(booleanBranch(d, _))),
    LintRule("CompareSameSyntax", "Comparison repeats the same syntax; evaluation or custom equality can still differ", "Scalafix CompareSameValue",
      matches = (d, n, _) => n.getType == "infix_expression" &&
        field(n, "operator").exists(o => Set("==", "!=", "===", "eq", "ne", "equals")(d.text(o))) &&
        field(n, "left").exists(a => field(n, "right").exists(b => d.same(a, b))) &&
        !descendants(n).exists(c => c.getType == "wildcard" || c.getType == "_")),
    LintRule("NoLiteralFinalVal", "A final val with an untyped literal initializer can expose a constant type", "WartRemover FinalVal (literal subset)",
      matches = (d, n, _) => n.getType == "val_definition" && d.modifiers(n)("final") && field(n, "type").isEmpty &&
        field(n, "value").exists(v => Set("integer_literal", "floating_point_literal", "string", "boolean_literal", "character_literal")(v.getType))),
    LintRule("ForbiddenImport", "Import matches a forbidden path prefix", "Scalastyle Imports",
      options = Map("prefixes" -> ujson.Arr("sun", "scala.collection.mutable")), matches = (d, n, opts) =>
        n.getType == "import_declaration" && importPaths(d, n).exists { path =>
          val normalized = path.stripPrefix("_root_.")
          opts("prefixes").arr.exists { prefix =>
            val p = prefix.str
            path == p || path.startsWith(p + ".") || normalized == p || normalized.startsWith(p + ".")
          }
        }),
    limit("CyclomaticComplexity", Set("function_definition"), 10, "Syntactic decision count exceeds maximum", "Scalastyle CyclomaticComplexity")(
      (d, n) => 1 + ownBody(n).count(c => Set("if_expression", "while_expression", "do_while_expression", "for_expression", "case_clause")(c.getType) ||
        (c.getType == "infix_expression" && field(c, "operator").exists(o => Set("&&", "||")(d.text(o)))))),
    LintRule("MagicNumber", "Name integer literals other than the configured exceptions", "Scalastyle MagicNumber",
      options = Map("ignore" -> ujson.Arr("-1", "0", "1", "2")), matches = (d, n, opts) =>
        n.getType == "integer_literal" && {
          val value = if n.getParent.getType == "prefix_expression" then n.getParent else n
          val parent = value.getParent
          !(parent.getType == "val_definition" && field(parent, "value").exists(_.equals(value))) &&
            !opts("ignore").arr.exists(v => integerValue(v.str) == integerValue(d.text(value)))
        }),
    LintRule("RepeatedStringLiteral", "Repeated identical nonempty string literal spelling exceeds maximum", "Scalastyle MultipleStringLiterals (lexical subset)",
      options = Map("maximum" -> ujson.Num(1)), matches = (d, n, opts) =>
        n.getType == "string" && d.stringLiterals.get(d.text(n)).exists { occurrences =>
          occurrences.size > opts("maximum").num.toInt && occurrences.head.equals(n)
        }),
    LintRule("BooleanComparison", "Review equality comparison with a boolean literal", "Scalastyle SimplifyBooleanExpression (equality subset)",
      matches = (d, n, _) => n.getType == "infix_expression" &&
        field(n, "operator").exists(o => Set("==", "!=")(d.text(o))) &&
        Seq("left", "right").exists(f => field(n, f).exists(_.getType == "boolean_literal"))),
    LintRule("EmptyObject", "Object has no parents or members; it may still be part of the public API", "Scalafix RemoveEmptyObject (diagnostic only)",
      matches = (d, n, _) => n.getType == "object_definition" && d.modifiers(n).isEmpty &&
        !children(n).exists(c => Set("extends_clause", "annotation")(c.getType)) && members(n).isEmpty),
    LintRule("ImplicitDefinitions", "Avoid legacy implicit modifiers on definitions", "Scalafix Implicit",
      matches = (_, n, _) => n.getType == "implicit" && n.getParent.getType == "modifiers"),
    LintRule("LowercasePatternMatch", "Lowercase pattern in case clause binds a variable instead of matching a constant", "Scalastyle LowercasePatternMatch",
      matches = (d, n, _) => n.getType == "identifier" && n.getParent.getType == "case_clause" &&
        field(n.getParent, "pattern").exists(_.equals(n)) && {
          val raw = d.text(n)
          !raw.startsWith("`") && raw.headOption.exists(_.isLower)
        }),
    LintRule("DuplicateWildcardImport", "Import duplicates a wildcard import of the same prefix in this scope", "Scalafix DuplicateWildcardImport",
      matches = (d, n, _) => n.getType == "import_declaration" && duplicateWildcardImport(d, n)),
    LintRule("EnumDerivesCanEqual", "Enum declaration lacks an explicit derives CanEqual clause; aliases and companion givens are not checked", "Scalafix EnumDerivesCanEqual",
      approximate = true, matches = (d, n, _) => n.getType == "enum_definition" && !derivesCanEqual(d, n)),
    LintRule("CatchThrowable", "A catch pattern names Throwable and may catch fatal errors", "WartRemover CatchThrowable; Scalafix ThrowableToNonFatal",
      approximate = true, matches = (d, n, _) => n.getType == "typed_pattern" &&
        field(n, "type").exists(t => Set("Throwable", "java.lang.Throwable", "scala.Throwable")(d.text(t))) &&
        ancestors(n).find(a => Set("catch_clause", "match_expression", "lambda_expression")(a.getType)).exists(_.getType == "catch_clause")),
    LintRule("EmptyInterpolation", "An s or f interpolation has no interpolated expressions", "Scalastyle EmptyInterpolatedString; Scalafix RemoveStringInterpolation",
      approximate = true, matches = (d, n, _) => n.getType == "interpolated_string_expression" &&
        named(n).headOption.exists(c => Set("s", "f")(d.text(c))) && !descendants(n).exists(_.getType == "interpolation")),
    LintRule("ScalaApp", "A parent type is spelled App; prefer an explicit entry point", "WartRemover ScalaApp; Scalafix ScalaApp",
      approximate = true, matches = (d, n, _) => n.getType == "extends_clause" &&
        named(n).exists(t => Set("App", "scala.App", "_root_.scala.App")(d.text(t)))),
    LintRule("Enumeration", "A parent type is spelled Enumeration; consider Scala 3 enums", "WartRemover Enumeration",
      approximate = true, matches = (d, n, _) => n.getType == "extends_clause" &&
        named(n).exists(t => Set("Enumeration", "scala.Enumeration", "_root_.scala.Enumeration")(d.text(t)))),
    LintRule("JavaURLConstructors", "A constructor is spelled URL; review URL construction", "WartRemover JavaNetURLConstructors; Scalafix JavaURLConstructorsWarn",
      approximate = true, matches = (d, n, _) => n.getType == "instance_expression" &&
        named(n).headOption.exists(t => Set("URL", "java.net.URL", "_root_.java.net.URL")(d.text(t)))),
    LintRule("GlobalExecutionContext", "Review explicit ExecutionContext.global-shaped access or import", "WartRemover GlobalExecutionContext",
      approximate = true, matches = (d, n, _) =>
        d.selected(n).exists((r, m) => m == "global" && Set("ExecutionContext", "ExecutionContext.Implicits", "scala.concurrent.ExecutionContext", "scala.concurrent.ExecutionContext.Implicits")(d.text(r))) ||
          (n.getType == "import_declaration" && importPaths(d, n).exists(p =>
            Set("scala.concurrent.ExecutionContext.global", "scala.concurrent.ExecutionContext.Implicits.global", "scala.concurrent.ExecutionContext.Implicits")(p)))),
    LintRule("EqualsHashCode", "Only one of equals or hashCode is declared directly; inherited members are not checked", "Scalastyle EqualsHashCode (local name subset)",
      approximate = true, matches = (d, n, _) => types(n.getType) && {
        val methods = members(n).filter(c => functions(c.getType)).map(d.name).toSet
        methods("equals") != methods("hashCode")
      }),
    selection("AsInstanceOf", Set("asInstanceOf"), "Avoid asInstanceOf selections", "WartRemover AsInstanceOf"),
    selection("IsInstanceOf", Set("isInstanceOf"), "Avoid isInstanceOf selections", "WartRemover IsInstanceOf"),
    selection("PartialGet", Set("get"), "A get selection may be a partial Option or Try access", "WartRemover OptionPartial; TryPartial; EitherProjectionPartial"),
    selection("IterablePartial", Set("head", "last", "tail", "init", "reduce", "reduceLeft", "reduceRight"), "This collection-like selection may fail on empty input", "WartRemover IterableOps"),
    selection("ToString", Set("toString"), "Review explicit toString selections", "WartRemover ToString; ArrayToString"),
    selection("Equals", Set("equals"), "Review explicit equals selections", "WartRemover Equals; ArrayEquals"),
    selection("OrNull", Set("orNull"), "An orNull selection may introduce null", "WartRemover Null"),
    LintRule("TripleQuestionMark", "A reference named ??? may be an unimplemented expression", "WartRemover TripleQuestionMark; Scalastyle NotImplementedErrorUsage",
      approximate = true, matches = (d, n, _) => Set("identifier", "operator_identifier")(n.getType) && d.unquote(d.text(n)) == "???" &&
        !field(n.getParent, "name").exists(_.equals(n))),
    LintRule("ExplicitAny", "Explicit type syntax names Any; aliases and inferred types are not checked", "WartRemover Any",
      approximate = true, matches = (d, n, _) => n.getType == "type_identifier" && d.text(n) == "Any"),
    LintRule("ExplicitAnyVal", "Explicit type syntax names AnyVal; aliases and inferred types are not checked", "WartRemover AnyVal",
      approximate = true, matches = (d, n, _) => n.getType == "type_identifier" && d.text(n) == "AnyVal"),
    LintRule("ExplicitNothing", "Explicit type syntax names Nothing; aliases and inferred types are not checked", "WartRemover Nothing",
      approximate = true, matches = (d, n, _) => n.getType == "type_identifier" && d.text(n) == "Nothing"),
    LintRule("ThreadSleep", "Thread.sleep-shaped access may block a thread", "WartRemover ThreadSleep",
      approximate = true, matches = (d, n, _) => d.selected(n).exists((r, m) => m == "sleep" && Set("Thread", "java.lang.Thread", "_root_.java.lang.Thread")(d.text(r)))),
    LintRule("Println", "Review calls named print or println", "Scalastyle Regex (console-output use case)",
      approximate = true, matches = (d, n, _) => n.getType == "call_expression" &&
        field(n, "function").exists(f => Set("print", "println", "Console.print", "Console.println", "Predef.print", "Predef.println")(d.text(f)))),
    LintRule("GetOrElseNull", "A getOrElse(null) call may introduce null", "WartRemover GetOrElseNull",
      approximate = true, matches = (d, n, _) => n.getType == "call_expression" && d.method(n).exists(_._2 == "getOrElse") &&
        field(n, "arguments").exists(a => named(a).size == 1 && named(a).head.getType == "null_literal")),
    chain("FilterSize", Set("filter", "filterNot"), Set("size", "length"), "Consider count instead of filtering then measuring", "WartRemover FilterSize; Scalafix FilterSize"),
    chain("FilterEmpty", Set("filter", "filterNot"), Set("isEmpty", "nonEmpty"), "Consider exists or forall instead of filtering then checking emptiness", "WartRemover FilterEmpty"),
    chain("FilterHeadOption", Set("filter"), Set("headOption"), "Consider find instead of filter followed by headOption", "WartRemover FilterHeadOption"),
    chain("CollectHeadOption", Set("collect"), Set("headOption"), "Consider collectFirst instead of collect followed by headOption", "WartRemover CollectHeadOption"),
    chain("FindExists", Set("find"), Set("isDefined", "nonEmpty", "isEmpty"), "Consider exists instead of find followed by a presence check", "WartRemover FindExists; Scalafix FindExists"),
    chain("MapFlatten", Set("map"), Set("flatten"), "Consider flatMap instead of map followed by flatten", "Scalafix MapFlattenFlatMap"),
    chain("ReverseIterator", Set("reverse"), Set("iterator"), "Consider reverseIterator instead of reverse followed by iterator", "WartRemover ReverseIterator"),
    chain("ReverseFind", Set("reverse"), Set("find"), "Consider findLast instead of reversing before find", "WartRemover ReverseFind; Scalafix ReverseFind"),
    chain("SortFilter", Set("sorted", "sortBy", "sortWith"), Set("filter", "filterNot"), "Review sorting before filtering", "WartRemover SortFilter"),
    chain("SortedHead", Set("sorted", "sortBy"), Set("head", "headOption"), "Consider a minimum operation instead of sorting then taking the head", "WartRemover SortedMaxMin; SortedMaxMinOption; Scalafix UnnecessarySort"),
    chain("SortedLast", Set("sorted", "sortBy"), Set("last", "lastOption"), "Consider a maximum operation instead of sorting then taking the last element", "WartRemover SortedMaxMin; SortedMaxMinOption; Scalafix UnnecessarySort"),
    chain("DropTake", Set("drop"), Set("take"), "Consider slice instead of drop followed by take", "WartRemover DropTakeToSlice"),
    chain("MapGetOrElse", Set("get"), Set("getOrElse"), "Consider the map getOrElse operation instead of get followed by getOrElse", "WartRemover GetGetOrElse"),
    chain("MapContains", Set("get"), Set("isDefined", "nonEmpty"), "Consider contains instead of get followed by a presence check", "WartRemover MapContains; Scalafix ReplaceMapContains"),
    LintRule("MapDistinctSize", "Review map, distinct, size; a set may avoid intermediate storage", "Scalafix MapDistinctSize",
      approximate = true, matches = (d, n, _) => d.selected(n).exists { (r, m) =>
        Set("size", "length")(m) && d.method(r).exists((r2, m2) => m2 == "distinct" && d.method(r2).exists(_._2 == "map"))
      }),
    LintRule("ReverseTakeReverse", "Consider takeRight instead of reverse, take, reverse", "WartRemover ReverseTakeReverse",
      approximate = true, matches = (d, n, _) => d.selected(n).exists { (r, m) =>
        m == "reverse" && d.method(r).exists((r2, m2) => m2 == "take" && d.method(r2).exists(_._2 == "reverse"))
      })
  )

  private def ownBody(n: TSNode): Vector[TSNode] = children(n).flatMap { c =>
    if functions(c.getType) || types(c.getType) then Vector.empty else c +: ownBody(c)
  }

  private[salad] def integerValue(text: String): Option[BigInt] =
    val value = text.replace("_", "").replace(" ", "").stripSuffix("L").stripSuffix("l")
    val sign = if value.startsWith("-") then -1 else 1
    val absolute = value.stripPrefix("-").stripPrefix("+")
    scala.util.Try {
      sign * (if absolute.startsWith("0x") || absolute.startsWith("0X") then BigInt(absolute.drop(2), 16) else BigInt(absolute))
    }.toOption

  private def derivesCanEqual(d: LintDocument, n: TSNode): Boolean =
    children(n).filter(_.getType == "derives_clause").flatMap(named).exists { t =>
      val spelled = descendants(t).filter(c => !comment(c) && c.getChildCount == 0).map(c => d.unquote(d.text(c))).mkString
      Set("CanEqual", "scala.CanEqual", "_root_.scala.CanEqual")(spelled)
    }

  private final case class ImportClause(wildcardPrefix: Option[String], specificPrefix: Option[String], inlineDuplicate: Boolean)

  private def importClauses(d: LintDocument, n: TSNode): Vector[ImportClause] =
    val groups = children(n).drop(1).foldLeft(Vector(Vector.empty[TSNode])) { (acc, c) =>
      if c.getType == "," then acc :+ Vector.empty else acc.init :+ (acc.last :+ c)
    }
    groups.map { rawGroup =>
      val group = rawGroup.filterNot(comment)
      val hasGiven = group.exists(_.getType == "given")
      val (path, selectors) = group.span(c =>
        !Set("namespace_selectors", "namespace_wildcard", "as_renamed_identifier", "arrow_renamed_identifier")(c.getType))
      val base = path.map(c => d.unquote(d.text(c))).mkString.stripSuffix(".")
      selectors.headOption match
        case Some(w) if w.getType == "namespace_wildcard" =>
          val isRegularWildcard = Set("*", "_")(d.text(w))
          ImportClause(Option.when(isRegularWildcard && base.nonEmpty)(base), None, false)
        case Some(s) if s.getType == "namespace_selectors" =>
          val elems = named(s)
          val hasWildcard = elems.exists(c => c.getType == "namespace_wildcard" && Set("*", "_")(d.text(c)))
          val hasPlainIdent = elems.exists(_.getType == "identifier")
          val allPlainIdents = !children(s).exists(_.getType == "given") && elems.nonEmpty && elems.forall(_.getType == "identifier")
          ImportClause(
            Option.when(hasWildcard && base.nonEmpty)(base),
            Option.when(!hasWildcard && allPlainIdents && base.nonEmpty)(base),
            hasWildcard && hasPlainIdent
          )
        case Some(_) => ImportClause(None, None, false)
        case None =>
          val segments = group.filter(_.getType == "identifier").map(c => d.unquote(d.text(c)))
          val specific = Option.when(!hasGiven && segments.size >= 2)(segments.init.mkString("."))
          ImportClause(None, specific, false)
    }

  private def duplicateWildcardImport(d: LintDocument, n: TSNode): Boolean =
    val clauses = importClauses(d, n)
    val ownWildcards = clauses.flatMap(_.wildcardPrefix)
    if clauses.exists(_.inlineDuplicate) || ownWildcards.distinct.size < ownWildcards.size then true
    else
      val siblings = named(n.getParent).filter(_.getType == "import_declaration")
      val allWildcards = siblings.flatMap(s => importClauses(d, s).flatMap(_.wildcardPrefix)).toSet
      val earlierWildcards = siblings.takeWhile(!_.equals(n)).flatMap(s => importClauses(d, s).flatMap(_.wildcardPrefix)).toSet
      clauses.exists(c => c.specificPrefix.exists(allWildcards) || c.wildcardPrefix.exists(earlierWildcards))

  private def importPaths(d: LintDocument, n: TSNode): Vector[String] =
    // Namespace paths are sequences of identifier children, not one expression node.
    val groups = children(n).drop(1).foldLeft(Vector(Vector.empty[TSNode])) { (acc, c) =>
      if c.getType == "," then acc :+ Vector.empty else acc.init :+ (acc.last :+ c)
    }
    groups.flatMap { group =>
      val (path, selectors) = group.filterNot(comment).span(c =>
        !Set("namespace_selectors", "namespace_wildcard", "as_renamed_identifier", "arrow_renamed_identifier")(c.getType))
      val base = path.map(c => d.unquote(d.text(c))).mkString.stripSuffix(".")
      def selectedPath(selector: TSNode): String =
        val original = if selector.getType.endsWith("renamed_identifier") then named(selector).head else selector
        if original.getType == "namespace_wildcard" then base
        else Seq(base, d.unquote(d.text(original))).filter(_.nonEmpty).mkString(".")
      selectors.headOption match
        case Some(s) if s.getType == "namespace_selectors" => named(s).map(selectedPath)
        case Some(s) => Vector(selectedPath(s))
        case None => Vector(base)
    }

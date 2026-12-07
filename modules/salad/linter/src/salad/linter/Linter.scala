package salad.linter

import salad.core.ScalaGrammar

import java.nio.charset.StandardCharsets.UTF_8
import org.treesitter.*

enum Severity:
  case Off, Warning, Error
  def label: String = toString.toLowerCase(java.util.Locale.ROOT)

final case class LintEdit(startByte: Int, endByte: Int, replacement: String)
final case class LintDiagnostic(
    ruleId: String, message: String, severity: Severity,
    line: Int, column: Int, endLine: Int, endColumn: Int,
    startByte: Int, endByte: Int, approximate: Boolean, fix: Option[LintEdit]
)
final case class LintResult(source: String, diagnostics: Vector[LintDiagnostic])

private[salad] final class LintSourceError(node: TSNode, val reason: String)
    extends IllegalArgumentException(s"${node.getStartPoint.getRow + 1}:${node.getStartPoint.getColumn + 1}: $reason"):
  val startByte: Int = node.getStartByte
  val endByte: Int = node.getEndByte

object Linter:
  val rules: Vector[LintRule] = LintRules.all

  def lint(source: String, config: LintConfig = LintConfig.default, fix: Boolean = false): LintResult =
    val before = analyze(source, config)
    if !fix then LintResult(source, before)
    else
      val edits = before.flatMap(_.fix).distinct.sortBy(e => (e.startByte, e.endByte))
      require(!edits.zip(edits.drop(1)).exists((a, b) => a.endByte > b.startByte), "overlapping lint fixes")
      val bytes = source.getBytes(UTF_8)
      val result = new StringBuilder
      var offset = 0
      for edit <- edits do
        result.append(new String(bytes, offset, edit.startByte - offset, UTF_8))
        result.append(edit.replacement)
        offset = edit.endByte
      result.append(new String(bytes, offset, bytes.length - offset, UTF_8))
      val output = result.toString
      val after = if edits.isEmpty then before else analyze(output, config)
      require(!after.exists(_.fix.nonEmpty), "lint fixes are not stable")
      LintResult(output, after)

  private def analyze(source: String, config: LintConfig): Vector[LintDiagnostic] =
    val doc = new LintDocument(source)
    val suppressions = doc.suppressions
    val enabled = rules.filter(r => config.settings(r).severity != Severity.Off)
    (for
      node <- doc.nodes
      rule <- enabled
      setting = config.settings(rule)
      if rule.matches(doc, node, setting.options)
      if !suppressions.exists(s => s.ids(rule.id) && s.start <= node.getStartByte && node.getEndByte <= s.end)
    yield
      val point = node.getStartPoint
      val end = node.getEndPoint
      LintDiagnostic(rule.id, rule.description + (if rule.approximate then " (approximate: symbols and types are not resolved)" else ""),
        setting.severity, point.getRow + 1, point.getColumn + 1, end.getRow + 1, end.getColumn + 1,
        node.getStartByte, node.getEndByte, rule.approximate,
        if rule.approximate then None else rule.correction(doc, node))
    ).sortBy(d => (d.startByte, d.ruleId, d.endByte))

private[salad] final case class Suppression(ids: Set[String], start: Int, end: Int)

private[salad] final class LintDocument(val source: String):
  import LintDocument.*
  val bytes: Array[Byte] = source.getBytes(UTF_8)
  private val parser = new TSParser
  require(parser.setLanguage(ScalaGrammar.language), "incompatible Scala grammar")
  // Keep the tree alive while its nodes are being inspected; the binding owns native cleanup.
  private val tree = parser.parse(new Array[Byte](4096), null, new Utf8Reader(bytes), TSInputEncoding.TSInputEncodingUTF8)
  val root: TSNode = tree.getRootNode
  if root.hasError then
    def first(n: TSNode): TSNode = children(n).find(_.hasError).fold(n)(first)
    fail(first(root), "cannot parse Scala source")
  val nodes: Vector[TSNode] = descendants(root)
  lazy val stringLiterals: Map[String, Vector[TSNode]] = nodes.filter(n =>
    n.getType == "string" && !Set("\"\"", "\"\"\"\"\"\"")(text(n))).groupBy(text)

  def text(n: TSNode): String = new String(bytes, n.getStartByte, n.getEndByte - n.getStartByte, UTF_8)
  def fail(n: TSNode, message: String): Nothing =
    throw LintSourceError(n, message)

  def deleteToken(n: TSNode): Option[LintEdit] =
    val end = n.getEndByte
    Some(LintEdit(n.getStartByte, end + (if end < bytes.length && bytes(end) == ' '.toByte then 1 else 0), ""))

  def same(a: TSNode, b: TSNode): Boolean =
    def shape(n: TSNode): Vector[String] =
      if comment(n) then Vector.empty
      else if n.getChildCount == 0 then Vector(n.getType + ":" + text(n))
      else Vector("(" + n.getType) ++ children(n).flatMap(shape) :+ ")"
    shape(a) == shape(b)

  def modifiers(n: TSNode): Set[String] =
    children(n).filter(_.getType == "modifiers").flatMap(descendants)
      .filter(_.getChildCount == 0).map(text).toSet

  def unquote(s: String): String = s.stripPrefix("`").stripSuffix("`")

  def rawName(n: TSNode): String = field(n, "name").fold("")(text)

  def name(n: TSNode): String = unquote(rawName(n))

  def selected(n: TSNode): Option[(TSNode, String)] =
    if n.getType == "field_expression" then
      for receiver <- field(n, "value"); member <- field(n, "field") yield (receiver, unquote(text(member)))
    else None

  def invoked(n: TSNode): TSNode =
    if Set("call_expression", "generic_function")(n.getType) then field(n, "function").fold(n)(invoked)
    else n

  def method(n: TSNode): Option[(TSNode, String)] = selected(invoked(n))

  def suppressions: Vector[Suppression] =
    val directive = "(?s)salad:(ignore-file|ignore)\\s+([A-Za-z][A-Za-z0-9]*(?:\\s*,\\s*[A-Za-z][A-Za-z0-9]*)*)\\s+--\\s*(\\S.*)".r
    val code = nodes.filter(n => n.isNamed && !comment(n) && n.getType != "compilation_unit")
    nodes.filter(comment).flatMap { n =>
      val raw = text(n)
      val body = (if raw.startsWith("//") then raw.drop(2) else raw.stripPrefix("/*").stripSuffix("*/")).trim
      if !body.startsWith("salad:") then None
      else body match
        case directive(mode, names, _) =>
          val ids = names.split(",").map(_.trim).toSet
          ids.find(id => !Linter.rules.exists(_.id == id)).foreach(id => fail(n, s"unknown suppression rule: $id"))
          if mode == "ignore-file" then
            if code.exists(_.getStartByte < n.getStartByte) then fail(n, "ignore-file must precede the first code node")
            Some(Suppression(ids, 0, bytes.length))
          else
            // Preorder chooses the outermost node at the next start offset, not its identifier.
            val target = code.find(_.getStartByte >= n.getEndByte)
              .getOrElse(fail(n, "ignore has no following syntax node"))
            Some(Suppression(ids, target.getStartByte, target.getEndByte))
        case _ => fail(n, "invalid suppression; expected salad:ignore[-file] RuleId[,RuleId] -- reason")
    }

private[salad] object LintDocument:
  // tree-sitter invokes this method through JNI, including in native images.
  private final class Utf8Reader(bytes: Array[Byte]) extends TSReader:
    def read(buffer: Array[Byte], offset: Int, point: TSPoint): Int =
      val count = math.min(buffer.length, bytes.length - offset)
      System.arraycopy(bytes, offset, buffer, 0, count)
      count

  def children(n: TSNode): Vector[TSNode] = Vector.tabulate(n.getChildCount)(n.getChild)
  def comment(n: TSNode): Boolean = n.getType.contains("comment")
  def named(n: TSNode): Vector[TSNode] = children(n).filter(n => n.isNamed && !comment(n))
  def descendants(n: TSNode): Vector[TSNode] = n +: children(n).flatMap(descendants)
  def field(n: TSNode, name: String): Option[TSNode] = Option(n.getChildByFieldName(name)).filterNot(_.isNull)
  def ancestors(n: TSNode): Iterator[TSNode] = Iterator.iterate(n.getParent)(_.getParent).takeWhile(n => n != null && !n.isNull)
  def token(n: TSNode, kind: String): Option[TSNode] = children(n).find(_.getType == kind)
  val functions = Set("function_definition", "function_declaration")
  val types = Set("class_definition", "trait_definition", "object_definition", "enum_definition")

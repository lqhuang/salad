package salad.formatter

import salad.core.ScalaGrammar

import java.nio.charset.StandardCharsets.UTF_8
import org.treesitter.*

enum Profile:
  case Indentation, Braces

object Formatter:
  def format(source: String, profile: Profile, indentWidth: Int = 2): String =
    require(indentWidth == 2 || indentWidth == 4, "indentWidth must be 2 or 4")
    val parser = new TSParser
    require(parser.setLanguage(ScalaGrammar.language), "incompatible Scala grammar")
    val input = Document(source, parser, profile, indentWidth)
    val output = input.formatted
    val check = Document(output, parser, profile, indentWidth)
    if input.structure(input.root) != check.structure(check.root) then
      input.fail(input.root, "conversion would change the syntax tree")
    if check.formatted != output then input.fail(input.root, "conversion is not stable")
    output

  // tree-sitter locates this callback by name through JNI, including in the native image.
  private final class Utf8Reader(bytes: Array[Byte]) extends TSReader:
    def read(buffer: Array[Byte], offset: Int, point: TSPoint): Int =
      val count = math.min(buffer.length, bytes.length - offset)
      System.arraycopy(bytes, offset, buffer, 0, count)
      count

  private class Document(source: String, parser: TSParser, profile: Profile, indentWidth: Int):
    private val bytes = source.getBytes(UTF_8)
    private val tree = parser.parse(new Array[Byte](4096), null, Utf8Reader(bytes), TSInputEncoding.TSInputEncodingUTF8)
    val root = tree.getRootNode
    private def children(n: TSNode) = Vector.tabulate(n.getChildCount)(n.getChild)
    private def slice(a: Int, b: Int) = new String(bytes, a, b - a, UTF_8)
    private def raw(n: TSNode) = slice(n.getStartByte, n.getEndByte)
    def fail(n: TSNode, why: String): Nothing =
      val p = n.getStartPoint
      throw IllegalArgumentException(s"${p.getRow + 1}:${p.getColumn + 1}: $why")
    if root.hasError then
      def first(n: TSNode): TSNode = children(n).find(_.hasError).fold(n)(first)
      fail(first(root), "cannot parse Scala source")

    private val blocks = Set("block", "indented_block", "template_body", "case_block", "indented_cases")
    private val owners = Set("class_definition", "trait_definition", "object_definition", "function_definition",
      "val_definition", "var_definition", "if_expression", "while_expression", "for_expression", "match_expression", "case_clause")
    private def condition(n: TSNode) = n.getParent.getType match
      case "if_expression" | "while_expression" => Option(n.getParent.getChildByFieldName("condition")).exists(c => !c.isNull && c.getStartByte == n.getStartByte)
      case _ => false

    // Compare nested syntax, not just whether the result parses: a misplaced `else` can parse fine.
    def structure(n: TSNode): Vector[String] =
      val k = n.getType
      val cs = children(n)
      if k == "template_body" && cs.forall(!_.isNamed) then Vector.empty
      else if k == "case_clause" then
        val (head, body) = caseParts(cs)
        val values = body match
          case Vector(b) if blocks(b.getType) => children(b).filter(_.isNamed)
          case _ => body
        Vector("(case_clause") ++ (head ++ values).flatMap(structure) :+ ")"
      else if k == "parenthesized_expression" && condition(n) then cs.filter(_.isNamed).flatMap(structure)
      else if cs.isEmpty then Vector(k + "=" + raw(n))
      else
        val skip = if blocks(k) then Set("{", "}", ":", ";")
          else if k == "for_expression" then Set("{", "}", "(", ")", "do")
          else if k == "if_expression" || k == "while_expression" then Set("then", "do")
          else if Set("enumerators", "case_clause", "compilation_unit")(k) then Set(";") else Set.empty[String]
        val label = k match
          case "indented_block" => "block"
          case "indented_cases" => "case_block"
          case other => other
        Vector("(" + label) ++ cs.filterNot(c => skip(c.getType)).flatMap(structure) :+ ")"

    def formatted = if source.isBlank then "" else render(root, 0).stripTrailing + "\n"
    private def line(depth: Int) = "\n" + " " * (indentWidth * depth)
    private def caseParts(cs: Vector[TSNode]) =
      val (head, body) = cs.splitAt(cs.indexWhere(_.getType == "=>") + 1)
      (head, body.filter(_.isNamed))

    def render(n: TSNode, depth: Int): String =
      val k = n.getType
      val cs = children(n)
      def list(nodes: Vector[TSNode], d: Int) = nodes.map(render(_, d)).mkString(line(d))
      if Set("enum_body", "extension_definition")(k) && cs.exists(_.getType == "{") != (profile == Profile.Braces) then
        fail(n, s"unsupported conversion of $k")
      if blocks(k) then
        val braced = cs.headOption.exists(_.getType == "{")
        val wantsBraces = profile == Profile.Braces
        if !owners(n.getParent.getType) then
          if braced != wantsBraces then fail(n, s"unsupported $k in ${n.getParent.getType}")
          return generic(n, cs, depth)
        val statements = cs.filter(_.isNamed)
        if statements.isEmpty then
          if k == "template_body" && !wantsBraces then return ""
          if !wantsBraces then fail(n, "empty expression block needs braces")
          return " {}"
        val body = line(depth + 1) + list(statements, depth + 1)
        if wantsBraces then " {" + body + line(depth) + "}"
        else (if k == "template_body" then ":" else "") + body
      else if k == "for_expression" then
        val enums = cs.indexWhere(_.getType == "enumerators")
        if enums < 0 || cs.exists(c => c.getType.contains("comment")) then fail(n, "unsupported for header")
        val items = children(cs(enums)).filter(_.isNamed)
        val body = cs.last
        val keyword = if cs.exists(_.getType == "yield") then "yield" else "do"
        val header = if profile == Profile.Braces then "for {" + line(depth + 1) + list(items, depth + 1) + line(depth) + "} "
          else "for" + line(depth + 1) + list(items, depth + 1) + line(depth)
        header + keyword + (if blocks(body.getType) then "" else " ") + render(body, depth)
      else if k == "case_clause" then
        val (head, body) = caseParts(cs)
        val prefix = generic(n, head, depth)
        body match
          case Vector(b) if blocks(b.getType) => prefix + render(b, depth)
          case Vector(b) if profile == Profile.Indentation && Set("if_expression", "while_expression", "for_expression", "match_expression")(b.getType) =>
            prefix + line(depth + 1) + render(b, depth + 1)
          case Vector(b) => prefix + " " + render(b, depth)
          case _ =>
            val lines = line(depth + 1) + list(body, depth + 1)
            if profile == Profile.Braces then prefix + " {" + lines + line(depth) + "}" else prefix + lines
      else if cs.isEmpty || k.contains("string") || k.contains("comment") then raw(n)
      else generic(n, cs, depth)

    private def generic(n: TSNode, cs: Vector[TSNode], depth: Int): String =
      val out = new StringBuilder
      var end = n.getStartByte
      for (c, i) <- cs.zipWithIndex do
        val gap = slice(end, c.getStartByte)
        val prev = cs.lift(i - 1)
        // These productions expose members directly instead of a normal block node.
        val nested = n.getType match
          case "enum_body" => c.isNamed
          case "extension_definition" => n.getFieldNameForChild(i) == "body" && c.isNamed
          case "match_type" => c.getType == "type_case_clause"
          case _ => c.getType == "colon_argument" || (c.getType == "with_template_body" && !raw(c).startsWith("{"))
        val childDepth = if nested then depth + 1 else depth
        if !gap.isBlank then fail(n, s"unsupported text in ${n.getType}")
        val separator = if blocks(c.getType) then ""
          else if c.getType == "else" && prev.exists(p => blocks(p.getType)) then
            if profile == Profile.Braces then " " else line(depth)
          else if i > 0 && (gap.contains('\n') || prev.exists(p => raw(p).reverseIterator.takeWhile(_.isWhitespace).contains('\n'))) then line(childDepth)
          else if condition(c) || prev.exists(condition) then " "
          else if prev.exists(p => Set("=", "=>", "<-", "then", "else", "do", "yield", ",", ":")(p.getType)) ||
              Set("=", "=>", "<-")(c.getType) || (n.getType == "infix_expression" && i > 0) then " "
          else if gap.nonEmpty then " " else ""
        out.append(separator)
        if c.getType == "parenthesized_expression" && condition(c) && children(c).count(_.isNamed) == 1 then
          out.append(render(children(c).find(_.isNamed).get, depth))
        else out.append(render(c, childDepth))
        if Set("if_expression", "while_expression")(n.getType) && condition(c) && !cs.exists(x => Set("then", "do")(x.getType)) then
          out.append(if n.getType == "if_expression" then " then" else " do")
        end = c.getEndByte
      out.toString

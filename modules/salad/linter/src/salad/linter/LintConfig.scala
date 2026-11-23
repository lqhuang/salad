package salad.linter

final case class LintSetting(severity: Severity, options: Map[String, ujson.Value])

final class LintConfig private (overrides: Map[String, LintSetting]):
  def settings(rule: LintRule): LintSetting = overrides.getOrElse(rule.id, LintSetting(rule.defaultSeverity, rule.options))

object LintConfig:
  val default: LintConfig = new LintConfig(Map.empty)

  def fromJson(value: ujson.Value): LintConfig =
    def obj(v: ujson.Value, label: String): collection.Map[String, ujson.Value] = v match
      case o: ujson.Obj => o.value
      case _ => throw IllegalArgumentException(s"$label must be an object")
    def known(keys: Iterable[String], allowed: Set[String], label: String): Unit =
      keys.find(k => !allowed(k)).foreach(k => throw IllegalArgumentException(s"unknown $label: $k"))
    def severity(v: ujson.Value): Severity = v match
      case ujson.Str("error") => Severity.Error
      case ujson.Str("warning") => Severity.Warning
      case ujson.Str("off") => Severity.Off
      case _ => throw IllegalArgumentException("severity must be error, warning, or off")

    val lint = obj(value, "lint")
    known(lint.keys, Set("rules"), "lint key")
    val rules = obj(lint.getOrElse("rules", ujson.Obj()), "lint.rules")
    val byId = Linter.rules.map(r => r.id -> r).toMap
    known(rules.keys, byId.keySet, "rule ID")
    new LintConfig(rules.iterator.map { (id, v) =>
      val rule = byId(id)
      val settings = v match
        case s: ujson.Str => LintSetting(severity(s), rule.options)
        case _ =>
          val entry = obj(v, s"lint.rules.$id")
          known(entry.keys, Set("severity", "options"), s"$id setting")
          val options = obj(entry.getOrElse("options", ujson.Obj()), s"$id.options")
          known(options.keys, rule.options.keySet, s"$id option")
          options.foreach { (key, value) =>
            val valid = (rule.options(key), value) match
              case (_: ujson.Num, ujson.Num(n)) => n >= 0 && n <= Int.MaxValue && n == n.toInt.toDouble
              case (_: ujson.Str, _: ujson.Str) => true
              case (_: ujson.Bool, _: ujson.Bool) => true
              case (_: ujson.Arr, a: ujson.Arr) => a.value.forall(_.isInstanceOf[ujson.Str])
              case _ => false
            require(valid, s"invalid $id option: $key")
            if key == "pattern" then
              try java.util.regex.Pattern.compile(value.str)
              catch case _: java.util.regex.PatternSyntaxException => throw IllegalArgumentException(s"invalid $id pattern")
            if key == "ignore" then
              require(value.arr.forall(v => LintRules.integerValue(v.str).nonEmpty), s"invalid $id ignore: expected integer spellings")
            if key == "prefixes" then
              require(value.arr.forall(v => v.str.nonEmpty && v.str.split("\\.", -1).forall(_.nonEmpty)), s"invalid $id prefixes")
          }
          LintSetting(severity(entry.getOrElse("severity", ujson.Str("error"))), rule.options ++ options)
      id -> settings
    }.toMap)

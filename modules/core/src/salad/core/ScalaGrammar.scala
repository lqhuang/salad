package salad.core

import org.treesitter.TSLanguage
import org.treesitter.utils.NativeUtils

private[salad] object ScalaGrammar:
  lazy val language: TSLanguage =
    val lib = NativeUtils.libFile("lib/tree-sitter-scala").toAbsolutePath.toString
    TSLanguage.load(lib, "tree_sitter_scala")

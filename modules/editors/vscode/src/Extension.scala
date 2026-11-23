package salad.editors.vscode

import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel
import scala.scalajs.js.Dynamic.{literal as obj}

object Extension:
  type D = js.Dynamic

  @JSExportTopLevel("register")
  def register(api: D, ctx: D, engine: D): Unit =
    val workspace = api.workspace
    val diagnostics = api.languages.createDiagnosticCollection("salad")
    def keep(value: D): Unit = { ctx.subscriptions.push(value); () }
    def eligible(doc: D): Boolean = doc.languageId.asInstanceOf[String] == "scala" && doc.uri.scheme.asInstanceOf[String] == "file"
    def current(doc: D, version: Int): Boolean = !doc.isClosed.asInstanceOf[Boolean] && doc.version.asInstanceOf[Int] == version
    def run(doc: D, action: String): D =
      val folder = workspace.getWorkspaceFolder(doc.uri)
      engine.run(action, doc.getText(), doc.uri.fsPath, if js.isUndefined(folder) then js.undefined else folder.uri.fsPath)

    val lint: js.Function1[D, Unit] = doc =>
      if eligible(doc) then
        val version = doc.version.asInstanceOf[Int]
        val success: js.Function1[D, Unit] = rows =>
          if current(doc, version) then
            val items = rows.asInstanceOf[js.Array[D]].map { row =>
              val range = js.Dynamic.newInstance(api.Range)(row.line, row.column, row.endLine, row.endColumn)
              val severity = if row.severity.asInstanceOf[String] == "error" then api.DiagnosticSeverity.Error else api.DiagnosticSeverity.Warning
              val item = js.Dynamic.newInstance(api.Diagnostic)(range, row.message, severity)
              item.code = row.ruleId
              item.source = "salad"
              item
            }
            diagnostics.set(doc.uri, items)
        val failure: js.Function1[D, Unit] = err =>
          if current(doc, version) then
            diagnostics.delete(doc.uri)
            engine.report(err)
        run(doc, "lint").`then`(success).`catch`(failure)

    val format: js.Function3[D, D, D, D] = (doc, _, token) =>
      val version = doc.version.asInstanceOf[Int]
      val edited: js.Function1[String, js.Array[D]] = text =>
        if !current(doc, version) || token.isCancellationRequested.asInstanceOf[Boolean] || doc.getText().asInstanceOf[String] == text then js.Array()
        else
          val range = js.Dynamic.newInstance(api.Range)(doc.positionAt(0), doc.positionAt(doc.getText().asInstanceOf[String].length))
          js.Array(api.TextEdit.replace(range, text))
      run(doc, "fmt").`then`(edited)

    keep(diagnostics)
    keep(api.languages.registerDocumentFormattingEditProvider(obj(language = "scala", scheme = "file"), obj(provideDocumentFormattingEdits = format)))
    keep(api.commands.registerCommand("salad.updateBinary", engine.update))
    keep(workspace.onDidOpenTextDocument(lint))
    keep(workspace.onDidSaveTextDocument(lint))
    val close: js.Function1[D, Unit] = doc => { diagnostics.delete(doc.uri); () }
    keep(workspace.onDidCloseTextDocument(close))
    workspace.textDocuments.asInstanceOf[js.Array[D]].foreach(doc => lint(doc))

package salad.editors.vscode

import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel
import scala.scalajs.js.Dynamic.{literal as obj}

object Extension:
  type D = js.Dynamic

  @JSExportTopLevel("serverScopes")
  def serverScopes(api: D): js.Dictionary[D] =
    val workspace = api.workspace
    val parents = js.Set.empty[String]
    workspace.workspaceFolders.asInstanceOf[js.UndefOr[js.Array[D]]].foreach(_.foreach { folder =>
      val parent = workspace.getWorkspaceFolder(api.Uri.joinPath(folder.uri, ".."))
      if !js.isUndefined(parent) && parent.uri.toString != folder.uri.toString then parents.add(parent.uri.toString)
    })
    val scopes = js.Dictionary.empty[D]
    workspace.textDocuments.asInstanceOf[js.Array[D]].foreach { doc =>
      if doc.languageId.asInstanceOf[String] == "scala" && doc.uri.scheme.asInstanceOf[String] == "file" then
        val folder = workspace.getWorkspaceFolder(doc.uri)
        // A recursive selector in a parent workspace would also register for its nested workspaces.
        val recursive = !js.isUndefined(folder) && !parents.contains(folder.uri.toString)
        val base = if recursive then folder.uri else api.Uri.joinPath(doc.uri, "..")
        scopes(base.toString) = obj(base = base, folder = folder, pattern = if recursive then "**/*" else "*")
    }
    scopes

package salad.cli

import java.io.{InputStream, OutputStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Arrays, List as JList}
import java.util.concurrent.{CancellationException, CompletableFuture, Executors, Future}
import java.util.function.Function
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.eclipse.lsp4j.*
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.{ResponseError, ResponseErrorCode}
import org.eclipse.lsp4j.launch.LSPLauncher
import org.eclipse.lsp4j.services.{LanguageClient, LanguageServer, TextDocumentService, WorkspaceService}
import salad.formatter.Formatter
import salad.linter.{LintSourceError, Linter, Severity}

private[cli] object SaladLanguageServer:
  def run(lint: Boolean, layout: Main.Layout, in: InputStream, out: OutputStream): Int =
    Using.resource(Executors.newVirtualThreadPerTaskExecutor()) { executor =>
      val listener = new CompletableFuture[Future[Void]]
      val server = new SaladLanguageServer(lint, layout, () => listener.join().cancel(true))
      val launcher = LSPLauncher.createServerLauncher(server, in, out, executor, Function.identity())
      server.client = launcher.getRemoteProxy
      val running = launcher.startListening()
      listener.complete(running)
      try running.get()
      catch case _: CancellationException => () // exit stops the reader even if the editor keeps stdin open.
      if server.state == State.Shutdown then 0 else 1
    }

  private enum State:
    case New, Running, Shutdown

  // Tree-sitter offsets are UTF-8 bytes. LSP columns count UTF-16 units and exclude line endings.
  private class Positions(text: String):
    private val bytes = text.getBytes(UTF_8)
    private val starts = Array(0) ++ bytes.indices.collect {
      case i if bytes(i) == '\n' || (bytes(i) == '\r' && (i + 1 == bytes.length || bytes(i + 1) != '\n')) => i + 1
    }
    def apply(offset: Int): Position =
      val index = Arrays.binarySearch(starts, offset)
      val line = if index >= 0 then index else -index - 2
      val end = if offset > 0 && offset < bytes.length && bytes(offset - 1) == '\r' && bytes(offset) == '\n' then offset - 1 else offset
      new Position(line, new String(bytes, starts(line), end - starts(line), UTF_8).length)
    def range(from: Int, to: Int): Range = new Range(apply(from), apply(to))
    def whole: Range = range(0, bytes.length)

private[cli] final class SaladLanguageServer(lint: Boolean, layout: Main.Layout, stop: () => Unit)
    extends LanguageServer, TextDocumentService, WorkspaceService:
  import SaladLanguageServer.*

  // LSP4J dispatches these handlers in wire order on one reader thread.
  private case class Buffer(version: Int, text: Option[String])
  private val documents = mutable.Map.empty[String, Buffer]
  private var client: LanguageClient = scala.compiletime.uninitialized
  private var state = State.New

  override def getTextDocumentService(): TextDocumentService = this
  override def getWorkspaceService(): WorkspaceService = this
  override def didChangeConfiguration(params: DidChangeConfigurationParams): Unit = ()
  override def didChangeWatchedFiles(params: DidChangeWatchedFilesParams): Unit = ()
  override def didSave(params: DidSaveTextDocumentParams): Unit = ()

  private def fail(code: ResponseErrorCode, message: String): Nothing =
    throw new ResponseErrorException(new ResponseError(code, message, null))

  private def requireRunning(): Unit = state match
    case State.New => fail(ResponseErrorCode.ServerNotInitialized, "Initialize Salad first")
    case State.Shutdown => fail(ResponseErrorCode.InvalidRequest, "Salad is shutting down")
    case State.Running => ()

  override def initialize(params: InitializeParams): CompletableFuture[InitializeResult] =
    if state != State.New then fail(ResponseErrorCode.InvalidRequest, "Salad already received initialize")
    val capabilities = new ServerCapabilities
    capabilities.setTextDocumentSync(TextDocumentSyncKind.Full)
    capabilities.setPositionEncoding(PositionEncodingKind.UTF16)
    if !lint then capabilities.setDocumentFormattingProvider(true)
    state = State.Running
    CompletableFuture.completedFuture(new InitializeResult(capabilities))

  override def shutdown(): CompletableFuture[Object] =
    requireRunning()
    state = State.Shutdown
    documents.clear()
    CompletableFuture.completedFuture(null)

  override def exit(): Unit = stop()

  override def didOpen(params: DidOpenTextDocumentParams): Unit =
    val doc = params.getTextDocument
    if state == State.Running && doc.getLanguageId == "scala" then
      update(doc.getUri, doc.getVersion, Some(doc.getText))

  override def didChange(params: DidChangeTextDocumentParams): Unit =
    val id = params.getTextDocument
    for
      doc <- documents.get(id.getUri) if id.getVersion > doc.version
      change <- params.getContentChanges.asScala.lastOption
    do
      // An unexpected ranged edit invalidates the snapshot. Never format stale text over a newer edit.
      update(id.getUri, id.getVersion, Option.when(change.getRange == null)(change.getText))

  private def update(uri: String, version: Int, text: Option[String]): Unit =
    documents(uri) = Buffer(version, text)
    if lint then
      val findings = text.fold(JList.of[Diagnostic]())(diagnostics)
      client.publishDiagnostics(new PublishDiagnosticsParams(uri, findings, version))

  override def didClose(params: DidCloseTextDocumentParams): Unit =
    val uri = params.getTextDocument.getUri
    if documents.remove(uri).isDefined && lint then
      client.publishDiagnostics(new PublishDiagnosticsParams(uri, JList.of()))

  override def formatting(params: DocumentFormattingParams): CompletableFuture[JList[? <: TextEdit]] =
    requireRunning()
    if lint then fail(ResponseErrorCode.MethodNotFound, "The lint server does not format documents")
    val uri = params.getTextDocument.getUri
    val text = documents.get(uri).flatMap(_.text).getOrElse(fail(ResponseErrorCode.InvalidParams, s"No synchronized Scala document: $uri"))
    val formatted = try Formatter.format(text, layout.profile, layout.indentWidth)
    catch case e: IllegalArgumentException => fail(ResponseErrorCode.RequestFailed, e.getMessage)
    val edits = if formatted == text then JList.of[TextEdit]()
      else JList.of(new TextEdit(new Positions(text).whole, formatted))
    CompletableFuture.completedFuture(edits)

  private def diagnostics(text: String): JList[Diagnostic] =
    lazy val positions = new Positions(text)
    try
      Linter.lint(text, layout.lint).diagnostics.map { d =>
        val severity = if d.severity == Severity.Error then DiagnosticSeverity.Error else DiagnosticSeverity.Warning
        new Diagnostic(positions.range(d.startByte, d.endByte), d.message, severity, "salad", d.ruleId)
      }.asJava
    catch case e: LintSourceError =>
      JList.of(new Diagnostic(positions.range(e.startByte, e.endByte), e.reason, DiagnosticSeverity.Error, "salad"))

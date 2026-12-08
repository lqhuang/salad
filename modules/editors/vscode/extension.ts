import * as vscode from 'vscode'
import path from 'node:path'
import process from 'node:process'
import { LanguageClient } from 'vscode-languageclient/node'
import { serverScopes } from '../../../out/modules/editors/vscode/fullLinkJS.dest/main.js'
import { resolver } from './engine.ts'

let shutdown: (() => Promise<void>) | undefined

export function activate(context: vscode.ExtensionContext) {
  if (!vscode.workspace.isTrusted) return
  const development = context.extensionMode === vscode.ExtensionMode.Development
  const resolve = resolver(context.globalStorageUri.fsPath, () => {
    const config = vscode.workspace.getConfiguration('salad')
    return {
      get(key) {
        if (development && config.inspect(key)?.globalValue === undefined) {
          if (key === 'useBundledArtifact') return false
          if (key === 'executablePath')
            return path.resolve(
              context.extensionPath,
              '../../../out/modules/salad/cli/nativeImage.dest/native-executable' +
                (process.platform === 'win32' ? '.exe' : ''),
            )
        }
        return config.get(key)
      },
    }
  })
  const sessions = new Map<string, LanguageClient[]>()
  const closing = new Set<Promise<void>>()
  let stopping = false
  let pending = Promise.resolve()
  function report(error: unknown) {
    const message = error instanceof Error ? error.message : String(error)
    void vscode.window.showErrorMessage(`Salad: ${message}`)
  }
  async function dispose(clients: LanguageClient[]) {
    // The last didClose and session cleanup run from the same VS Code event.
    await Promise.allSettled(closing)
    await Promise.all(clients.map(c => c.dispose().catch(report)))
  }
  function refresh(action: 'sync' | 'restart' | 'update' = 'sync') {
    // An executable update must not race a client that is still starting or stopping.
    pending = pending.then(async () => {
      const scopes: ReturnType<typeof serverScopes> = stopping ? {} : serverScopes(vscode)
      for (const [key, clients] of sessions) {
        if (action === 'sync' && key in scopes) continue
        await dispose(clients)
        sessions.delete(key)
      }
      if (stopping) return
      if (action === 'update') {
        try {
          await resolve(true)
          void vscode.window.showInformationMessage('Salad binary updated.')
        } catch (error) {
          report(error) // Restart with the cached binary if the update failed.
        }
      }
      const missing = Object.entries(scopes).filter(([key]) => !sessions.has(key))
      if (!missing.length) return
      const command = await resolve()
      for (const [key, { base, folder, pattern }] of missing) {
        if (stopping) return
        const workspaceFolder = folder ?? { uri: base, name: path.basename(base.fsPath), index: 0 }
        const cwd = workspaceFolder.uri.fsPath
        const clients = ['format', 'lint'].map(mode => new LanguageClient(
          `salad.${mode}`, `Salad ${mode} (${base.fsPath})`,
          // Executable transports use stdio by default. Explicit stdio would append an unsupported --stdio flag.
          { command, args: [mode, '--lsp'], options: { cwd } },
          {
            workspaceFolder,
            diagnosticCollectionName: `salad.${mode}:${key}`,
            documentSelector: [{ language: 'scala', scheme: 'file', pattern: { baseUri: key, pattern } }],
            middleware: {
              didClose: (doc, next) => {
                const sent = next(doc)
                closing.add(sent)
                return sent.finally(() => closing.delete(sent))
              },
            },
          },
        ))
        try {
          for (const client of clients) await client.start()
          sessions.set(key, clients)
        } catch (error) {
          await dispose(clients)
          report(error)
        }
      }
    }).catch(report)
    return pending
  }
  const onDocument = (doc: vscode.TextDocument) => {
    if (doc.languageId === 'scala' && doc.uri.scheme === 'file') void refresh()
  }
  context.subscriptions.push(
    vscode.workspace.onDidOpenTextDocument(onDocument),
    vscode.workspace.onDidCloseTextDocument(onDocument),
    vscode.workspace.onDidChangeWorkspaceFolders(() => refresh('restart')),
    vscode.workspace.onDidChangeConfiguration(e => { if (e.affectsConfiguration('salad')) void refresh('restart') }),
    vscode.commands.registerCommand('salad.updateBinary', () => refresh('update')),
  )
  shutdown = () => { stopping = true; return refresh() }
  return refresh()
}

export function deactivate() { return shutdown?.() }

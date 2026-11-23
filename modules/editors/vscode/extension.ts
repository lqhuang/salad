import * as vscode from 'vscode'
import path from 'node:path'
import process from 'node:process'
import { register } from '../../../out/modules/editors/vscode/fullLinkJS.dest/main.js'
import { resolver, run } from './engine.ts'

export function activate(context: vscode.ExtensionContext) {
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
  register(vscode, context, {
    run: run.bind(null, resolve),
    report: (err: Error) =>
      vscode.window.showErrorMessage(`Salad: ${err.message}`),
    update: async () => {
      await resolve(true)
      vscode.window.showInformationMessage('Salad binary updated.')
    },
  })
}

declare module '*/out/modules/editors/vscode/fullLinkJS.dest/main.js' {
  import type * as vscode from 'vscode'
  export function serverScopes(api: typeof vscode): Record<string, {
    base: vscode.Uri
    folder: vscode.WorkspaceFolder | undefined
    pattern: '*' | '**/*'
  }>
}

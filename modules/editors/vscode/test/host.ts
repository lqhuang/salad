// Run only in an isolated VS Code extension test host (see docs/dev/vscode.md).
import assert from 'node:assert/strict';
import * as fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import * as vscode from 'vscode';

async function until(test: () => boolean, message: string) {
  for (let i = 0; i < 100 && !test(); i++) await new Promise(r => setTimeout(r, 100));
  assert.ok(test(), message);
}

const findings = (doc: vscode.TextDocument) => vscode.languages.getDiagnostics(doc.uri).filter(d => d.source === 'salad' && d.code === 'NoNull');

async function format(doc: vscode.TextDocument) {
  const edits = await vscode.commands.executeCommand<vscode.TextEdit[]>('vscode.executeFormatDocumentProvider', doc.uri, {tabSize:2, insertSpaces:true});
  const formatted = new vscode.WorkspaceEdit();
  formatted.set(doc.uri, edits);
  assert.ok(await vscode.workspace.applyEdit(formatted));
}

export async function run() {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), 'salad-editor-'));
  try {
    const cfg = vscode.workspace.getConfiguration('salad');
    await cfg.update('useBundledArtifact', false, vscode.ConfigurationTarget.Global);
    const extension = vscode.extensions.getExtension('lqhuang.salad')!;
    const executable = process.env['SALAD_TEST_EXECUTABLE'] ?? path.resolve(extension.extensionPath, '../../../out/modules/salad/cli/nativeImage.dest/native-executable' + (process.platform === 'win32' ? '.exe' : ''));
    await cfg.update('executablePath', executable, vscode.ConfigurationTarget.Global);
    await fs.writeFile(path.join(dir, 'salad.json'), '{"lint":{"rules":{"NoNull":"error"}}}');
    const file = path.join(dir, 'Sample.scala');
    const line = ' val café = "🍕"; val x = null';
    await fs.writeFile(file, `object A {\n${line}\n}\n`);
    const doc = await vscode.workspace.openTextDocument(file);
    await extension.activate();
    await until(() => findings(doc).length === 1, 'expected NoNull on open');
    const [d] = findings(doc);
    assert.ok(d);
    assert.equal(d.severity, vscode.DiagnosticSeverity.Error);
    assert.equal(doc.getText(d.range), 'null');
    const change = new vscode.WorkspaceEdit();
    change.replace(doc.uri, d.range, '42');
    assert.ok(await vscode.workspace.applyEdit(change));
    await format(doc);
    assert.equal(doc.getText(), 'object A:\n  val café = "🍕"\n  val x = 42\n');
    await until(() => !findings(doc).length, 'diagnostics must clear before save');
    assert.ok(doc.isDirty);

    const nested = path.join(dir, 'nested [project]');
    await fs.mkdir(path.join(nested, 'src'), { recursive: true });
    await fs.writeFile(path.join(nested, 'salad.json'), '{"profile":"braces","indentWidth":4,"lint":{"rules":{"NoNull":"warning"}}}');
    const childFile = path.join(nested, 'src', 'Sample.scala');
    await fs.writeFile(childFile, 'object B { val x = null }\n');
    const folders = vscode.workspace.workspaceFolders;
    assert.ok(vscode.workspace.workspaceFile && folders?.length, 'start the test host with a disposable .code-workspace file');
    assert.ok(vscode.workspace.updateWorkspaceFolders(folders.length, 0, { uri: vscode.Uri.file(dir) }, { uri: vscode.Uri.file(nested) }));
    await until(() => vscode.workspace.getWorkspaceFolder(vscode.Uri.file(childFile))?.uri.fsPath === nested, 'nested workspace not added');
    const child = await vscode.workspace.openTextDocument(childFile);
    await until(() => findings(child).some(d => d.severity === vscode.DiagnosticSeverity.Warning), 'nested project must use its own lint configuration');
    await format(child);
    assert.equal(child.getText(), 'object B {\n    val x = null\n}\n');
    assert.deepEqual(findings(child).map(d => d.severity), [vscode.DiagnosticSeverity.Warning]);
    await vscode.languages.setTextDocumentLanguage(child, 'plaintext');
    await until(() => !findings(child).length, 'closing the Scala document must clear its diagnostics');
    console.log('Salad editor host checks passed');
  } finally { await fs.rm(dir, {recursive:true, force:true}); }
}

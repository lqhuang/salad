// Run only in an isolated VS Code extension test host (see docs/dev/vscode.md).
import assert from 'node:assert/strict';
import * as fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import * as vscode from 'vscode';

export async function run() {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), 'salad-editor-'));
  try {
    const cfg = vscode.workspace.getConfiguration('salad');
    await cfg.update('useBundledArtifact', false, vscode.ConfigurationTarget.Global);
    const extension = vscode.extensions.getExtension('lqhuang.salad')!;
    const executable = path.resolve(extension.extensionPath, '../../../out/modules/salad/cli/nativeImage.dest/native-executable');
    await cfg.update('executablePath', executable, vscode.ConfigurationTarget.Global);
    await fs.writeFile(path.join(dir, 'salad.json'), '{"lint":{"rules":{"NoNull":"error"}}}');
    const file = path.join(dir, 'Sample.scala');
    const line = ' val café = "🍕"; val x = null';
    await fs.writeFile(file, `object A {\n${line}\n}\n`);
    const doc = await vscode.workspace.openTextDocument(file);
    await extension.activate();
    const findings = () => vscode.languages.getDiagnostics(doc.uri).filter(d => d.code === 'NoNull');
    for (let i = 0; !findings().length && i < 100; i++) await new Promise(r => setTimeout(r, 100));
    const [d] = findings();
    assert.ok(d, 'expected NoNull on open');
    assert.equal(d.severity, vscode.DiagnosticSeverity.Error);
    assert.equal(doc.getText(d.range), 'null');
    const change = new vscode.WorkspaceEdit();
    change.replace(doc.uri, d.range, '42');
    assert.ok(await vscode.workspace.applyEdit(change));
    const edits = await vscode.commands.executeCommand<vscode.TextEdit[]>('vscode.executeFormatDocumentProvider', doc.uri, {tabSize:2, insertSpaces:true});
    const formatted = new vscode.WorkspaceEdit();
    formatted.set(doc.uri, edits);
    assert.ok(await vscode.workspace.applyEdit(formatted));
    assert.equal(doc.getText(), 'object A:\n  val café = "🍕"\n  val x = 42\n');
    await doc.save();
    for (let i = 0; findings().length && i < 100; i++) await new Promise(r => setTimeout(r, 100));
    assert.equal(findings().length, 0, 'diagnostics cleared on save');
    console.log('Salad editor host checks passed');
  } finally { await fs.rm(dir, {recursive:true, force:true}); }
}

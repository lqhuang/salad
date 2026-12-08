import { builtinModules } from 'node:module'
import { build } from 'rolldown'
import { esmExternalRequirePlugin } from 'rolldown/plugins'

for (const [input, file] of [
  ['extension.ts', 'dist/extension.js'],
  ['test/host.ts', 'test/dist/host.js'],
] as const) {
  await build({
    input,
    platform: 'node',
    // Import host APIs natively even when the language client calls require().
    plugins: [
      esmExternalRequirePlugin({
        external: ['vscode', /^node:/, ...builtinModules],
      }),
    ],
    output: { file, format: 'esm' },
  })
}

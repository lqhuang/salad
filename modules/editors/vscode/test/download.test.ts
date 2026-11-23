import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { resolver } from '../engine.ts'

test('channel selection, offline reuse, and rollback on digest failure', async (t) => {
  const storage = await mkdtemp(path.join(tmpdir(), 'salad-cache-'))
  t.after(() => rm(storage, { recursive: true, force: true }))
  const asset = `salad-${process.platform}-${process.arch}${process.platform === 'win32' ? '.exe' : ''}`
  const releases = ['stable', 'beta', 'draft']
    .map((name, i) => ({
      published_at: `2026-11-0${i + 1}`,
      draft: i === 2,
      prerelease: i === 1,
      assets: [
        {
          name: asset,
          browser_download_url: name,
          digest: `sha256:${createHash('sha256').update(name).digest('hex')}`,
        },
      ],
    }))
    .reverse()
  let offline = false,
    corrupt = false
  t.mock.method(globalThis, 'fetch', async (url: string) => {
    assert.ok(!offline, 'unexpected network access')
    return new Response(
      url.startsWith('https:')
        ? JSON.stringify(releases)
        : corrupt
          ? 'broken'
          : url,
    )
  })
  const settings = new Map(
    Object.entries({
      useBundledArtifact: true,
      executablePath: '/ignored',
      downloadChannel: 'stable',
    }),
  )
  const resolve = resolver(storage, () => settings)
  const stable = await resolve()
  assert.equal(await readFile(stable, 'utf8'), 'stable')
  settings.set('downloadChannel', 'beta')
  const beta = await resolve()
  assert.equal(await readFile(beta, 'utf8'), 'beta')
  corrupt = true
  await assert.rejects(resolve(true), /digest mismatch/)
  offline = true
  assert.equal(await readFile(await resolve(), 'utf8'), 'beta')
  settings.set('useBundledArtifact', false)
  settings.set('executablePath', process.execPath)
  assert.equal(await resolve(), process.execPath)
  await assert.rejects(resolve(true), /Enable salad.useBundledArtifact/)
})

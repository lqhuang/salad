import { execFile } from 'node:child_process'
import { createHash, randomUUID } from 'node:crypto'
import { access, chmod, mkdir, rename, rm, writeFile } from 'node:fs/promises'
import { constants } from 'node:fs'
import path from 'node:path'
import process from 'node:process'
import { Buffer } from 'node:buffer'

const releases = 'https://api.github.com/repos/lqhuang/salad/releases'
// Release assets use LLVM triple names: salad-<os>-<arch>, such as salad-darwin-aarch64.
const os = (
  { darwin: 'darwin', linux: 'linux', win32: 'windows' } as Record<
    string,
    string
  >
)[process.platform]
const arch = ({ x64: 'x86_64', arm64: 'aarch64' } as Record<string, string>)[
  process.arch
]
export const assetName = `salad-${os ?? process.platform}-${arch ?? process.arch}${process.platform === 'win32' ? '.exe' : ''}`

type Release = {
  draft: boolean
  prerelease: boolean
  published_at: string
  assets: { name: string; digest: string; browser_download_url: string }[]
}

async function request(url: string) {
  const res = await fetch(url, { signal: AbortSignal.timeout(120000) })
  if (!res.ok)
    throw new Error(`Salad download failed: HTTP ${res.status} (${url})`)
  return res
}

async function download(channel: string, target: string) {
  let release: Release | undefined
  for (let page = 1; ; page++) {
    const batch: Release[] = await (
      await request(`${releases}?per_page=100&page=${page}`)
    ).json()
    for (const r of batch) {
      if (
        !r.draft &&
        (channel === 'beta' || !r.prerelease) &&
        (!release || r.published_at > release.published_at)
      )
        release = r
    }
    if (batch.length < 100) break
  }
  const asset = release?.assets.find((a) => a.name === assetName)
  if (!asset)
    throw new Error(
      `No ${assetName} in the latest ${channel} release. Install Salad locally and disable salad.useBundledArtifact.`,
    )
  if (!/^sha256:[0-9a-f]{64}$/.test(asset.digest))
    throw new Error(`No SHA-256 digest for ${asset.name}`)
  const bytes = Buffer.from(
    await (await request(asset.browser_download_url)).arrayBuffer(),
  )
  if (
    `sha256:${createHash('sha256').update(bytes).digest('hex')}` !==
    asset.digest
  )
    throw new Error('Salad binary digest mismatch')
  await mkdir(path.dirname(target), { recursive: true })
  const tmp = `${target}.${randomUUID()}`
  try {
    await writeFile(tmp, bytes, { flag: 'wx', mode: 0o600 })
    await chmod(tmp, 0o755)
    await rename(tmp, target)
  } finally {
    await rm(tmp, { force: true })
  }
  return target
}

export function resolver(
  storage: string,
  config: () => { get(key: string): unknown },
) {
  const pending = new Map<string, Promise<string>>()
  return async function resolve(update = false) {
    const settings = config()
    if (!settings.get('useBundledArtifact')) {
      if (update)
        throw new Error(
          'Enable salad.useBundledArtifact to update the managed binary.',
        )
      const explicit = settings.get('executablePath')
      if (explicit) {
        if (typeof explicit !== 'string' || !path.isAbsolute(explicit))
          throw new Error('salad.executablePath must be absolute.')
        await access(explicit, constants.X_OK)
        return explicit
      }
      // Search absolute PATH entries only; never execute a binary from the project by accident.
      for (const dir of (process.env.PATH ?? '')
        .split(path.delimiter)
        .filter((p) => path.isAbsolute(p))) {
        const bin = path.join(
          dir,
          process.platform === 'win32' ? 'salad.exe' : 'salad',
        )
        try {
          await access(bin, constants.X_OK)
          return bin
        } catch {}
      }
      throw new Error(
        'Salad not found on PATH. Set salad.executablePath to the installed binary.',
      )
    }
    const channel = settings.get('downloadChannel')
    if (channel !== 'stable' && channel !== 'beta')
      throw new Error('Unknown Salad download channel')
    const target = path.join(storage, channel, assetName)
    if (!update) {
      try {
        await access(target, constants.X_OK)
        return target
      } catch (e) {
        if ((e as NodeJS.ErrnoException).code !== 'ENOENT') throw e
      }
    }
    if (!pending.has(target))
      pending.set(
        target,
        download(channel, target).finally(() => pending.delete(target)),
      )
    return pending.get(target)!
  }
}

export async function run(
  resolve: () => Promise<string>,
  action: 'fmt' | 'lint',
  source: string,
  filename: string,
  workspace?: string,
) {
  const bin = await resolve()
  const args =
    action === 'fmt' ? ['fmt', '-'] : ['lint', '--format', 'json', '-']
  const stdout = await new Promise<string>((ok, fail) => {
    const child = execFile(
      bin,
      args,
      {
        cwd: workspace ?? path.dirname(filename),
        maxBuffer: 32 * 1024 * 1024,
        timeout: 60000,
      },
      (err, out, stderr) => {
        if (err && !(action === 'lint' && err.code === 1))
          fail(new Error(stderr.trim() || err.message))
        else ok(out)
      },
    )
    child.stdin!.on('error', (e: NodeJS.ErrnoException) => {
      if (e.code !== 'EPIPE') fail(e)
    })
    child.stdin!.end(source, 'utf8')
  })
  if (action === 'fmt') return stdout
  // Tree-sitter reports one-based UTF-8 byte columns; VS Code uses zero-based UTF-16.
  const lines = source.split('\n')
  const column = (line: number, byte: number) =>
    Buffer.from(lines[line - 1])
      .subarray(0, byte - 1)
      .toString().length
  return JSON.parse(stdout).map(
    (r: {
      line: number
      endLine: number
      column: number
      endColumn: number
    }) => ({
      ...r,
      line: r.line - 1,
      endLine: r.endLine - 1,
      column: column(r.line, r.column),
      endColumn: column(r.endLine, r.endColumn),
    }),
  )
}

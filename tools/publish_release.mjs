#!/usr/bin/env node
/**
 * 把 tools/prepare_release.py 生成的发布目录上传到 GitHub Release。
 *
 * 需要环境变量 GITHUB_TOKEN（或 GH_TOKEN），作用域要能写仓库 Release。
 * 会上传宿主 APK、每一个插件 APK、以及 plugin-updates.json；同名旧附件会先删掉再传，
 * 所以重复执行不会留下上一版插件或过期清单。
 *
 * 用法：
 *   GITHUB_TOKEN=... node tools/publish_release.mjs --staging build/release/v0.2.3
 *   GITHUB_TOKEN=... node tools/publish_release.mjs --staging build/release/v0.2.3 --body-file RELEASE_BODY.md
 */

import { createHash } from 'node:crypto'
import { readFile, readdir } from 'node:fs/promises'
import path from 'node:path'
import process from 'node:process'

const API = process.env.GITHUB_API_URL || 'https://api.github.com'
const REPO = process.env.GITHUB_REPOSITORY || 'sanae123123/comboreader'
const MANIFEST = 'plugin-updates.json'
const USER_AGENT = 'ComboReaderReleaseTool/1.0'

function argValue(name) {
  const index = process.argv.indexOf(name)
  if (index < 0) return null
  const value = process.argv[index + 1]
  if (!value || value.startsWith('--')) fail(`${name} 后面缺少参数`)
  return value
}

function hasFlag(name) {
  return process.argv.includes(name)
}

function fail(message) {
  console.error(`错误：${message}`)
  process.exit(1)
}

function formatSize(bytes) {
  if (bytes >= 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(1)} MB`
  if (bytes >= 1024) return `${Math.round(bytes / 1024)} KB`
  return `${bytes} B`
}

function sha256(buffer) {
  return createHash('sha256').update(buffer).digest('hex')
}

function defaultBody(manifest) {
  const lines = []
  lines.push(`ComboReader ${manifest.release}（debug 安装包）`)
  lines.push('')
  lines.push('这个 Release 同时发布了宿主和全部插件 APK：')
  lines.push('')
  lines.push(
    `- 宿主：\`${manifest.host.apk}\`（${formatSize(manifest.host.size)}）`
  )
  lines.push(`- 插件：${manifest.plugins.length} 个，每个都是独立 APK`)
  for (const plugin of manifest.plugins) {
    lines.push(
      `  - \`${plugin.apk}\` — ${plugin.name} ${plugin.versionName}（${plugin.id}）`
    )
  }
  lines.push('')
  lines.push(
    '在 App 里打开「设置 → 检查更新」可以分别更新宿主和插件。只需要更新某个插件时，不会下载宿主大包。'
  )
  lines.push('')
  lines.push(
    `每个附件的大小和 SHA-256 都写在 \`${MANIFEST}\` 里，App 下载插件后会自动校验。`
  )
  return lines.join('\n') + '\n'
}

async function readStaging(staging) {
  const manifestPath = path.join(staging, MANIFEST)
  let manifest
  try {
    manifest = JSON.parse(await readFile(manifestPath, 'utf8'))
  } catch (error) {
    fail(`读取 ${manifestPath} 失败：${error.message}`)
  }
  if (manifest.schema !== 1) fail(`不认识的清单 schema：${manifest.schema}`)
  if (!manifest.release) fail('清单缺少 release')
  if (!manifest.host?.apk) fail('清单缺少宿主 APK')
  if (!Array.isArray(manifest.plugins)) fail('清单缺少 plugins 数组')

  const names = [manifest.host.apk, ...manifest.plugins.map((plugin) => plugin.apk), MANIFEST]
  if (new Set(names).size !== names.length) fail('清单里有重复的附件名')
  for (const name of names) {
    if (path.basename(name) !== name) fail(`附件名不能包含路径：${name}`)
  }

  const files = []
  for (const name of names) {
    const filePath = path.join(staging, name)
    const data = await readFile(filePath).catch(() => null)
    if (!data) fail(`找不到附件：${filePath}`)
    const hash = sha256(data)
    if (name === MANIFEST) {
      files.push({ name, data, size: data.length, hash })
      continue
    }
    const meta =
      name === manifest.host.apk
        ? manifest.host
        : manifest.plugins.find((plugin) => plugin.apk === name)
    if (meta.size && meta.size !== data.length) {
      fail(`${name} 大小与清单不一致：${data.length} != ${meta.size}`)
    }
    if (!meta.sha256 || meta.sha256.toLowerCase() !== hash) {
      fail(`${name} 的 SHA-256 与清单不一致，请重新运行 prepare_release.py`)
    }
    files.push({ name, data, size: data.length, hash })
  }

  const extras = (await readdir(staging)).filter(
    (name) => name.endsWith('.apk') && !names.includes(name)
  )
  if (extras.length) fail(`发布目录里有未写入清单的多余 APK：${extras.join(', ')}`)
  return { manifest, files }
}

async function github(pathname, options = {}) {
  const token = process.env.GITHUB_TOKEN || process.env.GH_TOKEN
  const response = await fetch(`${API}${pathname}`, {
    ...options,
    headers: {
      Accept: 'application/vnd.github+json',
      Authorization: `Bearer ${token}`,
      'X-GitHub-Api-Version': '2022-11-28',
      'User-Agent': USER_AGENT,
      ...(options.headers || {}),
    },
  })
  const text = await response.text()
  if (!response.ok) {
    let message = text
    try {
      message = JSON.parse(text).message || text
    } catch {
      // 保留原始文本
    }
    const error = new Error(`GitHub API ${response.status}: ${message}`)
    error.status = response.status
    throw error
  }
  return text ? JSON.parse(text) : null
}

async function uploadAsset(release, name, data) {
  const token = process.env.GITHUB_TOKEN || process.env.GH_TOKEN
  const uploadUrl = release.upload_url.replace(/\{\?.*\}$/, '')
  const response = await fetch(
    `${uploadUrl}?name=${encodeURIComponent(name)}`,
    {
      method: 'POST',
      headers: {
        Accept: 'application/vnd.github+json',
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/octet-stream',
        'User-Agent': USER_AGENT,
      },
      body: data,
    }
  )
  if (!response.ok) {
    const text = await response.text()
    throw new Error(`上传 ${name} 失败：HTTP ${response.status} ${text.slice(0, 300)}`)
  }
  console.log(`上传 ${name}（${formatSize(data.length)}）`)
}

async function main() {
  const staging = argValue('--staging')
  if (!staging) fail('缺少 --staging <发布目录>')
  const bodyFile = argValue('--body-file')
  const draft = hasFlag('--draft')
  const prerelease = hasFlag('--prerelease')
  if (!process.env.GITHUB_TOKEN && !process.env.GH_TOKEN) {
    fail('请设置 GITHUB_TOKEN（或 GH_TOKEN）环境变量')
  }

  const { manifest, files } = await readStaging(path.resolve(staging))
  const tag = manifest.release
  const name = `ComboReader ${tag}（debug 安装包）`
  const body = bodyFile
    ? await readFile(bodyFile, 'utf8')
    : defaultBody(manifest)

  let release = null
  try {
    release = await github(`/repos/${REPO}/releases/tags/${encodeURIComponent(tag)}`)
  } catch (error) {
    if (error.status !== 404) throw error
  }

  if (release) {
    const patch = { name, body }
    if (draft) patch.draft = true
    if (prerelease) patch.prerelease = true
    release = await github(`/repos/${REPO}/releases/${release.id}`, {
      method: 'PATCH',
      body: JSON.stringify(patch),
    })
    console.log(`更新已有 Release：${release.html_url}`)
  } else {
    release = await github(`/repos/${REPO}/releases`, {
      method: 'POST',
      body: JSON.stringify({
        tag_name: tag,
        name,
        body,
        draft,
        prerelease,
        make_latest: 'true',
      }),
    })
    console.log(`创建 Release：${release.html_url}`)
  }

  // 把 Release 标题、正文和发布时间写进清单，App 不用再调用 GitHub API 就能显示这些信息。
  manifest.title = name
  manifest.notes = body
  manifest.publishedAt = release.published_at || new Date().toISOString()
  const manifestFile = files.find((file) => file.name === MANIFEST)
  manifestFile.data = Buffer.from(JSON.stringify(manifest, null, 2) + '\n')
  manifestFile.size = manifestFile.data.length
  manifestFile.hash = sha256(manifestFile.data)

  // 先删掉上一轮脚本留下的同名附件（只处理我们管理的命名，手动传的其它附件不动）。
  const managed = (release.assets || []).filter(
    (asset) =>
      asset.name === MANIFEST ||
      asset.name.startsWith('ComboReader-')
  )
  for (const asset of managed) {
    await github(`/repos/${REPO}/releases/assets/${asset.id}`, { method: 'DELETE' })
    console.log(`删除旧附件 ${asset.name}`)
  }

  for (const file of files) {
    await uploadAsset(release, file.name, file.data)
  }

  const final = await github(`/repos/${REPO}/releases/${release.id}`)
  const uploaded = new Set((final.assets || []).map((asset) => asset.name))
  const missing = files.map((file) => file.name).filter((asset) => !uploaded.has(asset))
  if (missing.length) {
    fail(`上传后缺少附件：${missing.join(', ')}`)
  }
  console.log('')
  console.log(`完成：${final.html_url}`)
  console.log(`共上传 ${files.length} 个附件（宿主 1 个、插件 ${manifest.plugins.length} 个、清单 1 个）`)
}

main().catch((error) => {
  fail(error.message || String(error))
})

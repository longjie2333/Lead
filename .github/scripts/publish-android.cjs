const { createHash } = require('node:crypto')
const { readFileSync } = require('node:fs')

function asset(name) {
  const data = readFileSync('dist/android/' + name)
  const hash = createHash('sha256').update(data).digest('hex')
  return { name, data, hash }
}

function matches(remote, local) {
  return remote?.state === 'uploaded' && remote.size === local.data.length &&
    remote.digest === 'sha256:' + local.hash
}

module.exports = async function publish(github, repo, tag) {
  const version = readFileSync('VERSION', 'utf8').trim()
  if (tag !== 'v' + version) throw new Error('Tag does not match VERSION')
  const prerelease = version.includes('-')
  const apk = asset('lead-android-' + version + '-release.apk')
  const checksum = asset(apk.name + '.sha256')
  if (!apk.data.length || checksum.data.toString().trimEnd() !== apk.hash + '  ' + apk.name) {
    throw new Error('Invalid APK or SHA256 file')
  }

  const api = github.rest.repos
  // The public release-by-tag endpoint can miss drafts left by a failed upload.
  let draft
  for await (const page of github.paginate.iterator(api.listReleases, { ...repo, per_page: 100 })) {
    draft = page.data.find(release => release.tag_name === tag)
    if (draft) break
  }
  if (!draft) {
    const response = await api.createRelease({
      ...repo, tag_name: tag, name: tag, draft: true, prerelease, generate_release_notes: true,
    })
    draft = response.data
  }
  if (!draft.draft) throw new Error(tag + ' has already been published')

  const target = { ...repo, release_id: draft.id }
  const files = [apk, checksum]
  for (const file of files) {
    const existing = draft.assets.find(item => item.name === file.name)
    if (matches(existing, file)) continue
    if (existing) await api.deleteReleaseAsset({ ...repo, asset_id: existing.id })
    await api.uploadReleaseAsset({
      ...target, name: file.name, data: file.data,
      headers: { 'content-type': 'application/octet-stream', 'content-length': file.data.length },
    })
  }

  const { data: uploaded } = await api.getRelease(target)
  if (!uploaded.draft || uploaded.tag_name !== tag || uploaded.assets.length !== files.length) {
    throw new Error('Unexpected draft or release assets for ' + tag)
  }
  for (const file of files) {
    if (!matches(uploaded.assets.find(item => item.name === file.name), file)) {
      throw new Error('GitHub asset verification failed for ' + file.name)
    }
  }
  await api.updateRelease({
    ...target, draft: false, prerelease, make_latest: prerelease ? 'false' : 'true',
  })
}

/** 后端 API 封装（同源 /api） */
async function req(path, opts = {}) {
  const res = await fetch('/api' + path, {
    headers: { 'Content-Type': 'application/json' },
    ...opts,
  })
  if (!res.ok) {
    let msg = res.status + ''
    try { const j = await res.json(); if (j && j.error) msg = j.error } catch (e) {}
    throw new Error(msg)
  }
  const ct = res.headers.get('content-type') || ''
  if (ct.includes('application/json')) return res.json()
  return res
}

export const api = {
  ping: () => req('/ping'),
  pickDir: () => req('/pick-dir', { method: 'POST' }),
  importFolder: (path) => req('/library', { method: 'POST', body: JSON.stringify({ path }) }),
  scanStatus: () => req('/scan/status'),
  stats: () => req('/stats'),
  timeline: () => req('/timeline'),
  dirs: () => req('/dirs'),

  assets: (params) => req('/assets?' + new URLSearchParams(
      Object.entries(params).filter(([, v]) => v !== undefined && v !== null && v !== ''))),
  asset: (id) => req('/assets/' + id),
  patchAsset: (id, body) => req('/assets/' + id, { method: 'PATCH', body: JSON.stringify(body) }),
  batch: (ids, op, rating) => req('/assets/batch', { method: 'POST', body: JSON.stringify({ ids, op, rating }) }),
  setTags: (ids, tagId, add) => req('/assets/tags', { method: 'POST', body: JSON.stringify({ ids, tagId, add }) }),
  tagMap: async (ids) => {
    const out = {}
    for (let i = 0; i < ids.length; i += 400) {
      const part = await req('/assets/tagmap', { method: 'POST', body: JSON.stringify({ ids: ids.slice(i, i + 400) }) })
      Object.assign(out, part)
    }
    return out
  },

  tags: () => req('/tags'),
  createTag: (name) => req('/tags', { method: 'POST', body: JSON.stringify({ name }) }),
  deleteTag: (id) => req('/tags/' + id, { method: 'DELETE' }),

  exportDir: (body) => req('/export/dir', { method: 'POST', body: JSON.stringify(body) }),
  exportZip: async (body) => {
    const res = await fetch('/api/export/zip', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })
    if (!res.ok) throw new Error('导出失败 ' + res.status)
    return res.blob()
  },
}

export const thumbUrl = (id) => `/api/media/thumb/${id}`
export const previewUrl = (id) => `/api/media/preview/${id}`
export const downloadUrl = (id) => `/api/media/preview/${id}?download=1`

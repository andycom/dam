<template>
  <div id="app">
    <header>
      <div class="logo">
        <svg viewBox="0 0 24 24" fill="none" stroke="#2f7cf6" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="3" width="18" height="18" rx="3"/><circle cx="8.5" cy="8.5" r="1.6"/><path d="M21 15l-5-5L5 21"/></svg>
        DAM 素材管家 <span class="badge">v0.1 工程原型</span>
      </div>
      <div class="hsep"></div>
      <button class="primary" @click="doImport" :disabled="importing">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 7a2 2 0 0 1 2-2h4l2 3h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z"/><path d="M12 10v6m-3-3h6"/></svg>
        {{ importing ? '索引中…' : '导入文件夹' }}
      </button>
      <div class="searchWrap">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><circle cx="11" cy="11" r="7"/><path d="m20 20-3.5-3.5"/></svg>
        <input v-model.trim="filter.q" @input="onSearch" placeholder="按文件名搜索…" />
      </div>
      <div id="stats">{{ statsText }}</div>
    </header>

    <main>
      <aside>
        <h5>时间分段</h5>
        <div class="sec">
          <div class="chip" :class="{ on: !filter.from && !filter.to }" @click="setRange(null)">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="4" width="18" height="18" rx="2"/><path d="M16 2v4M8 2v4M3 10h18"/></svg>
            全部时间 <span class="cnt">{{ stats.total || 0 }}</span>
          </div>
          <div class="tl-scroll">
            <template v-for="y in timeline" :key="y.label">
              <div class="tl-node year" :class="{ on: isRangeOn(y) }" @click="setRange(y)">
                ▾ {{ y.label }} <span class="cnt">{{ y.count }}</span>
              </div>
              <template v-for="m in y.children" :key="m.label">
                <div class="tl-node" :class="{ on: isRangeOn(m) }" @click="setRange(m)">
                  {{ m.label }} <span class="cnt">{{ m.count }}</span>
                </div>
                <div v-for="d in m.children" :key="d.label" class="tl-node day" :class="{ on: isRangeOn(d) }" @click="setRange(d)">
                  {{ d.label }} <span class="cnt">{{ d.count }}</span>
                </div>
              </template>
            </template>
          </div>
        </div>

        <h5>快捷筛选</h5>
        <div class="sec">
          <div class="chip" :class="{ on: filter.fav }" @click="toggle('fav')">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M12 20.5c-5.2-3.5-8.5-6.6-8.5-10.2C3.5 7.2 5.6 5 8.3 5c1.5 0 2.9.7 3.7 1.9C12.9 5.7 14.2 5 15.7 5c2.7 0 4.8 2.2 4.8 5.3 0 3.6-3.3 6.7-8.5 10.2Z"/></svg>
            仅看收藏 <span class="cnt">{{ stats.fav || 0 }}</span>
          </div>
          <div class="chip" :class="{ on: filter.status === 'pick' }" @click="toggleStatus('pick')">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M4 12l5 5L20 6"/></svg>
            已选片 <span class="cnt">{{ stats.pick || 0 }}</span>
          </div>
          <div class="chip" :class="{ on: filter.status === 'rej' }" @click="toggleStatus('rej')">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
            已拒绝 <span class="cnt">{{ stats.rej || 0 }}</span>
          </div>
          <div class="chip rating-chip" :class="{ on: filter.rating === n }" @click="toggleRating(n)" v-for="n in 5" :key="n">
            <span class="stars-mini">{{ '★'.repeat(n) }}</span> {{ n }}星 <span class="cnt">{{ ratingCount(n) }}</span>
          </div>
        </div>

        <h5>标签</h5>
        <div class="sec">
          <div class="tagrow">
            <template v-if="tags.length">
              <span v-for="t in tags" :key="t.id" class="tagpill" :class="{ on: filter.tagId === t.id }" @click="toggleTag(t.id)">
                {{ t.name }} <i>{{ t.count }}</i>
                <b class="x" @click.stop="delTag(t)" title="删除标签">×</b>
              </span>
            </template>
            <span v-else class="empty">暂无标签</span>
          </div>
          <button class="addtag" @click="newTag">＋ 新建标签</button>
        </div>

        <h5>数据</h5>
        <div class="sec"><div class="folderinfo" :title="dirs.dataDir">🖥 数据目录：{{ dirs.dataDir || '…' }}<br>💾 SQLite：library.db（内置数据库）<br>🖼 缩略图 {{ stats.thumbDone || 0 }}/{{ (stats.total || 0) }}</div></div>
      </aside>

      <section>
        <div class="toolbar">
          <div class="seg">
            <button :class="{ on: filter.type === '' }" @click="setType('')">全部</button>
            <button :class="{ on: filter.type === 'img' }" @click="setType('img')">图片</button>
            <button :class="{ on: filter.type === 'vid' }" @click="setType('vid')">视频</button>
          </div>
          <div class="seg">
            <button :class="{ on: filter.status === '' }" @click="setStatus('')">全部</button>
            <button :class="{ on: filter.status === 'un' }" @click="setStatus('un')">未处理</button>
            <button :class="{ on: filter.status === 'pick' }" @click="setStatus('pick')">选片</button>
            <button :class="{ on: filter.status === 'rej' }" @click="setStatus('rej')">拒绝</button>
          </div>
          <button class="linklike" @click="cycleSort">排序：{{ sortLabel }}</button>
          <div class="seg" title="切换缩略图大小">
            <button :class="{ on: cellSize === 'sm' }" @click="setCellSize('sm')">小</button>
            <button :class="{ on: cellSize === 'md' }" @click="setCellSize('md')">中</button>
            <button :class="{ on: cellSize === 'lg' }" @click="setCellSize('lg')">大</button>
          </div>
          <div class="spacer"></div>
          <span v-if="filter.tagId" class="filtag">标签筛选中 <a @click="filter.tagId = null; reload()">清除</a></span>
          <button @click="openExport('picks')" title="把所有选片旗标复制到新目录">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 20h16"/><path d="M12 4v11m-4-4 4 4 4-4"/></svg>
            选片到新目录 <b v-if="stats.pick" class="mini">{{ stats.pick }}</b>
          </button>
          <button @click="openExport(selection.size ? 'sel' : 'filter')">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="13" height="16" rx="2"/><path d="M13 4h4a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-4"/><path d="M8 12h7m-3-3 3 3-3 3"/></svg>
            批量导出
          </button>
          <button class="ghost" @click="showHelp" title="使用说明">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="9"/><path d="M12 16v-4m0-4h.01"/></svg>
          </button>
        </div>

        <div class="gridwrap" ref="gridwrap" @scroll="onScroll">
          <div class="grid" :class="'size-' + cellSize" :style="{ width: gridWidth }">
            <div v-for="a in visibleItems" :key="a.id" class="cell" :class="{ sel: selection.has(a.id) }"
                 :style="cellStyle(a._i)" @click="clickCell(a, $event)" @dblclick="openLb(a)">
              <div class="thumb">
                <img v-if="a.thumb_status === 'done'" :src="thumbUrl(a.id)" loading="lazy" alt="" @error="a.thumb_status='fail'"/>
                <div v-else-if="a.thumb_status === 'pending'" class="ph"><span>生成中…</span></div>
                <div v-else class="ph"><span>无预览</span></div>
                <div class="badges">
                  <span v-if="a.fav" class="bdg fav"><svg viewBox="0 0 24 24" fill="currentColor"><path d="M12 20.5c-5.2-3.5-8.5-6.6-8.5-10.2C3.5 7.2 5.6 5 8.3 5c1.5 0 2.9.7 3.7 1.9C12.9 5.7 14.2 5 15.7 5c2.7 0 4.8 2.2 4.8 5.3 0 3.6-3.3 6.7-8.5 10.2Z"/></svg></span>
                  <span v-if="a.pick === 1" class="bdg pick"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round"><path d="M4 12l5 5L20 6"/></svg></span>
                  <span v-if="a.pick === -1" class="bdg rej"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg></span>
                  <span v-if="a.type === 'vid'" class="bdg dur">视频</span>
                </div>
                <span v-if="a.tags && a.tags.length" class="tagdots"><i v-for="t in a.tags.slice(0,4)" :key="t.id"></i></span>
                <div class="stars" :class="{ show: a.rating > 0 }" @click.stop>
                  <svg v-for="n in 5" :key="n" class="star" :class="{ on: a.rating >= n }"
                       :fill="a.rating >= n ? 'currentColor' : 'none'" stroke="currentColor" stroke-width="1.5"
                       viewBox="0 0 24 24" @click="setRating(a, n)">
                    <path d="M12 2l3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2z"/>
                  </svg>
                </div>
                <span class="check"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round"><path d="M4 12l5 5L20 6"/></svg></span>
              </div>
              <div class="meta">
                <div class="name" :title="a.abs_path">{{ a.name }}</div>
                <div class="sub"><span>{{ a.date_src === 'EXIF' ? '📸' : '🕒' }}</span><span>{{ fmtDate(a.taken_at).slice(0, 16) }}</span><span>{{ fmtSize(a.size) }}</span></div>
              </div>
            </div>
          </div>

          <div v-if="loading" class="loadmore">加载中…</div>
          <div v-else-if="!items.length" class="empty">
            <svg class="big" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.4"><rect x="3" y="3" width="18" height="18" rx="3"/><circle cx="8.5" cy="8.5" r="1.5"/><path d="M21 15l-5-5L5 21"/></svg>
            <h3>{{ stats.total ? '没有匹配的素材' : '还没有素材' }}</h3>
            <p>点「导入文件夹」选择你的图片/视频目录。<br>系统仅做索引与缩略图缓存，<b>原文件不会被移动或修改</b>。</p>
          </div>
          <div v-else-if="hasMore" class="loadmore">向下滚动加载更多（{{ items.length }}/{{ total }}）</div>
          <div v-else-if="items.length" class="loadmore">已加载全部 {{ total }} 项</div>
        </div>
      </section>
    </main>

    <footer>
      <span class="dot" :class="{ busy: busy }"></span>
      <span>{{ statusText }}</span>
      <span style="margin-left:auto">{{ footerRight }}</span>
    </footer>

    <!-- 批量操作条 -->
    <div class="bulk" :class="{ show: selection.size }">
      <span class="n">已选 {{ selection.size }} 项</span>
      <span class="vsep"></span>
      <button @click="batchOp('fav')">♥ 收藏</button>
      <button @click="batchOp('unfav')">取消收藏</button>
      <span class="vsep"></span>
      <button @click="batchOp('pick')">✓ 选片</button>
      <button @click="batchOp('rej')">✕ 拒绝</button>
      <button @click="batchOp('clear')">清除标记</button>
      <span class="vsep"></span>
      <button @click="openRatingModal">★ 评分</button>
      <button @click="openTagModal">打标签…</button>
      <button class="primary" @click="openExport('sel')">导出所选</button>
      <button class="ghost" @click="selection.clear()">✕</button>
    </div>

    <!-- 通用弹窗 -->
    <div class="overlay" :class="{ show: modal.show }" @click.self="closeModal">
      <div class="modal">
        <div class="mh"><span>{{ modal.title }}</span><button class="ghost" @click="closeModal">✕</button></div>
        <div class="mb" v-html="modal.body"></div>
        <div class="mf"><button v-for="b in modal.buttons" :key="b.label" :class="b.primary ? 'primary' : ''" @click="b.onClick">{{ b.label }}</button></div>
      </div>
    </div>

    <!-- 大图预览 -->
    <div class="lightbox" :class="{ show: lb.open }">
      <div class="lbbar">
        <span class="name">{{ lb.asset ? lb.asset.name : '' }}</span>
        <span class="lmeta">{{ lb.asset ? fmtDate(lb.asset.taken_at) + ' · ' + (lb.asset.date_src || '') + ' · ' + fmtSize(lb.asset.size) : '' }}</span>
        <span class="lmtags"><i v-for="t in (lb.asset ? lb.asset.tags : [])" :key="t.id">{{ t.name }}</i></span>
        <span style="flex:1"></span>
        <div class="lb-stars">
          <button v-for="n in 5" :key="n" class="star-btn" :class="{ on: lb.asset && lb.asset.rating >= n }" @click="lbSetRating(n)" :title="n + ' 星'">★</button>
        </div>
        <button @click="lbFav">♥ 收藏</button>
        <button @click="lbPick">✓ 选片</button>
        <button @click="lbRej">✕ 拒绝</button>
        <button @click="lbDownload" title="按原始文件名下载原文件（不压缩）">⬇ {{ lb.asset && lb.asset.type === 'vid' ? '下载视频' : '下载原图' }}</button>
        <button @click="lb.open = false">关闭</button>
      </div>
      <div class="lbbody">
        <button class="lbnav" @click="lbShift(-1)">‹</button>
        <div class="lbmedia">
          <img v-if="lb.asset && lb.asset.type === 'img'" :src="previewUrl(lb.asset.id)" />
          <video v-else-if="lb.asset" :src="previewUrl(lb.asset.id)" controls autoplay></video>
        </div>
        <button class="lbnav" @click="lbShift(1)">›</button>
      </div>
      <div class="lbinfo">
        <span><kbd>←</kbd><kbd>→</kbd> 切换</span><span><kbd>F</kbd> 收藏</span><span><kbd>P</kbd> 选片</span><span><kbd>X</kbd> 拒绝</span><span><kbd>1-5</kbd> 评分</span><span><kbd>Esc</kbd> 关闭</span>
        <span style="margin-left:auto">{{ lb.idx + 1 }} / {{ items.length }}</span>
      </div>
    </div>

    <div class="toasts"><div v-for="t in toasts" :key="t.id" class="toast" :class="t.kind">{{ t.msg }}</div></div>
  </div>
</template>

<script setup>
import { reactive, computed, onMounted, onBeforeUnmount, nextTick, ref } from 'vue'
import { api, thumbUrl, previewUrl, downloadUrl } from './api.js'

/* ---------- 常量与工具 ---------- */
const pad = n => String(n).padStart(2, '0')
const fmtDate = ts => { const d = new Date(ts || 0); return `${d.getFullYear()}-${pad(d.getMonth()+1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}` }
const fmtSize = b => !b ? '' : b > 1048576 ? (b/1048576).toFixed(1)+' MB' : (b/1024).toFixed(0)+' KB'

/* ---------- 状态 ---------- */
const filter = reactive({ q: '', type: '', status: '', fav: false, rating: null, from: null, to: null, tagId: null })
const sort = reactive({ by: 'date', dir: 'desc' })
const items = ref([])

const total = ref(0)
const offset = ref(0)
const PAGE = 240
const loading = ref(false)
const hasMore = computed(() => items.value.length < total.value)
const selection = reactive(new Set())
const tags = ref([])
const timeline = ref([])
const stats = ref({})
const dirs = ref({})
const importing = ref(false)
const busy = ref(false)
const statusText = ref('就绪')
const toasts = reactive([])
const gridwrap = ref(null)

const modal = reactive({ show: false, title: '', body: '', buttons: [] })
const lb = reactive({ open: false, asset: null, idx: -1 })

let searchTimer = null
let pollTimer = null
let lastClickIdx = -1

/* ---------- 虚拟滚动 ---------- */
const view = () => gridwrap.value
const gap = 14
/* 缩略图尺寸切换：小/中/大，记忆到 localStorage */
const SIZE = { sm: 140, md: 224, lg: 336 }
function loadSizePref() { try { const s = localStorage.getItem('dam.cellSize'); return SIZE[s] ? s : 'md' } catch (e) { return 'md' } }
const cellSize = ref(loadSizePref())
const cellW = computed(() => SIZE[cellSize.value] || 224)
const metaH = computed(() => cellSize.value === 'sm' ? 40 : cellSize.value === 'lg' ? 58 : 52)
const cols = ref(4)
const rowH = computed(() => Math.round(cellW.value * 0.72) + metaH.value + gap)
const gridWidth = computed(() => cols.value * (cellW.value + gap) + gap + 'px')
const scrollTop = ref(0)
const vh = () => (view() ? view().clientHeight : 800)
const visibleItems = computed(() => {
  const start = Math.max(0, Math.floor(scrollTop.value / rowH.value) - 2)
  const endRow = Math.ceil((scrollTop.value + vh()) / rowH.value) + 2
  const end = Math.min(items.value.length, endRow * cols.value)
  const out = []
  for (let i = start * cols.value; i < end; i++) {
    if (items.value[i]) { items.value[i]._i = i; out.push(items.value[i]) }
  }
  return out
})
function cellStyle(i) {
  const col = i % cols.value
  return { left: (col * (cellW.value + gap) + gap) + 'px', top: (Math.floor(i / cols.value) * rowH.value + gap) + 'px', width: cellW.value + 'px', height: Math.round(cellW.value * 0.72) + metaH.value + 'px' }
}
function setCellSize(s) {
  if (cellSize.value === s) return
  cellSize.value = s
  try { localStorage.setItem('dam.cellSize', s) } catch (e) {}
  recalcCols()
}
function onScroll() { scrollTop.value = view() ? view().scrollTop : 0; maybeLoadMore() }
function recalcCols() { const w = view() ? view().clientWidth - 24 : 1000; cols.value = Math.max(2, Math.floor(w / (cellW.value + gap))) }
function maybeLoadMore() {
  if (loading.value || !hasMore.value) return
  const el = view()
  if (el && el.scrollTop + el.clientHeight > el.scrollHeight - 400) loadMore()
}

/* ---------- 数据加载 ---------- */
function filterParams(extra = {}) {
  return { q: filter.q || undefined, type: filter.type || undefined, status: filter.status || undefined,
           fav: filter.fav ? 1 : undefined, rating: filter.rating || undefined, from: filter.from || undefined, to: filter.to || undefined,
           tagId: filter.tagId || undefined, sortBy: sort.by, sortDir: sort.dir,
           offset: offset.value, limit: PAGE, ...extra }
}

async function reload(keepScroll) {
  loading.value = true
  try {
    offset.value = 0
    const r = await api.assets(filterParams())
    items.value = r.items || []
    total.value = r.total || 0
    if (!keepScroll && view()) { view().scrollTop = 0; scrollTop.value = 0 }
    selection.forEach(id => { if (!items.value.some(a => a.id === id)) selection.delete(id) })
  } catch (e) { toast('加载失败: ' + e.message, 'bad') }
  loading.value = false
}
async function loadMore() {
  if (loading.value || !hasMore.value) return
  loading.value = true
  try {
    offset.value += PAGE
    const r = await api.assets(filterParams())
    items.value.push(...(r.items || []))
  } catch (e) { offset.value -= PAGE }
  loading.value = false
}
async function refreshMeta() {
  try {
    const [s, t, tl, d] = await Promise.all([api.stats(), api.tags(), api.timeline(), api.dirs()])
    stats.value = s; tags.value = t; timeline.value = tl; dirs.value = d
  } catch (e) { /* 静默 */ }
}

/* 刷新当前页（保留滚动），标记/缩略图状态变化后调用 */
async function refreshItems() {
  try {
    const r = await api.assets(filterParams({ offset: 0, limit: Math.max(items.value.length, PAGE) }))
    if ((r.items || []).length >= items.value.length || r.total <= (r.items || []).length) {
      const st = view() ? view().scrollTop : 0
      items.value = r.items || []
      total.value = r.total || 0
      await nextTick()
      if (view()) view().scrollTop = st
    }
  } catch (e) {}
}

/* ---------- 选择：单击 toggle 选中/取消，Shift 连选 ---------- */
function clickCell(a, e) {
  const idx = items.value.indexOf(a)
  if (e.shiftKey && lastClickIdx >= 0) {
    const [s, t] = [Math.min(lastClickIdx, idx), Math.max(lastClickIdx, idx)]
    selection.clear()
    for (let i = s; i <= t; i++) selection.add(items.value[i].id)
  } else {
    selection.has(a.id) ? selection.delete(a.id) : selection.add(a.id)
    lastClickIdx = idx
  }
}

/* ---------- 标记 ---------- */
async function patchAsset(a, body) {
  try {
    await api.patchAsset(a.id, body)
    Object.assign(a, body)
    refreshMeta()
  } catch (e) { toast('操作失败: ' + e.message, 'bad') }
}
async function setRating(a, n) {
  await patchAsset(a, { rating: a.rating === n ? 0 : n })
}
async function batchOp(op) {
  const ids = [...selection]
  if (!ids.length) return
  try {
    await api.batch(ids, op)
    await refreshItems(); refreshMeta()
    toast('批量操作完成（' + ids.length + ' 项）', 'good')
  } catch (e) { toast('批量操作失败: ' + e.message, 'bad') }
}

/* ---------- 筛选切换 ---------- */
function onSearch() { clearTimeout(searchTimer); searchTimer = setTimeout(() => reload(), 250) }
function setType(v) { filter.type = v; reload() }
function setStatus(v) { filter.status = v; reload() }
function toggleStatus(v) { filter.status = filter.status === v ? '' : v; reload() }
function toggleRating(n) { filter.rating = filter.rating === n ? null : n; reload() }
const ratingCount = n => stats.value['rating' + n] || 0

function openRatingModal() {
  const ids = [...selection]
  if (!ids.length) return
  openModal('批量评分', `
    <div class="rating-row" id="ratingRow"></div>
    <div class="hint">为 ${ids.length} 个所选素材设置星级评分，点击星星选择分数；✕ 清除评分。</div>`, [
    { label: '取消', onClick: closeModal },
  ])
  nextTick(() => {
    const row = document.getElementById('ratingRow')
    if (!row) return
    row.innerHTML = ''
    for (let n = 1; n <= 5; n++) {
      const b = document.createElement('button')
      b.className = 'star-btn big'
      b.textContent = '★'
      b.onclick = async () => {
        try {
          await api.batch(ids, 'rating', n)
          await refreshItems(); refreshMeta()
          toast('评分完成（' + ids.length + ' 项）', 'good')
          closeModal()
        } catch (e) { toast('评分失败: ' + e.message, 'bad') }
      }
      row.appendChild(b)
    }
    const clr = document.createElement('button')
    clr.className = 'star-btn big clear'
    clr.textContent = '✕'
    clr.title = '清除评分'
    clr.onclick = async () => {
      try {
        await api.batch(ids, 'rating', 0)
        await refreshItems(); refreshMeta()
        toast('评分已清除', 'good')
        closeModal()
      } catch (e) { toast('评分失败: ' + e.message, 'bad') }
    }
    row.appendChild(clr)
  })
}
function toggle(k) { if (k === 'fav') filter.fav = !filter.fav; reload() }
function setRange(node) {
  if (!node) { filter.from = null; filter.to = null } else { filter.from = node.from; filter.to = node.to }
  reload()
}
const isRangeOn = n => filter.from === n.from && filter.to === n.to
function toggleTag(id) { filter.tagId = filter.tagId === id ? null : id; reload() }
const sortCycles = [['date','desc'],['date','asc'],['name','asc'],['size','desc']]
function cycleSort() {
  const cur = sortCycles.findIndex(c => c[0] === sort.by && c[1] === sort.dir)
  const nx = sortCycles[(cur + 1) % sortCycles.length]
  sort.by = nx[0]; sort.dir = nx[1]; reload()
}
const sortLabel = computed(() => ({ date: '时间', name: '文件名', size: '大小' }[sort.by]) + (sort.dir === 'desc' ? ' ↓' : ' ↑'))
const statsText = computed(() => `共 ${total.value} 项（图片 ${stats.value.img || 0} · 视频 ${stats.value.vid || 0}）· 已选片 ${stats.value.pick || 0}`)
const footerRight = computed(() => {
  if (stats.value.thumbPending > 0) return `缩略图生成中… 剩余 ${stats.value.thumbPending}`
  return `单击选中/再点取消 · Shift 连选 · 双击预览 · 快捷键 F/P/X 打标 · 1-5 评分`
})

/* ---------- 标签管理 ---------- */
async function newTag() {
  const name = prompt('新建标签名称：')
  if (!name || !name.trim()) return
  try { await api.createTag(name.trim()); refreshMeta(); toast('标签已创建', 'good') }
  catch (e) { toast('创建失败: ' + e.message, 'bad') }
}
async function delTag(t) {
  if (!confirm(`删除标签「${t.name}」？将同时从所有素材移除。`)) return
  try {
    await api.deleteTag(t.id)
    if (filter.tagId === t.id) filter.tagId = null
    refreshMeta(); refreshItems(); toast('标签已删除')
  } catch (e) { toast('删除失败', 'bad') }
}
async function openTagModal() {
  const ids = [...selection]
  if (!ids.length) return
  // 每次打开都重新查询所选资产的标签关联（服务端为准），
  // 避免换一张图后弹窗残留上一张图的选中态
  let map = {}
  try { map = await api.tagMap(ids) } catch (e) { toast('查询标签关联失败: ' + e.message, 'bad'); return }
  const counts = {}
  ids.forEach(id => (map[String(id)] || []).forEach(tid => { counts[tid] = (counts[tid] || 0) + 1 }))
  const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]))
  const pillsHtml = () => tags.value.map(t =>
    `<span class="tagpill ${counts[t.id] ? 'on' : ''}" data-id="${t.id}">${esc(t.name)}</span>`).join('')
  openModal('为 ' + ids.length + ' 个资产打标签', `
    <div class="pills" id="tagPills"></div>
    <div class="frow"><label>新建并应用</label><input id="newTagInput" placeholder="标签名，回车确认"></div>
    <div class="hint">点击标签切换应用/移除；新建的标签将应用到全部所选资产。</div>`, [
    { label: '完成', primary: true, onClick: closeModal },
  ])
  await nextTick()
  const pillsBox = document.getElementById('tagPills')
  // 强制重建标签 DOM：v-html 在字符串不变时跳过更新，
  // 复用旧节点会残留上次点击的“选中”class
  const render = () => {
    if (!pillsBox) return
    pillsBox.innerHTML = pillsHtml() || '还没有标签，在下面新建'
    pillsBox.querySelectorAll('.tagpill').forEach(p => {
      p.onclick = async () => {
        const id = +p.dataset.id
        const add = !counts[id]
        try {
          await api.setTags(ids, id, add)
        } catch (e) { toast('标签操作失败: ' + e.message, 'bad'); return }
        counts[id] = add ? ids.length : 0
        render()
        refreshMeta(); refreshItems()
      }
    })
  }
  render()
  const inp = document.getElementById('newTagInput')
  if (inp) inp.onkeydown = async e => {
    if (e.key !== 'Enter' || !inp.value.trim()) return
    try {
      const t = await api.createTag(inp.value.trim())
      await api.setTags(ids, t.id, true)
      inp.value = ''
      await refreshMeta()
      counts[t.id] = ids.length
      render()
      refreshItems()
    } catch (err) { toast('创建标签失败: ' + err.message, 'bad') }
  }
}
/* ---------- 导入 ---------- */
async function doImport() {
  importing.value = true; busy.value = true; statusText.value = '选择文件夹…'
  try {
    const r = await api.pickDir()
    if (r.cancelled) { statusText.value = '就绪' }
    else if (r.dir) {
      statusText.value = `正在索引 ${r.dir} …`
      const res = await api.importFolder(r.dir)
      toast(`索引完成：新增 ${res.added}，跳过未变化 ${res.matched}，库共 ${res.dbTotal} 项`, 'good')
      await reload(); refreshMeta()
      statusText.value = '就绪'
    } else if (r.error) { toast('选择文件夹失败: ' + r.error, 'bad'); statusText.value = '就绪' }
  } catch (e) { toast('导入失败: ' + e.message, 'bad'); statusText.value = '就绪' }
  importing.value = false; busy.value = false
}

/* ---------- 导出 ---------- */
function openExport(scope) { openExportAsync(scope) }

async function openExportAsync(scopeMode) {
  const desc = scopeMode === 'sel' ? `当前所选 ${selection.size} 项`
             : scopeMode === 'picks' ? `全部选片旗标 ${stats.value.pick || 0} 项`
             : `当前筛选结果 ${total.value} 项`
  if (scopeMode === 'sel' && !selection.size) { toast('先选中素材', 'warn'); return }
  if (scopeMode === 'picks' && !(stats.value.pick > 0)) { toast('还没有选片旗标：按 P 键或批量栏「选片」', 'warn'); return }
  if (scopeMode !== 'sel' && scopeMode !== 'picks' && !total.value) { toast('当前筛选没有素材', 'warn'); return }

  openModal(scopeMode === 'picks' ? '选片到新目录' : '批量导出', `
    <div class="frow"><label>导出范围</label><span>${desc}</span></div>
    <div class="frow"><label>导出方式</label>
      <div class="opts">
        <div class="opt on" id="optDir">复制到指定目录<small>弹出系统对话框选择目录，直接复制原文件</small></div>
        <div class="opt" id="optZip">打包 ZIP 下载<small>浏览器下载，保存到浏览器默认下载目录</small></div>
      </div>
    </div>
    <div class="frow"><label>文件名前缀</label><input id="expPrefix" placeholder="可选，如 ProjectA_"></div>
    <div class="hint">✅ 导出是<b>复制</b>，不移动不修改原文件；重名自动追加序号。</div>`, [
    { label: '取消', onClick: closeModal },
    { label: '开始导出', primary: true, onClick: () => doExport(scopeMode) },
  ])
  await nextTick()
  let way = 'dir'
  const optDir = document.getElementById('optDir'), optZip = document.getElementById('optZip')
  if (optDir) optDir.onclick = () => { way = 'dir'; optDir.classList.add('on'); optZip && optZip.classList.remove('on') }
  if (optZip) optZip.onclick = () => { way = 'zip'; optZip.classList.add('on'); optDir && optDir.classList.remove('on') }
  window.__exportWay = () => way
}

async function doExport(scopeMode) {
  const way = window.__exportWay ? window.__exportWay() : 'dir'
  const prefix = (document.getElementById('expPrefix') || {}).value || ''
  const body = scopeMode === 'sel' ? { ids: [...selection], prefix }
             : scopeMode === 'picks' ? { pickAll: true, prefix }
              : { filter: { q: filter.q, type: filter.type, status: filter.status, fav: filter.fav, rating: filter.rating, from: filter.from, to: filter.to, tagId: filter.tagId }, prefix }
  closeModal()
  busy.value = true
  try {
    if (way === 'dir') {
      statusText.value = '选择目标目录…'
      const pd = await api.pickDir()
      if (pd.cancelled) { statusText.value = '就绪'; busy.value = false; return }
      if (pd.error || !pd.dir) { toast('选择目录失败: ' + (pd.error || '未获取到目录'), 'bad'); statusText.value = '就绪'; busy.value = false; return }
      body.targetDir = pd.dir
      statusText.value = '正在复制文件…'
      const r = await api.exportDir(body)
      toast(`导出完成：成功 ${r.ok} 项${r.fail ? '，失败 ' + r.fail + ' 项' : ''} → ${r.dir}`, r.fail ? 'warn' : 'good')
    } else {
      statusText.value = '正在打包 ZIP…'
      const blob = await api.exportZip(body)
      const url = URL.createObjectURL(blob)
      const a = document.createElement('a')
      a.href = url; a.download = `DAM导出_${new Date().toISOString().slice(0,10)}.zip`
      a.click(); setTimeout(() => URL.revokeObjectURL(url), 5000)
      toast('ZIP 已开始下载', 'good')
    }
  } catch (e) { toast('导出失败: ' + e.message, 'bad') }
  statusText.value = '就绪'; busy.value = false
}

/* ---------- 大图预览 ---------- */
function openLb(a) {
  // 双击会先触发两次 click（toggle 两次相互抵消），这里恢复选中，与资源管理器体验一致
  selection.add(a.id)
  lb.idx = items.value.indexOf(a)
  lb.asset = a
  lb.open = true
}
function lbShift(d) {
  const nx = Math.min(items.value.length - 1, Math.max(0, lb.idx + d))
  lb.idx = nx; lb.asset = items.value[nx]
}
const lbFav = () => lb.asset && patchAsset(lb.asset, { fav: lb.asset.fav ? 0 : 1 })
const lbPick = () => lb.asset && patchAsset(lb.asset, { pick: lb.asset.pick === 1 ? 0 : 1 })
const lbRej = () => lb.asset && patchAsset(lb.asset, { pick: lb.asset.pick === -1 ? 0 : -1 })
const lbSetRating = n => lb.asset && patchAsset(lb.asset, { rating: lb.asset.rating === n ? 0 : n })
function lbDownload() {
  if (!lb.asset) return
  const a = document.createElement('a')
  a.href = downloadUrl(lb.asset.id)
  a.download = lb.asset.name || ''
  document.body.appendChild(a)
  a.click()
  a.remove()
}

/* ---------- 弹窗/提示 ---------- */
function openModal(title, body, buttons) {
  modal.title = title; modal.body = body; modal.buttons = buttons || []
  modal.show = true
}
const closeModal = () => { modal.show = false }
function showHelp() {
  openModal('使用说明', `
    <b>这是什么</b><br>本地素材库原型（Windows 桌面版）：Spring Boot + SQLite 内置数据库 + Vue 3。<br>只索引不搬动，所有数据保存在本机数据目录。<br><br>
    <b>流程</b><br>1.「导入文件夹」→ 系统目录选择框 → 自动索引（名称/类型/大小/EXIF 时间）<br>
    2. 左侧时间分段浏览；顶部按文件名搜索<br>
    3. 单击选中、再点取消；<kbd>Shift</kbd> 连选；工具栏「小/中/大」切换缩略图尺寸；双击预览（视频可直接播放）<br>
    4. 批量栏：收藏 / 选片 / 拒绝 / 评分 / 打标签 / 导出<br>
    5.「选片到新目录」：所有 ✓ 旗标一键复制到新文件夹<br><br>
    <b>星级评分</b><br>悬停缩略图点星星打分（1-5 星，再点同星取消）；大图预览按 <kbd>1</kbd>-<kbd>5</kbd> 打分；左侧按星级筛选。<br><br>
    <b>快捷键</b><br><kbd>A</kbd> 全选 <kbd>F</kbd> 收藏 <kbd>P</kbd> 选片 <kbd>X</kbd> 拒绝 <kbd>U</kbd> 清除 <kbd>Esc</kbd> 取消<br><br>
    <b>数据与隐私</b><br>· 标记/标签/索引全部存于本机 SQLite，重启不丢；<br>· 关闭窗口后程序驻留系统托盘，托盘菜单一键退出；<br>· 无任何网络上传行为（AI 打标等功能后续版本可选）。`, [
    { label: '知道啦', primary: true, onClick: closeModal },
  ])
}
let toastSeq = 0
function toast(msg, kind = '') {
  const id = ++toastSeq
  toasts.push({ id, msg, kind })
  setTimeout(() => { const i = toasts.findIndex(t => t.id === id); if (i >= 0) toasts.splice(i, 1) }, 3000)
}

/* ---------- 键盘 ---------- */
function onKey(e) {
  if (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA') return
  const k = e.key.toLowerCase()
  // 弹窗打开期间屏蔽素材快捷键，避免误改选择/标记；Esc 只关弹窗
  if (modal.show) { if (k === 'escape') closeModal(); return }
  if (lb.open) {
    if (k === 'escape') lb.open = false
    else if (k === 'arrowleft') lbShift(-1)
    else if (k === 'arrowright') lbShift(1)
    else if (k === 'f') lbFav()
    else if (k === 'p') lbPick()
    else if (k === 'x') lbRej()
    else if (k >= '1' && k <= '5') lbSetRating(+k)
    e.preventDefault(); return
  }
  if (k === 'escape') { selection.clear(); return }
  if (!selection.size) return
  if (k === 'a') { items.value.forEach(a => selection.add(a.id)); e.preventDefault() }
  else if (k === 'f') batchOp('fav')
  else if (k === 'p') batchOp('pick')
  else if (k === 'x') batchOp('rej')
  else if (k === 'u') batchOp('clear')
}

/* ---------- 轮询（缩略图生成进度） ---------- */
async function poll() {
  try {
    const s = await api.stats()
    const prev = stats.value.thumbPending || 0
    stats.value = { ...stats.value, ...s }
    if (s.thumbPending > 0) {
      busy.value = true
      if (prev !== s.thumbPending) refreshItems()
    } else if (prev > 0) {
      busy.value = false
      refreshItems()
    }
  } catch (e) {}
}

/* ---------- 生命周期 ---------- */
onMounted(async () => {
  recalcCols()
  window.addEventListener('resize', recalcCols)
  document.addEventListener('keydown', onKey)
  await reload()
  refreshMeta()
  pollTimer = setInterval(poll, 2500)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', recalcCols)
  document.removeEventListener('keydown', onKey)
  clearInterval(pollTimer)
})
</script>

<style src="./style.css"></style>

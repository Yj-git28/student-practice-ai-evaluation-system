<template>
  <div class="gs-wrap" ref="wrapRef">
    <!-- 搜索框：回车搜索、输入联想、上下键选择 -->
    <el-input
      ref="inputRef"
      v-model="keyword"
      class="gs-input"
      placeholder="全局搜索：实训 / 成果 / 用户…"
      clearable
      @input="onInput"
      @keydown.enter.prevent="onEnter"
      @keydown.down.prevent="moveActive(1)"
      @keydown.up.prevent="moveActive(-1)"
      @keydown.esc="closePanel"
      @focus="openPanel"
      @clear="closePanel"
    >
      <template #prefix>
        <el-icon><Search/></el-icon>
      </template>
    </el-input>

    <!-- 联想下拉：数据来自 ES completion suggester（FST），不是数据库 like -->
    <transition name="gs-fade">
      <div v-if="panelVisible && (suggests.length || suggestLoading)" class="gs-panel">
        <div v-if="suggestLoading && !suggests.length" class="gs-tip">联想中…</div>
        <div
          v-for="(s, i) in suggests"
          :key="i"
          class="gs-item"
          :class="{ active: i === activeIndex }"
          @mouseenter="activeIndex = i"
          @mousedown.prevent="pickSuggest(s)"
        >
          <el-tag size="small" :type="tagType(s.type)" effect="plain">{{ typeName(s.type) }}</el-tag>
          <span class="gs-item-text" v-html="safeHighlight(s.highlightText || escapeHtml(s.text))"></span>
          <span class="gs-item-go">↵</span>
        </div>
      </div>
    </transition>

    <!-- 结果弹窗 -->
    <el-dialog v-model="dialogVisible" width="860px" top="6vh" :show-close="true" class="gs-dialog">
      <template #header>
        <div class="gs-dialog-title">
          <span>全局搜索</span>
          <span class="gs-kw">“{{ lastKw }}”</span>
          <span v-if="result.took" class="gs-meta">ES 耗时 {{ result.took }} ms · 命中 {{ result.total }} 条</span>
        </div>
      </template>

      <div v-if="result.degraded" class="gs-degraded">
        <el-alert type="warning" :closable="false" :title="result.msg || 'Elasticsearch 暂不可用'"/>
      </div>

      <template v-else>
        <!-- 分类页签：数字来自 ES terms 聚合 -->
        <div class="gs-tabs">
          <span class="gs-tab" :class="{ on: !type }" @click="switchType('')">全部 {{ result.total }}</span>
          <span
            v-for="(cnt, key) in result.facets || {}"
            :key="key"
            class="gs-tab"
            :class="{ on: type === key }"
            @click="switchType(key)"
          >{{ typeName(key) }} {{ cnt }}</span>
        </div>

        <div v-loading="loading" class="gs-list">
          <div v-if="!loading && !items.length" class="gs-empty">没有匹配的内容，换个关键词试试</div>
          <div v-for="(it, i) in items" :key="i" class="gs-row">
            <div class="gs-row-head">
              <el-tag size="small" :type="tagType(it.type)" effect="plain">{{ typeName(it.type) }}</el-tag>
              <span class="gs-title" v-html="safeHighlight(it.highlightTitle || escapeHtml(it.title))"></span>
            </div>
            <div class="gs-snippet">
              <span
                v-for="(f, j) in (it.highlightContent && it.highlightContent.length ? it.highlightContent : [it.content])"
                :key="j"
                v-html="safeHighlight(f)"
              ></span>
            </div>
            <div class="gs-row-foot">
              <span>匹配度 {{ it.score }}</span>
              <span v-if="it.createTime">· {{ it.createTime }}</span>
            </div>
          </div>
        </div>

        <div v-if="result.total > 0" class="gs-pager">
          <el-pagination
            v-model:current-page="page"
            :page-size="size"
            :total="result.total"
            layout="prev, pager, next"
            background
            @current-change="doSearch"
          />
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { Search } from '@element-plus/icons-vue'
import request from '@/utils/request'

const keyword = ref('')
const lastKw = ref('')
const suggests = ref([])
const suggestLoading = ref(false)
const panelVisible = ref(false)
const activeIndex = ref(-1)
const inputRef = ref(null)
const wrapRef = ref(null)

const dialogVisible = ref(false)
const loading = ref(false)
const page = ref(1)
const size = 10
const type = ref('')
const items = ref([])
const result = reactive({ total: 0, took: 0, facets: {}, degraded: false, msg: '' })

const TYPE_MAP = { training: '实训', result: '成果', user: '用户' }
const typeName = t => TYPE_MAP[t] || (t ? t : '其他')
const tagType = t => (t === 'training' ? 'primary' : t === 'result' ? 'success' : 'info')

/* ---------- 安全高亮：ES 返回的 highlight 片段先转义，再只放行 <em> ---------- */
const escapeHtml = s => String(s == null ? '' : s)
  .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
  .replace(/"/g, '&quot;').replace(/'/g, '&#39;')

const safeHighlight = s => escapeHtml(s)
  .replace(/&lt;em(?: class=&quot;es-hl&quot;)?&gt;/g, '<em class="es-hl">')
  .replace(/&lt;\/em&gt;/g, '</em>')
  // smartcn 会把"实训"切成"实""训"两个词，相邻高亮需要合并成一个
  .replace(/<\/em><em class="es-hl">/g, '')

/* ---------- 输入联想（防抖 300ms + 丢弃过期响应） ---------- */
let timer = null
let seq = 0

const onInput = () => {
  panelVisible.value = true
  activeIndex.value = -1
  const kw = keyword.value.trim()
  if (!kw) {
    suggests.value = []
    suggestLoading.value = false
    return
  }
  clearTimeout(timer)
  timer = setTimeout(() => fetchSuggest(kw), 300)
}

const fetchSuggest = async kw => {
  const mySeq = ++seq
  suggestLoading.value = true
  try {
    const res = await request.get('/search/suggest', { params: { kw } })
    if (mySeq !== seq) return
    suggests.value = (res.data || []).map(s => ({
      ...s,
      // 联想是自己拼的前缀，这里给前缀加 <em> 做视觉提示
      highlightText: insertEm(s.text, kw)
    }))
  } catch (e) {
    if (mySeq === seq) suggests.value = []
  } finally {
    if (mySeq === seq) suggestLoading.value = false
  }
}

/// 只高亮第一处前缀，且先转义再拼标签，避免 XSS
const insertEm = (text, kw) => {
  const t = String(text || '')
  const idx = t.toLowerCase().indexOf(String(kw).toLowerCase())
  if (idx < 0) return escapeHtml(t)
  return escapeHtml(t.slice(0, idx)) + '<em class="es-hl">' +
    escapeHtml(t.slice(idx, idx + kw.length)) + '</em>' + escapeHtml(t.slice(idx + kw.length))
}

const openPanel = () => {
  if (keyword.value.trim()) panelVisible.value = true
}

const closePanel = () => {
  panelVisible.value = false
  activeIndex.value = -1
}

const moveActive = step => {
  if (!suggests.value.length) return
  const n = suggests.value.length
  activeIndex.value = (activeIndex.value + step + n) % n
}

const pickSuggest = s => {
  keyword.value = s.text
  closePanel()
  runSearch(s.text)
}

const onEnter = () => {
  if (activeIndex.value >= 0 && suggests.value[activeIndex.value]) {
    pickSuggest(suggests.value[activeIndex.value])
    return
  }
  const kw = keyword.value.trim()
  if (kw) runSearch(kw)
}

/* ---------- 结果查询 ---------- */
const runSearch = kw => {
  lastKw.value = kw
  page.value = 1
  type.value = ''
  dialogVisible.value = true
  doSearch()
}

const switchType = t => {
  type.value = t
  page.value = 1
  doSearch()
}

const doSearch = async () => {
  if (!lastKw.value) return
  loading.value = true
  try {
    const res = await request.get('/search/global', {
      params: { kw: lastKw.value, type: type.value || undefined, page: page.value, size }
    })
    const d = res.data || {}
    result.total = d.total || 0
    result.took = d.took || 0
    result.facets = d.facets || {}
    result.degraded = !!d.degraded
    result.msg = d.msg || ''
    items.value = d.items || []
  } catch (e) {
    items.value = []
    result.total = 0
  } finally {
    loading.value = false
  }
}

/* 点空白处收起联想面板 */
const onClickOutside = e => {
  if (wrapRef.value && !wrapRef.value.contains(e.target)) closePanel()
}

onMounted(() => {
  document.addEventListener('click', onClickOutside)
  nextTick(() => inputRef.value && inputRef.value.focus && inputRef.value.focus())
})
onBeforeUnmount(() => document.removeEventListener('click', onClickOutside))
</script>

<style scoped>
.gs-wrap {
  position: relative;
  width: 360px;
}

.gs-input :deep(.el-input__wrapper) {
  border-radius: 18px;
}

.gs-panel {
  position: absolute;
  top: 44px;
  left: 0;
  right: 0;
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 8px;
  box-shadow: 0 6px 20px rgba(0, 0, 0, .12);
  z-index: 3000;
  padding: 6px 0;
  max-height: 320px;
  overflow: auto;
}

.gs-tip {
  padding: 10px 14px;
  color: #909399;
  font-size: 13px;
}

.gs-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  cursor: pointer;
  font-size: 14px;
}

.gs-item.active {
  background: #ecf5ff;
}

.gs-item-text {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.gs-item-go {
  color: #c0c4cc;
  font-size: 12px;
}

.gs-dialog-title {
  display: flex;
  align-items: baseline;
  gap: 10px;
  font-size: 16px;
  font-weight: 600;
}

.gs-kw {
  color: #409eff;
}

.gs-meta {
  font-size: 12px;
  color: #909399;
  font-weight: 400;
}

.gs-tabs {
  display: flex;
  gap: 18px;
  border-bottom: 1px solid #ebeef5;
  padding-bottom: 8px;
  margin-bottom: 8px;
}

.gs-tab {
  cursor: pointer;
  font-size: 13px;
  color: #606266;
  padding: 2px 4px;
  border-radius: 4px;
}

.gs-tab.on {
  color: #409eff;
  background: #ecf5ff;
  font-weight: 600;
}

.gs-list {
  min-height: 200px;
  max-height: 56vh;
  overflow: auto;
}

.gs-empty {
  padding: 40px 0;
  text-align: center;
  color: #909399;
  font-size: 14px;
}

.gs-row {
  padding: 12px 4px;
  border-bottom: 1px dashed #f0f0f0;
}

.gs-row-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.gs-title {
  font-size: 15px;
  color: #303133;
}

.gs-snippet {
  margin-top: 6px;
  font-size: 13px;
  color: #606266;
  line-height: 1.6;
}

.gs-row-foot {
  margin-top: 6px;
  font-size: 12px;
  color: #a8abb2;
  display: flex;
  gap: 6px;
}

.gs-pager {
  display: flex;
  justify-content: flex-end;
  padding-top: 10px;
}

.gs-fade-enter-active,
.gs-fade-leave-active {
  transition: opacity .15s;
}

.gs-fade-enter-from,
.gs-fade-leave-to {
  opacity: 0;
}
</style>

<style>
/* 高亮样式要全局生效：v-html 内容不受 scoped 影响 */
.es-hl {
  color: #e6a23c;
  font-style: normal;
  font-weight: 600;
  background: #fdf6ec;
  padding: 0 2px;
  border-radius: 2px;
}
</style>

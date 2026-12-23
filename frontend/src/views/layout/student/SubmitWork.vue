<template>
  <el-card>
    <template #header>
      <div class="header">
        <span>实训成果提交 &amp; AI评价查看</span>
        <el-button size="small" @click="loadMyList">刷新记录</el-button>
      </div>
    </template>

    <el-alert
      v-if="!trainingId"
      type="warning"
      :closable="false"
      show-icon
      title="未指定实训任务，请先在下拉框中选择要提交的任务"/>

    <el-form label-width="100px" class="submit-form">
      <el-form-item label="实训任务">
        <el-select
          v-if="!trainingId"
          v-model="selectedTaskId"
          placeholder="请选择实训任务"
          filterable
          style="width:100%"
          @change="onTaskChange">
          <el-option
            v-for="item in taskOptions"
            :key="item.trainingId"
            :label="item.trainingName"
            :value="item.trainingId"/>
        </el-select>
        <div v-else class="task-info">
          <span class="task-name">{{ taskInfo.trainingName || '加载中...' }}</span>
          <span class="task-deadline">截止时间：{{ formatTime(taskInfo.endTime) }}</span>
        </div>
      </el-form-item>

      <el-form-item label="成果文件">
        <div class="upload-box">
          <el-upload
            ref="uploadRef"
            :auto-upload="false"
            :show-file-list="false"
            accept=".pdf,.doc,.docx,.pptx,.jpg,.jpeg,.png"
            :on-change="handleFileChange">
            <el-button type="primary">选择实训报告/截图文件</el-button>
          </el-upload>
          <span class="upload-tip">支持 pdf / doc / docx / pptx / jpg / jpeg / png，单个文件不超过 20MB</span>
          <div v-if="selectedFile" class="file-picked">
            已选择：{{ selectedFile.name }}（{{ formatSize(selectedFile.size) }}）
          </div>
        </div>
      </el-form-item>

      <el-form-item>
        <el-button type="success" :loading="submitting" :disabled="!trainingId" v-has-perm="'training:submit'" @click="submitWork">
          {{ submitting ? '上传中...' : '确认提交成果' }}
        </el-button>
        <el-progress
          v-if="submitting"
          :percentage="uploadProgress"
          :stroke-width="14"
          style="max-width:360px;margin-top:10px"/>
      </el-form-item>
    </el-form>

    <template v-if="aiResult">
      <el-divider content-position="left">AI 初步核查评价结果</el-divider>
      <el-descriptions border :column="2">
        <el-descriptions-item label="AI 综合得分">{{ aiResult.aiScore ?? '-' }}</el-descriptions-item>
        <el-descriptions-item label="提交记录ID">{{ aiResult.resultId ?? '-' }}</el-descriptions-item>
      </el-descriptions>
      <el-alert
        :title="'AI 评语：' + (aiResult.aiComment || '暂无评语')"
        type="info"
        :closable="false"
        class="ai-comment"/>
      <el-descriptions v-if="latestFinal" border :column="2" class="final-box">
        <el-descriptions-item label="教师最终分数">{{ latestFinal.finalScore }}</el-descriptions-item>
        <el-descriptions-item label="教师评语">{{ latestFinal.teacherComment || '-' }}</el-descriptions-item>
        <el-descriptions-item label="复核时间">{{ formatTime(latestFinal.reviewTime) }}</el-descriptions-item>
      </el-descriptions>
      <el-alert
        v-else
        title="教师尚未复核，当前展示的是 AI 初评得分"
        type="warning"
        :closable="false"
        class="ai-comment"/>
    </template>

    <el-divider content-position="left">我的提交记录</el-divider>
    <el-table :data="myList" border v-loading="myLoading" empty-text="暂无提交记录">
      <el-table-column label="提交时间" width="160">
        <template #default="{ row }">{{ formatTime(row.submitTime) }}</template>
      </el-table-column>
      <el-table-column prop="fileName" label="提交文件" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <template v-if="row.fileName">
            <el-button link type="primary" class="file-link" @click="previewResultFile(row.resultId, row.fileName)">
              {{ row.fileName }}
            </el-button>
            <el-button link type="primary" size="small" class="download-link" title="下载文件"
                       @click="downloadResultFile(row.resultId, row.fileName)">下载</el-button>
          </template>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column prop="aiScore" label="AI 得分" width="90">
        <template #default="{ row }">{{ row.aiScore ?? '-' }}</template>
      </el-table-column>
      <el-table-column prop="aiComment" label="AI 评语" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">{{ row.aiComment || '-' }}</template>
      </el-table-column>
      <el-table-column label="最终分数" width="100">
        <template #default="{ row }">
          <span v-if="row.finalScore !== null && row.finalScore !== undefined">{{ row.finalScore }}</span>
          <el-tag v-else type="info" size="small">待复核</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="teacherComment" label="教师评语" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">{{ row.teacherComment || '-' }}</template>
      </el-table-column>
    </el-table>
  </el-card>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import request from '@/utils/request'
import { trackEvent } from '@/utils/behavior'
import { ElMessage } from 'element-plus'
import { track } from '@/utils/tracker'
import { downloadResultFile, previewResultFile } from '@/utils/download'
import CryptoJS from 'crypto-js'

const ALLOW_SUFFIX = ['pdf', 'doc', 'docx', 'pptx', 'jpg', 'jpeg', 'png']
const MAX_SIZE = 20 * 1024 * 1024
// 分片大小 1MB；后端单片校验、乱序重组、断点续传均按序号处理
const CHUNK_SIZE = 1024 * 1024
const CHUNK_RETRY = 3

const route = useRoute()
const router = useRouter()

const trainingId = ref(route.query.trainingId ? Number(route.query.trainingId) : null)
const selectedTaskId = ref(null)
const taskOptions = ref([])
const taskInfo = ref({})

const uploadRef = ref(null)
const selectedFile = ref(null)
const submitting = ref(false)
const uploadProgress = ref(0)
const aiResult = ref(null)

const myList = ref([])
const myLoading = ref(false)

const latestFinal = computed(() => {
  if (!aiResult.value) return null
  const hit = myList.value.find(item =>
    String(item.resultId) === String(aiResult.value.resultId)
  )
  return hit && hit.finalScore !== null && hit.finalScore !== undefined ? hit : null
})

function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 16)
}

function formatSize(bytes) {
  if (!bytes && bytes !== 0) return '-'
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

async function loadTaskOptions() {
  try {
    const res = await request.get('/training/page', { params: { page: 1, size: 100 } })
    if (res.code === 200 && res.data) taskOptions.value = res.data.list || []
  } catch (e) {
    taskOptions.value = []
  }
}

async function loadTaskInfo() {
  if (!trainingId.value) return
  try {
    const res = await request.get(`/training/${trainingId.value}`)
    if (res.code === 200 && res.data) taskInfo.value = res.data
  } catch (e) {
    taskInfo.value = {}
  }
}

async function loadMyList() {
  if (!trainingId.value) {
    myList.value = []
    return
  }
  myLoading.value = true
  try {
    const res = await request.get('/result/my', { params: { trainingId: trainingId.value } })
    myList.value = res.code === 200 ? (res.data || []) : []
  } catch (e) {
    myList.value = []
  } finally {
    myLoading.value = false
  }
}

function onTaskChange(value) {
  trainingId.value = value
  aiResult.value = null
  router.replace({ path: route.path, query: { trainingId: value } })
  loadTaskInfo()
  loadMyList()
}

function handleFileChange(uploadFile) {
  const raw = uploadFile?.raw
  if (!raw) return
  const ext = String(raw.name).split('.').pop().toLowerCase()
  if (!ALLOW_SUFFIX.includes(ext)) {
    ElMessage.error('文件格式不支持，仅允许 pdf / doc / docx / jpg / jpeg / png')
    uploadRef.value?.clearFiles()
    selectedFile.value = null
    return
  }
  if (raw.size > MAX_SIZE) {
    ElMessage.error('文件大小不能超过 20MB')
    uploadRef.value?.clearFiles()
    selectedFile.value = null
    return
  }
  selectedFile.value = raw
}

/** 整文件 MD5：按分片逐块更新摘要，作为秒传/去重与合并复核的指纹 */
async function computeFileMd5(file, chunkSize) {
  const md5 = CryptoJS.algo.MD5.create()
  let offset = 0
  while (offset < file.size) {
    const blob = file.slice(offset, Math.min(file.size, offset + chunkSize))
    const buf = await blob.arrayBuffer()
    md5.update(CryptoJS.lib.WordArray.create(buf))
    offset += chunkSize
  }
  return md5.finalize().toString()
}

/** 单片 MD5：随分片一起上报，后端落盘前重算比对，损坏则要求重传该片 */
async function computeBlobMd5(blob) {
  const buf = await blob.arrayBuffer()
  return CryptoJS.MD5(CryptoJS.lib.WordArray.create(buf)).toString()
}

/** 分片上传：失败/损坏重试 CHUNK_RETRY 次，只重传当前这一片 */
async function uploadChunkWithRetry(uploadId, index, md5, blob) {
  let lastErr = null
  for (let attempt = 0; attempt <= CHUNK_RETRY; attempt++) {
    try {
      const fd = new FormData()
      fd.append('uploadId', uploadId)
      fd.append('chunkIndex', index)
      fd.append('chunkMd5', md5)
      fd.append('file', blob, `${index}.part`)
      const res = await request.post('/upload/chunk', fd, { timeout: 30000 })
      if (res.code !== 200) {
        throw new Error(res.msg || '分片上传失败')
      }
      return
    } catch (e) {
      lastErr = e
      // 413 是请求体超限，重试无用，立即中止；由 request 拦截器提示“文件过大”
      if (e?.response?.status === 413) throw e
      if (attempt < CHUNK_RETRY) {
        await new Promise(r => setTimeout(r, 500 * (attempt + 1)))
      }
    }
  }
  throw lastErr
}

async function submitWork() {
  if (!trainingId.value) {
    ElMessage.warning('请先选择实训任务')
    return
  }
  const file = selectedFile.value
  if (!file) {
    ElMessage.warning('请选择要提交的成果文件')
    return
  }

  submitting.value = true
  uploadProgress.value = 0
  try {
    const chunkCount = Math.ceil(file.size / CHUNK_SIZE)
    const fileMd5 = await computeFileMd5(file, CHUNK_SIZE)

    // 1. 初始化：判断秒传命中、断点续传或新建任务
    const initRes = await request.post('/upload/init', {
      trainingId: trainingId.value,
      fileName: file.name,
      fileSize: file.size,
      fileMd5,
      chunkSize: CHUNK_SIZE,
      chunkCount
    }, { timeout: 30000 })
    if (initRes.code !== 200) {
      ElMessage.error(initRes.msg || '初始化上传失败')
      return
    }
    const init = initRes.data

    // 秒传：同一学生同一份文件已提交过，直接复用成果记录，不再传分片
    if (init.uploaded) {
      aiResult.value = { resultId: init.resultId, aiStatus: 'QUEUED', aiScore: null, aiComment: null }
      ElMessage.success('文件此前已提交，秒传完成')
      afterSubmit(init.resultId)
      return
    }

    const uploadId = init.uploadId
    const uploadedSet = new Set(init.uploadedChunks || [])

    // 2. 逐片上传；断点已传片跳过，损坏/失败自动重试
    for (let i = 0; i < chunkCount; i++) {
      if (uploadedSet.has(i)) continue
      const start = i * CHUNK_SIZE
      const end = Math.min(file.size, start + CHUNK_SIZE)
      const blob = file.slice(start, end)
      const md5 = await computeBlobMd5(blob)
      await uploadChunkWithRetry(uploadId, i, md5, blob)
      uploadedSet.add(i)
      uploadProgress.value = Math.round((uploadedSet.size / chunkCount) * 100)
    }

    // 3. 合并重组：后端校验分片齐全、整文件 MD5 复核后入库并触发 AI 初评
    const mergeRes = await request.post('/upload/merge', { uploadId, fileMd5 }, { timeout: 60000 })
    if (mergeRes.code !== 200) {
      ElMessage.error(mergeRes.msg || '合并失败')
      return
    }
    aiResult.value = mergeRes.data || {}
    afterSubmit(aiResult.value.resultId)
  } catch (e) {
    // 错误提示已由 request 拦截器统一处理
  } finally {
    submitting.value = false
  }
}

/** 提交成功后：埋点、清空选择、刷新记录，并按异步/同步链路处理 AI 初评 */
function afterSubmit(resultId) {
  trackEvent('submit_work_success', {
    trainingId: trainingId.value,
    resultId,
    fileName: selectedFile.value?.name
  }, {
    eventType: 'SUBMIT',
    targetId: String(resultId || trainingId.value),
    targetType: 'RESULT'
  })
  selectedFile.value = null
  uploadRef.value?.clearFiles()
  loadMyList()
  // 埋点：提交行为会进实时特征（实训热度 / 每分钟提交速率）
  track('submit', {
    page: '/submit-work',
    targetType: 'training',
    targetId: trainingId.value,
    extra: 'result:' + (resultId ?? '')
  })
  if (aiResult.value.aiStatus === 'QUEUED' && resultId) {
    ElMessage.success('提交成功，AI 初评已入队，后台处理中')
    pollAiResult(resultId)
  } else {
    ElMessage.success('提交成功，已完成 AI 初评')
  }
}

/** 异步评分进度：最多轮询 20 次（每秒一次），拿到 DONE 就回填分数 */
async function pollAiResult(resultId, attempts = 20) {
  for (let i = 0; i < attempts; i++) {
    await new Promise((r) => setTimeout(r, 1000))
    try {
      const res = await request.get(`/result/${resultId}/ai`)
      if (res.code === 200 && res.data) {
        aiResult.value = res.data
        if (res.data.aiStatus === 'DONE') {
          ElMessage.success('AI 初评完成')
          loadMyList()
          return
        }
      }
    } catch (e) {
      return
    }
  }
  ElMessage.warning('AI 初评仍在后台处理，可稍后刷新查看')
}

onMounted(async () => {
  await loadTaskOptions()
  if (trainingId.value) {
    loadTaskInfo()
    loadMyList()
  }
})
</script>

<style scoped>
.header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.submit-form {
  margin-top: 14px;
}

.task-info {
  display: flex;
  flex-direction: column;
  line-height: 1.6;
}

.task-name {
  font-weight: 600;
  color: #303133;
}

.task-deadline {
  font-size: 12px;
  color: #909399;
}

.upload-box {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.upload-tip {
  font-size: 12px;
  color: #909399;
}

.file-picked {
  font-size: 13px;
  color: #67c23a;
}

.ai-comment {
  margin-top: 10px;
}

.final-box {
  margin-top: 10px;
}

.file-link {
  max-width: 150px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  vertical-align: middle;
}

.download-link {
  margin-left: 6px;
  vertical-align: middle;
}
</style>

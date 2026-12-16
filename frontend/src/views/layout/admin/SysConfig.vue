<template>
  <el-card>
    <template #header>系统参数配置</template>
    <el-form label-width="180px" v-loading="configLoading">
      <el-form-item label="大模型运行模式">
        <el-radio-group v-model="modelMode">
          <el-radio label="cloud">云端大模型接口调用</el-radio>
          <el-radio label="local">本地私有化部署大模型</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="云端API密钥">
        <el-input v-model="apiKey" type="password" show-password
                  placeholder="填写大模型api key；已配置时显示为 sk-****abcd，不修改请保持原样"/>
        <div class="form-tip">密钥以 AES-256-GCM 密文保存，页面和接口都只返回打码值；留空并保存表示清空。</div>
      </el-form-item>
      <el-form-item label="单文件最大上传大小(MB)">
        <el-input-number v-model="maxFileSize" :min="1" :max="200"/>
      </el-form-item>
      <el-form-item label="允许上传文件格式">
        <el-checkbox-group v-model="allowSuffix">
          <el-checkbox label="pdf"/>
          <el-checkbox label="doc"/>
          <el-checkbox label="docx"/>
          <el-checkbox label="jpg"/>
          <el-checkbox label="jpeg"/>
          <el-checkbox label="png"/>
        </el-checkbox-group>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="saving" v-has-perm="'config:update'" @click="saveConfig">保存系统配置</el-button>
      </el-form-item>
    </el-form>

    <el-divider content-position="left">今日行为概览</el-divider>
    <el-row :gutter="16" class="stat-row" v-loading="overviewLoading">
      <el-col :span="8">
        <el-statistic title="今日访问人数" :value="overview.todayVisitorCount" />
      </el-col>
      <el-col :span="8">
        <el-statistic title="今日提交次数" :value="overview.todaySubmitCount" />
      </el-col>
      <el-col :span="8">
        <el-statistic title="失败接口数量" :value="overview.failedApiCount" />
      </el-col>
    </el-row>

    <el-divider content-position="left">学生提交次数</el-divider>
    <el-table :data="studentSubmits" border v-loading="submitLoading" max-height="320" empty-text="暂无提交记录">
      <el-table-column prop="username" label="账号" min-width="120" />
      <el-table-column prop="realName" label="姓名" min-width="120">
        <template #default="{ row }">{{ row.realName || '-' }}</template>
      </el-table-column>
      <el-table-column prop="className" label="班级" min-width="160">
        <template #default="{ row }">{{ row.className || '-' }}</template>
      </el-table-column>
      <el-table-column prop="submitCount" label="提交次数" width="100" />
      <el-table-column label="最近提交时间" width="180">
        <template #default="{ row }">{{ formatTime(row.lastSubmitTime) }}</template>
      </el-table-column>
    </el-table>

    <el-divider content-position="left">今日失败接口</el-divider>
    <el-table :data="failedApis" border v-loading="failedLoading" max-height="280" empty-text="暂无失败接口">
      <el-table-column prop="apiUrl" label="接口地址" min-width="260" show-overflow-tooltip />
      <el-table-column prop="method" label="方法" width="90" />
      <el-table-column prop="failCount" label="失败次数" width="100" />
      <el-table-column prop="sampleStatus" label="状态码" width="100">
        <template #default="{ row }">{{ row.sampleStatus || '-' }}</template>
      </el-table-column>
      <el-table-column label="最近失败时间" width="180">
        <template #default="{ row }">{{ formatTime(row.lastFailTime) }}</template>
      </el-table-column>
    </el-table>

    <el-divider>系统操作日志查询</el-divider>
    <div class="log-tools">
      <el-button size="small" @click="loadLogs">刷新</el-button>
      <span class="tip">展示最近 100 条操作记录</span>
    </div>
    <el-table :data="logList" border v-loading="logLoading" max-height="420">
      <el-table-column prop="operUser" label="操作人" width="140"/>
      <el-table-column label="操作时间" width="180">
        <template #default="{ row }">{{ formatTime(row.operTime) }}</template>
      </el-table-column>
      <el-table-column prop="content" label="操作内容"/>
    </el-table>
  </el-card>
</template>
<script setup>
import { onMounted, ref } from 'vue'
import request from '@/utils/request'
import { encryptPayload } from '@/utils/secure'
import { getAdminOverview, getAdminStudentSubmits, getAdminFailedApis } from '@/utils/statsApi'
import { ElMessage } from 'element-plus'

const modelMode = ref('cloud')
const apiKey = ref('')
const maxFileSize = ref(10)
const allowSuffix = ref(['pdf', 'doc', 'docx', 'jpg', 'png'])

const configLoading = ref(false)
const saving = ref(false)

const logList = ref([])
const logLoading = ref(false)

const overview = ref({
  todayVisitorCount: 0,
  todaySubmitCount: 0,
  failedApiCount: 0
})
const overviewLoading = ref(false)
const studentSubmits = ref([])
const submitLoading = ref(false)
const failedApis = ref([])
const failedLoading = ref(false)

async function loadConfig() {
  configLoading.value = true
  try {
    const res = await request.get('/system/config')
    if (res.code === 200 && res.data) {
      const data = res.data
      modelMode.value = data.modelMode || 'cloud'
      apiKey.value = data.apiKey || ''
      maxFileSize.value = Number(data.maxFileSize) || 10
      allowSuffix.value = String(data.allowSuffix || '')
          .split(',')
          .map(item => item.trim())
          .filter(Boolean)
    }
  } catch (e) {
    // 读取失败时保留默认值，不阻塞页面
  } finally {
    configLoading.value = false
  }
}

async function saveConfig() {
  if (!allowSuffix.value.length) {
    ElMessage.warning('请至少选择一种允许上传的文件格式')
    return
  }
  saving.value = true
  try {
    // 安全验收点④：先把明文 DTO 加密成 {"data":"密文"} 信封再提交。
    // 后端 @DecryptParams + RequestBodyAdvice 先解密、再由 @Valid 校验参数。
    const envelope = await encryptPayload({
      modelMode: modelMode.value,
      apiKey: apiKey.value,
      maxFileSize: maxFileSize.value,
      allowSuffix: allowSuffix.value.join(',')
    })
    const res = await request.post('/system/config', envelope)
    if (res.code === 200) {
      ElMessage.success('系统配置已保存')
    } else {
      ElMessage.error(res.msg || '保存失败')
    }
  } catch (e) {
    // 错误提示已由 request 拦截器统一处理
  } finally {
    saving.value = false
  }
}

async function loadLogs() {
  logLoading.value = true
  try {
    const res = await request.get('/system/logs', { params: { limit: 100 } })
    if (res.code === 200) logList.value = res.data || []
  } catch (e) {
    logList.value = []
  } finally {
    logLoading.value = false
  }
}

async function loadOverview() {
  overviewLoading.value = true
  try {
    const res = await getAdminOverview()
    if (res.code === 200 && res.data) {
      overview.value = {
        todayVisitorCount: res.data.todayVisitorCount ?? 0,
        todaySubmitCount: res.data.todaySubmitCount ?? 0,
        failedApiCount: res.data.failedApiCount ?? 0
      }
    }
  } catch (e) {
    // 统计失败不影响配置页
  } finally {
    overviewLoading.value = false
  }
}

async function loadStudentSubmits() {
  submitLoading.value = true
  try {
    const res = await getAdminStudentSubmits()
    if (res.code === 200) studentSubmits.value = res.data || []
  } catch (e) {
    studentSubmits.value = []
  } finally {
    submitLoading.value = false
  }
}

async function loadFailedApis() {
  failedLoading.value = true
  try {
    const res = await getAdminFailedApis()
    if (res.code === 200) failedApis.value = res.data || []
  } catch (e) {
    failedApis.value = []
  } finally {
    failedLoading.value = false
  }
}

function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 19)
}

onMounted(() => {
  loadConfig()
  loadLogs()
  loadOverview()
  loadStudentSubmits()
  loadFailedApis()
})
</script>
<style scoped>
.log-tools {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.log-tools .tip {
  color: #909399;
  font-size: 12px;
}

.stat-row {
  margin-bottom: 10px;
}

.form-tip {
  color: #909399;
  font-size: 12px;
  line-height: 18px;
  margin-top: 2px;
}
</style>

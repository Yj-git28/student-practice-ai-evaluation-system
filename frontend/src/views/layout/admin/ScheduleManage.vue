<template>
  <el-card>
    <template #header>
      <div class="header-bar">
        <span>定时任务管理</span>
        <el-button size="small" @click="loadTasks">刷新</el-button>
      </div>
    </template>

    <el-table :data="taskList" border v-loading="taskLoading">
      <el-table-column prop="taskName" label="任务名称" width="170"/>
      <el-table-column prop="taskCode" label="任务编码" width="150"/>
      <el-table-column label="触发方式" width="100">
        <template #default="{ row }">{{ row.triggerType === 2 ? 'cron' : '固定间隔' }}</template>
      </el-table-column>
      <el-table-column label="间隔(分钟)" width="100">
        <template #default="{ row }">{{ row.triggerType === 2 ? '-' : row.intervalMinutes }}</template>
      </el-table-column>
      <el-table-column prop="cronExpr" label="cron 表达式" width="150">
        <template #default="{ row }">{{ row.cronExpr || '-' }}</template>
      </el-table-column>
      <el-table-column label="开关" width="80">
        <template #default="{ row }">
          <el-tag :type="row.enabled === 1 ? 'success' : 'info'">
            {{ row.enabled === 1 ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="maxRetry" label="最大重试" width="80"/>
      <el-table-column label="上次执行" width="170">
        <template #default="{ row }">{{ formatTime(row.lastRunAt) }}</template>
      </el-table-column>
      <el-table-column label="下次执行" width="170">
        <template #default="{ row }">{{ formatTime(row.nextRunAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button size="small" v-has-perm="'schedule:edit'" @click="openEdit(row)">配置</el-button>
          <el-button size="small" type="primary" v-has-perm="'schedule:edit'" @click="runOnce(row)">立即执行</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-divider>执行日志</el-divider>
    <div class="log-tools">
      <el-select v-model="logTaskCode" placeholder="全部任务" clearable style="width: 200px" @change="loadLogs">
        <el-option v-for="t in taskList" :key="t.taskCode" :label="t.taskName" :value="t.taskCode"/>
      </el-select>
      <el-button size="small" @click="loadLogs">刷新日志</el-button>
    </div>
    <el-table :data="logList" border v-loading="logLoading" max-height="360">
      <el-table-column prop="taskCode" label="任务编码" width="150"/>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="statusType(row.status)">{{ statusText(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="retryCount" label="重试次数" width="90"/>
      <el-table-column prop="affectedCount" label="影响条数" width="90"/>
      <el-table-column label="开始时间" width="170">
        <template #default="{ row }">{{ formatTime(row.startTime) }}</template>
      </el-table-column>
      <el-table-column label="结束时间" width="170">
        <template #default="{ row }">{{ formatTime(row.endTime) }}</template>
      </el-table-column>
      <el-table-column prop="message" label="摘要/报错" min-width="260"/>
    </el-table>

    <!-- 配置弹窗 -->
    <el-dialog v-model="editVisible" title="任务配置" width="440px">
      <el-form label-width="110px">
        <el-form-item label="任务名称">{{ editForm.taskName }}</el-form-item>
        <el-form-item label="间隔(分钟)">
          <el-input-number v-model="editForm.intervalMinutes" :min="1" :max="10080"/>
        </el-form-item>
        <el-form-item label="最大重试">
          <el-input-number v-model="editForm.maxRetry" :min="0" :max="10"/>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="editForm.enabled" :active-value="1" :inactive-value="0"/>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="editForm.remark" type="textarea" :rows="2"/>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import request from '@/utils/request'
import { ElMessage, ElMessageBox } from 'element-plus'

const taskList = ref([])
const taskLoading = ref(false)
const logList = ref([])
const logLoading = ref(false)
const logTaskCode = ref('')

const editVisible = ref(false)
const saving = ref(false)
const editForm = ref({
  taskCode: '',
  taskName: '',
  intervalMinutes: 5,
  maxRetry: 3,
  enabled: 1,
  remark: ''
})

async function loadTasks() {
  taskLoading.value = true
  try {
    const res = await request.get('/schedule/tasks')
    if (res.code === 200) taskList.value = res.data || []
  } catch (e) {
    taskList.value = []
  } finally {
    taskLoading.value = false
  }
}

async function loadLogs() {
  logLoading.value = true
  try {
    const res = await request.get('/schedule/logs', { params: { taskCode: logTaskCode.value || '', limit: 100 } })
    if (res.code === 200) logList.value = res.data || []
  } catch (e) {
    logList.value = []
  } finally {
    logLoading.value = false
  }
}

function openEdit(row) {
  editForm.value = {
    taskCode: row.taskCode,
    taskName: row.taskName,
    intervalMinutes: Number(row.intervalMinutes) || 5,
    maxRetry: Number(row.maxRetry) || 3,
    enabled: row.enabled === 1 ? 1 : 0,
    remark: row.remark || ''
  }
  editVisible.value = true
}

async function saveEdit() {
  saving.value = true
  try {
    const res = await request.put(`/schedule/tasks/${editForm.value.taskCode}`, {
      triggerType: 1,
      intervalMinutes: editForm.value.intervalMinutes,
      cronExpr: null,
      enabled: editForm.value.enabled,
      maxRetry: editForm.value.maxRetry,
      remark: editForm.value.remark
    })
    if (res.code === 200) {
      ElMessage.success('配置已保存')
      editVisible.value = false
      loadTasks()
    } else {
      ElMessage.error(res.msg || '保存失败')
    }
  } catch (e) {
    // 拦截器已统一提示
  } finally {
    saving.value = false
  }
}

async function runOnce(row) {
  try {
    await ElMessageBox.confirm(`确定立即执行任务「${row.taskName}」吗？`, '手动触发', { type: 'warning' })
  } catch (e) {
    return
  }
  try {
    const res = await request.post(`/schedule/tasks/${row.taskCode}/run`)
    if (res.code === 200) {
      ElMessage.success('已触发执行')
      setTimeout(loadLogs, 800)
    } else {
      ElMessage.error(res.msg || '触发失败')
    }
  } catch (e) {
    // 拦截器已统一提示
  }
}

function statusText(status) {
  return { RUNNING: '执行中', SUCCESS: '成功', FAIL: '失败', DEAD: '重试耗尽' }[status] || status
}

function statusType(status) {
  return { RUNNING: 'warning', SUCCESS: 'success', FAIL: 'danger', DEAD: 'info' }[status] || 'info'
}

function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 19)
}

onMounted(() => {
  loadTasks()
  loadLogs()
})
</script>

<style scoped>
.header-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.log-tools {
  display: flex;
  gap: 10px;
  margin-bottom: 10px;
  align-items: center;
}
</style>

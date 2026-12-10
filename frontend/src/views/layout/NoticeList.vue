<template>
  <el-card>
    <template #header>
      <div class="header-bar">
        <span>消息通知</span>
        <el-button size="small" @click="load">刷新</el-button>
      </div>
    </template>

    <el-table :data="noticeList" border v-loading="loading">
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.readFlag === 1 ? 'info' : 'danger'">
            {{ row.readFlag === 1 ? '已读' : '未读' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="130">
        <template #default="{ row }">{{ typeText(row.noticeType) }}</template>
      </el-table-column>
      <el-table-column prop="title" label="标题" width="180"/>
      <el-table-column prop="content" label="内容" min-width="300"/>
      <el-table-column label="时间" width="170">
        <template #default="{ row }">{{ formatTime(row.createTime) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-button v-if="row.readFlag === 0" size="small" @click="read(row)">标记已读</el-button>
          <span v-else>-</span>
        </template>
      </el-table-column>
    </el-table>
  </el-card>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import request from '@/utils/request'
import { ElMessage } from 'element-plus'

const noticeList = ref([])
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    const res = await request.get('/notices')
    if (res.code === 200) noticeList.value = res.data || []
  } catch (e) {
    noticeList.value = []
  } finally {
    loading.value = false
  }
}

async function read(row) {
  try {
    const res = await request.post(`/notices/${row.noticeId}/read`)
    if (res.code === 200) {
      row.readFlag = 1
      ElMessage.success('已标记已读')
    }
  } catch (e) {
    // 拦截器已统一提示
  }
}

function typeText(type) {
  return {
    DEADLINE_REMIND: '截止提醒',
    OVERDUE_STUDENT: '超时未提交',
    OVERDUE_TEACHER: '未提交汇总'
  }[type] || type
}

function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 19)
}

onMounted(load)
</script>

<style scoped>
.header-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
</style>

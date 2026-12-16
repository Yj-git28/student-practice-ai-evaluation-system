<template>
  <el-container style="height:100vh">
    <el-aside width="220px" style="background:#304156">
      <div style="height:60px;line-height:60px;color:#fff;text-align:center;font-size:16px">
        AI实训评价系统
      </div>
      <el-menu
        :default-active="$route.path"
        background-color="#304156"
        text-color="#bfcbd9"
        active-text-color="#409EFF"
        router
      >
        <template v-for="m in menuList" :key="m.permissionId">
          <el-sub-menu v-if="m.children && m.children.length" :index="m.permPath || ('sub-' + m.permissionId)">
            <template #title>{{ m.permName }}</template>
            <template v-for="c in m.children" :key="c.permissionId">
              <el-menu-item v-if="c.permPath" :index="c.permPath">{{ c.permName }}</el-menu-item>
            </template>
          </el-sub-menu>
          <el-menu-item v-else :index="m.permPath">
            <span>{{ m.permName }}</span>
          </el-menu-item>
        </template>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="top-header">
        <!-- 全局搜索：常驻顶部栏左侧 -->
        <GlobalSearch />
        <div class="header-right">
          <!-- 数据大屏：在当前页右侧区域打开，不再新开窗口 -->
          <el-button size="small" type="primary" plain style="margin-right:16px" @click="openScreen">
            数据大屏
          </el-button>
          <span>欢迎：{{ userStore.realName }} 【{{ userStore.roleName }}】（{{ userStore.email || '未绑定邮箱' }}）</span>
          <el-tooltip content="设置" placement="bottom">
            <el-icon class="setting-icon" :size="20" @click="settingsVisible = true"><Setting/></el-icon>
          </el-tooltip>
        </div>
      </el-header>
      <el-main style="background:#f2f3f5;overflow:auto;position:relative">
        <router-view></router-view>
      </el-main>
    </el-container>
    <SettingsDrawer v-model="settingsVisible" @logout="handleLogout"/>
  </el-container>
</template>

<script setup>
import { ref, computed } from 'vue'
import { Setting } from '@element-plus/icons-vue'
import SettingsDrawer from '@/components/SettingsDrawer.vue'
import GlobalSearch from '@/components/GlobalSearch.vue'
import { useUserStore } from '@/stores/useUserStore'
import { usePermissionStore } from '@/stores/usePermissionStore'
import { useRouter } from 'vue-router'
import { resetDynamicRoutes } from '@/router'
import { ElMessage } from 'element-plus'
import { track } from '@/utils/tracker'

const userStore = useUserStore()
const permStore = usePermissionStore()
const router = useRouter()
const settingsVisible = ref(false)

// 全局搜索已移到顶部栏，侧边栏不再显示该菜单（数据库记录与路由保留，功能不受影响）
const filterGlobalSearch = nodes => (nodes || [])
  .filter(n => n.permPath !== '/global-search')
  .map(n => ({
    ...n,
    children: n.children && n.children.length ? filterGlobalSearch(n.children) : undefined
  }))
const menuList = computed(() => filterGlobalSearch(permStore.menus))

// 大屏在当前页面右侧区域打开（/screen 是 LayoutRoot 的子路由），不新开窗口
const openScreen = () => {
  track('click', { page: '/layout', extra: 'open-screen' })
  if (router.currentRoute.value.path !== '/screen') router.push('/screen')
}

const handleLogout = async () => {
  // 先吊销服务端 token，再清本地状态和动态路由
  const revoked = await userStore.logoutAndRevoke()
  permStore.reset()
  resetDynamicRoutes()
  if (revoked) {
    ElMessage.success('已退出')
  } else {
    ElMessage.warning('服务端注销失败，已在本地退出')
  }
  router.replace('/login')
}
</script>

<style scoped>
.top-header {
  background: #fff;
  border-bottom: 1px solid #eee;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 0 20px;
}
.header-right {
  display: flex;
  align-items: center;
  gap: 14px;
  flex: 0 0 auto;
}
.setting-icon {
  cursor: pointer;
  color: #606266;
  transition: color .2s;
}
.setting-icon:hover {
  color: #409eff;
  transform: rotate(30deg);
}
</style>

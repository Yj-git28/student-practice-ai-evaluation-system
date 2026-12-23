import axios from 'axios'
import { ElMessage } from 'element-plus'
import router, { resetDynamicRoutes } from '@/router'
import { useUserStore } from '@/stores/useUserStore'
import { usePermissionStore } from '@/stores/usePermissionStore'
import { trackApi } from '@/utils/behavior'
import { getToken } from '@/utils/token'

const service = axios.create({ baseURL: '/api', timeout: 30000 })
let lastPayloadTooLargeAt = 0

service.interceptors.request.use(config => {
  const token = getToken()
  if (token) config.headers.Authorization = `Bearer ${token}`
  config.startTime = Date.now()
  return config
})

service.interceptors.response.use(
  res => {
    const costMs = res.config?.startTime ? Date.now() - res.config.startTime : null
    const businessSuccess = res.data?.code === undefined || res.data.code === 200
    trackApi(res.config, res.status, businessSuccess, costMs)
    return res.data
  },
  err => {
    const status = err.response?.status
    const costMs = err.config?.startTime ? Date.now() - err.config.startTime : null
    trackApi(err.config, status, false, costMs)
    if (status === 401) {
      // 主动注销、埋点上报等场景不需要再提示“登录已过期”，由调用方处理
      if (err.config?.skipAuthHandler) return Promise.reject(err)
      const hadToken = !!getToken()
      const onLoginPage = router.currentRoute?.value?.path === '/login'
      const userStore = useUserStore()
      const permStore = usePermissionStore()
      userStore.logout()
      permStore.reset()
      resetDynamicRoutes()
      // 只在真正从登录态掉线时提示一次，避免多个并发 401 或登录页重复弹窗
      if (hadToken && !onLoginPage) {
        ElMessage.error('登录已过期，请重新登录')
        router.replace('/login')
      }
    } else if (status === 403) {
      ElMessage.error(err.response?.data?.msg || '没有操作权限')
    } else if (status === 413) {
      // nginx / 后端请求体超限：给出明确原因，避免只提示笼统的“接口请求失败”
      // 分片上传失败重试时可能连续触发 413，做短暂节流避免重复弹窗
      const now = Date.now()
      if (now - lastPayloadTooLargeAt > 1500) {
        lastPayloadTooLargeAt = now
        ElMessage.error('文件过大，服务器拒绝接收（单次上传请求超过 26MB 上限），请压缩文件或分批处理后重试')
      }
    } else if (status === 500) {
      // 服务端错误：展示后端返回的具体 msg，而不是笼统当成登录过期
      ElMessage.error(err.response?.data?.msg || '服务器开小差了，请稍后重试')
    } else {
      ElMessage.error(err.response?.data?.msg || '接口请求失败，请稍后重试')
    }
    return Promise.reject(err)
  }
)

export default service

import request from '@/utils/request'
import { ElMessage } from 'element-plus'

/**
 * 下载实训成果文件。
 * 后端 /api/result/{id}/file 需要携带 Bearer token，无法用 window.open 直链打开，
 * 因此用 axios 以 blob 方式接收，再在浏览器侧触发保存。
 */
export async function downloadResultFile(resultId, fileName) {
  const res = await request.get(`/result/${resultId}/file`, { responseType: 'blob', rawResponse: true })
  const contentType = String(res.headers?.['content-type'] || '')
  // 无权限 / 记录不存在时后端返回 JSON，而不是文件流
  if (contentType.includes('application/json')) {
    const body = JSON.parse(await res.data.text())
    ElMessage.error(body.msg || '下载失败')
    return
  }
  const url = URL.createObjectURL(res.data)
  const a = document.createElement('a')
  a.href = url
  a.download = fileName || '成果文件'
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}

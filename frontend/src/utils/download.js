import { ElMessage } from 'element-plus'
import request from '@/utils/request'

/**
 * 读取成果文件内容。
 * 后端 /api/result/{id}/file 需要携带 Bearer token，无法用 window.open 直链打开，
 * 因此统一用 axios 以 blob 方式接收。
 * 注意：request 拦截器已解包响应体，拿到的直接是 Blob；业务异常时后端返回
 * 200 + JSON（R.fail），此时 Blob 的 type 是 application/json，需要单独解析提示。
 */
async function fetchResultFileBlob(resultId) {
  const blob = await request.get(`/result/${resultId}/file`, { responseType: 'blob' })
  if (blob instanceof Blob && String(blob.type || '').includes('application/json')) {
    try {
      const body = JSON.parse(await blob.text())
      ElMessage.error(body.msg || '获取文件失败')
    } catch {
      ElMessage.error('获取文件失败')
    }
    return null
  }
  return blob
}

function saveBlob(blob, fileName) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = fileName || '成果文件'
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 60_000)
}

/** 下载实训成果文件 */
export async function downloadResultFile(resultId, fileName) {
  if (!resultId) {
    ElMessage.warning('该记录没有可下载的文件')
    return
  }
  const blob = await fetchResultFileBlob(resultId)
  if (blob) saveBlob(blob, fileName)
}

/**
 * 查看实训成果文件。
 * PDF / 图片用浏览器原生预览（新标签页打开 blob URL）；
 * doc / docx / pptx 浏览器无法渲染，提示后直接下载到本地查看。
 */
export async function previewResultFile(resultId, fileName) {
  if (!resultId) {
    ElMessage.warning('该记录没有可查看的文件')
    return
  }
  // 必须在 await 之前同步打开窗口，否则会被浏览器当作弹窗拦截
  const newWindow = window.open('', '_blank')
  const blob = await fetchResultFileBlob(resultId)
  if (!blob) {
    newWindow?.close()
    return
  }

  const name = fileName || '成果文件'
  const type = String(blob.type || '').toLowerCase()
  const previewable = type === 'application/pdf'
      || type.startsWith('image/')
      || /\.(pdf|png|jpe?g|gif|webp|bmp)$/i.test(name)

  if (!previewable) {
    newWindow?.close()
    ElMessage.info('浏览器不支持在线预览该格式，已开始下载，请在本地打开查看')
    saveBlob(blob, name)
    return
  }

  const url = URL.createObjectURL(blob)
  if (newWindow) {
    try {
      newWindow.document.title = name
    } catch {
      // 某些浏览器不允许改写 about:blank，忽略即可
    }
    newWindow.location.href = url
  } else {
    // 弹窗被拦截时退回当前窗口打开
    window.open(url, '_blank')
  }
  // 页面加载完成后释放 blob URL 不影响显示，延后回收避免过早失效
  setTimeout(() => URL.revokeObjectURL(url), 120_000)
}

import request from './request'

/**
 * 把明文对象加密成后端 @DecryptParams 接口要求的信封：{"data":"AES-256-GCM 密文"}。
 *
 * 加密在服务端完成（POST /api/secure/encrypt），浏览器不持有密钥：
 *   - 该接口只加密、不解密，不构成解密预言机；
 *   - 前端明文经 HTTPS 送到加密接口，返回密文后再提交给业务接口；
 *   - 业务接口侧 RequestBodyAdvice 解密还原 JSON，随后照常执行 @Valid 校验。
 *
 * 用法：
 *   const envelope = await encryptPayload({ apiKey: 'sk-xxx', ... })
 *   await request.post('/system/config', envelope)
 */
export async function encryptPayload(payload) {
  const res = await request.post('/secure/encrypt', payload)
  if (res?.code !== 200 || !res?.data?.data) {
    throw new Error(res?.msg || '请求体加密失败')
  }
  return { data: res.data.data }
}

export default { encryptPayload }

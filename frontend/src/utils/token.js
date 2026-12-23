/**
 * 登录态存储：只保存在当前浏览器标签页会话（sessionStorage），不写入 localStorage。
 * 这样关闭标签页、或从 Docker 端口新开窗口进入时，不会自动带入上一次遗留的登录账号，
 * 而是直接跳转登录页，避免演示/共享环境下泄露上一名用户的身份信息。
 */
const TOKEN_KEY = 'token'

export function getToken() {
  return sessionStorage.getItem(TOKEN_KEY) || ''
}

export function setToken(token) {
  if (token) sessionStorage.setItem(TOKEN_KEY, token)
  else sessionStorage.removeItem(TOKEN_KEY)
}

export function clearToken() {
  sessionStorage.removeItem(TOKEN_KEY)
}

// 清理历史版本遗留在 localStorage 的 token，防止旧登录态继续生效
export function clearLegacyToken() {
  try {
    localStorage.removeItem(TOKEN_KEY)
  } catch (e) {
    // 忽略隐私模式等特殊场景下的存储异常
  }
}

clearLegacyToken()

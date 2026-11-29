import { useUserStore } from '@/stores/useUserStore'

/** 恢复为可用状态 */
function restore(el) {
  el.removeAttribute('disabled')
  el.disabled = false
  el.classList.remove('is-disabled')
  el.style.pointerEvents = ''
  el.style.opacity = ''
  el.title = ''
}

function apply(el, binding) {
  const perms = useUserStore().permissions || []
  const need = Array.isArray(binding.value) ? binding.value : [binding.value]

  // 修饰符 all：全部权限都要满足；默认：满足其一即可
  const pass = binding.modifiers.all
    ? need.every(p => perms.includes(p))
    : need.some(p => perms.includes(p))

  if (pass) {
    restore(el)
    return
  }

  // 需要直接从 DOM 移除时，使用 v-has-perm.hidden
  if (binding.modifiers.hidden) {
    if (el.parentNode) el.parentNode.removeChild(el)
    return
  }

  // 默认：无权限置灰、禁用、不可点击（保留在页面上可见，便于看到有哪些操作）
  el.setAttribute('disabled', 'disabled')
  el.disabled = true
  el.classList.add('is-disabled')
  el.style.pointerEvents = 'none'
  el.style.opacity = '0.5'
  el.title = '无操作权限'
}

export default {
  mounted(el, binding) {
    apply(el, binding)
  },
  updated(el, binding) {
    // 权限异步刷新（如重新登录、角色变更）后重新判定显隐/置灰
    apply(el, binding)
  }
}

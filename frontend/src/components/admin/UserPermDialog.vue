<template>
  <el-dialog
    :model-value="visible"
    :title="`分配权限 - ${user?.realName || ''}（${user?.username || ''}）`"
    width="720px"
    @update:model-value="emit('update:visible', $event)"
    @closed="onClosed"
  >
    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="perm-tip"
      title="角色继承的权限（灰色勾选）由角色授权决定，不可在此取消；勾选按钮会自动带上其父菜单，取消按钮后无其他勾选子项的父菜单会一并取消；最终权限 = 角色权限 ∪ 个人附加权限。"
    />

    <div class="perm-meta" v-if="detail">
      <span>当前角色：<b>{{ detail.roleNames || '未分配角色' }}</b></span>
      <span>个人附加权限：<b>{{ personalPermIds.length }}</b> 项</span>
    </div>

    <div class="perm-tree-box" v-loading="loading">
      <div class="tree-toolbar">
        <span class="tree-title">权限项</span>
        <div>
          <el-button size="small" @click="checkAll">全选</el-button>
          <el-button size="small" @click="clearCheck">清空附加</el-button>
          <el-button size="small" type="primary" :loading="saving" @click="save">保存</el-button>
        </div>
      </div>
      <el-tree
        ref="treeRef"
        :data="permTree"
        show-checkbox
        check-strictly
        node-key="permissionId"
        :props="{ label: 'permName', children: 'children', disabled: 'inherit' }"
        default-expand-all
        class="perm-tree"
        @check="onCheck"
      >
        <template #default="{ data }">
          <span class="tree-node">
            <span :class="{ 'is-inherit': inheritSet.has(data.permissionId) }">{{ data.permName }}</span>
            <el-tag size="small" :type="typeTag(data.permType)" class="type-tag">
              {{ typeLabel(data.permType) }}
            </el-tag>
            <span v-if="inheritSet.has(data.permissionId)" class="inherit-tag">角色继承</span>
            <span class="perm-code">{{ data.permCode }}</span>
          </span>
        </template>
      </el-tree>
    </div>

    <template #footer>
      <el-button @click="emit('update:visible', false)">关闭</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存授权</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { ref, watch } from 'vue'
import request from '@/utils/request'
import { ElMessage } from 'element-plus'

const props = defineProps({
  visible: { type: Boolean, default: false },
  user: { type: Object, default: () => ({}) }
})
const emit = defineEmits(['update:visible', 'saved'])

const TYPE_OPTIONS = [
  { label: '菜单', value: 1 },
  { label: '按钮', value: 2 },
  { label: '接口', value: 3 }
]
const typeLabel = t => TYPE_OPTIONS.find(o => o.value === t)?.label || '-'
const typeTag = t => t === 1 ? '' : t === 2 ? 'warning' : 'info'

const treeRef = ref(null)
const permTree = ref([])
const detail = ref(null)
const loading = ref(false)
const saving = ref(false)

/** 角色继承权限 ID 集合（只读，不可取消） */
const inheritSet = ref(new Set())
/** 个人附加权限 ID 集合（可编辑） */
const personalPermIds = ref([])
/** 节点 ID → 父节点（原始树数据），用于向上级联 */
const parentMap = new Map()

watch(() => props.visible, async val => {
  if (val && props.user?.userId) {
    await loadAll()
  }
})

async function loadAll() {
  loading.value = true
  try {
    const [treeRes, detailRes] = await Promise.all([
      request.get('/system/permission/tree'),
      request.get(`/system/permission/users/${props.user.userId}`)
    ])
    if (treeRes.code === 200) permTree.value = treeRes.data || []
    if (detailRes.code === 200) {
      detail.value = detailRes.data || {}
      const roleIds = detail.value.rolePermIds || []
      personalPermIds.value = detail.value.personalPermIds || []
      inheritSet.value = new Set(roleIds)
      markInherit(permTree.value)
      buildParentMap(permTree.value, null)
      setTimeout(() => {
        treeRef.value?.setCheckedKeys([...inheritSet.value, ...personalPermIds.value])
      }, 0)
    }
  } catch (e) {
    ElMessage.error('权限数据加载失败')
  } finally {
    loading.value = false
  }
}

function markInherit(nodes) {
  nodes.forEach(n => {
    n.inherit = inheritSet.value.has(n.permissionId)
    if (n.children?.length) markInherit(n.children)
  })
}

function buildParentMap(nodes, parent) {
  nodes.forEach(n => {
    parentMap.set(n.permissionId, parent)
    if (n.children?.length) buildParentMap(n.children, n)
  })
}

/** 勾选/取消时向上级联：勾选子项自动带上非继承父菜单；取消子项后清理无勾选后代的父菜单 */
function onCheck(data) {
  const key = data.permissionId
  if (inheritSet.value.has(key)) return
  const node = treeRef.value?.getNode(key)
  if (!node) return
  const checked = !!node.checked
  let parent = parentMap.get(key)
  while (parent) {
    const pid = parent.permissionId
    const pNode = treeRef.value.getNode(pid)
    if (!pNode) break
    if (checked) {
      if (!inheritSet.value.has(pid)) pNode.setChecked(true, false)
    } else {
      if (inheritSet.value.has(pid)) break
      if (!hasCheckedDescendant(pNode)) pNode.setChecked(false, false)
      else break
    }
    parent = parentMap.get(pid)
  }
}

function hasCheckedDescendant(node) {
  return (node.childNodes || []).some(c => c.checked || hasCheckedDescendant(c))
}

function flatten(nodes) {
  const out = []
  const walk = list => list.forEach(n => {
    out.push(n)
    if (n.children?.length) walk(n.children)
  })
  walk(nodes)
  return out
}

function checkAll() {
  const all = flatten(permTree.value)
    .filter(n => !inheritSet.value.has(n.permissionId))
    .map(n => n.permissionId)
  treeRef.value?.setCheckedKeys([...inheritSet.value, ...all])
}

function clearCheck() {
  treeRef.value?.setCheckedKeys([...inheritSet.value])
}

async function save() {
  if (!props.user?.userId) return
  // check-strictly 下父子独立勾选：个人附加权限 = 实际勾选且不属于角色继承的部分；
  // 不再把半选父节点回写进个人表，避免“继承子项仍勾选 → 父节点被锁住取消不掉”
  const checked = treeRef.value?.getCheckedKeys() || []
  const personal = checked.filter(id => !inheritSet.value.has(id))
  saving.value = true
  try {
    const res = await request.put(`/system/permission/users/${props.user.userId}`, {
      permissionIds: personal
    })
    if (res.code === 200) {
      ElMessage.success('个人权限已保存')
      personalPermIds.value = personal
      emit('saved')
      emit('update:visible', false)
    } else {
      ElMessage.error(res.msg || '保存失败')
    }
  } catch (e) {
    ElMessage.error('保存失败')
  } finally {
    saving.value = false
  }
}

function onClosed() {
  detail.value = null
  permTree.value = []
  inheritSet.value = new Set()
  personalPermIds.value = []
  parentMap.clear()
}
</script>

<style scoped>
.perm-tip {
  margin-bottom: 12px;
}

.perm-meta {
  display: flex;
  gap: 24px;
  margin-bottom: 10px;
  color: #606266;
  font-size: 13px;
}

.perm-tree-box {
  border: 1px solid #ebeef5;
  border-radius: 4px;
  padding: 12px;
}

.tree-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 10px;
}

.tree-title {
  font-weight: 600;
}

.perm-tree {
  max-height: 420px;
  overflow: auto;
}

.tree-node {
  display: flex;
  align-items: center;
  gap: 8px;
}

.is-inherit {
  color: #909399;
}

.type-tag {
  flex-shrink: 0;
}

.inherit-tag {
  color: #c0c4cc;
  font-size: 12px;
}

.perm-code {
  color: #909399;
  font-size: 12px;
}
</style>

<template>
  <div ref="host" class="scaler">
    <!-- 用 visibility 而不是 v-show：display:none 会让子元素宽高为 0，
         ECharts / ResizeObserver 在挂载瞬间拿不到尺寸，图表就初始化成 0×0 -->
    <div class="stage" :class="{ 'is-hidden': !ready }" :style="stageStyle">
      <slot />
    </div>
  </div>
</template>

<script setup>
/**
 * 大屏适配容器。
 *
 * 解决"投屏适配错乱"：不靠媒体查询猜分辨率，而是固定一张 1920×1080 的设计稿，
 * 用 transform: scale(min(w/1920, h/1080)) 等比缩放 + 居中。
 * 好处：任何分辨率（笔记本 1366、投影 1024、4K 电视）都不会拉伸变形、不会出现横向滚动条，
 * 元素相对位置永远一致——这是大屏最稳的做法。
 *
 * 用 ResizeObserver 而不是只监听 window.resize：
 * 分屏、任务栏变化、浏览器缩放都会触发尺寸变化，但不一定触发 window.resize。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'

const props = defineProps({
  width: { type: Number, default: 1920 },
  height: { type: Number, default: 1080 }
})

const host = ref(null)
const scale = ref(1)
const ready = ref(false)

let raf = 0
let ro = null

const stageStyle = computed(() => ({
  width: `${props.width}px`,
  height: `${props.height}px`,
  transform: `translate(-50%, -50%) scale(${scale.value})`
}))

function recalc() {
  const w = window.innerWidth
  const h = window.innerHeight
  // 留 0 边距：投影仪上多留白反而显得没铺满
  scale.value = Math.min(w / props.width, h / props.height)
  ready.value = true
}

function onResize() {
  if (raf) return
  raf = requestAnimationFrame(() => {
    raf = 0
    recalc()
  })
}

onMounted(() => {
  recalc()
  window.addEventListener('resize', onResize)
  window.addEventListener('orientationchange', onResize)
  if (host.value && 'ResizeObserver' in window) {
    ro = new ResizeObserver(onResize)
    ro.observe(host.value)
  }
})

onBeforeUnmount(() => {
  if (raf) cancelAnimationFrame(raf)
  window.removeEventListener('resize', onResize)
  window.removeEventListener('orientationchange', onResize)
  if (ro) {
    ro.disconnect()
    ro = null
  }
})
</script>

<style scoped>
.scaler {
  position: fixed;
  inset: 0;
  overflow: hidden;
  background: radial-gradient(circle at 50% 0%, #0d2a4d 0%, #050b18 60%, #03060d 100%);
}

.stage {
  position: absolute;
  left: 50%;
  top: 50%;
  transform-origin: center center;
  visibility: visible;
}

.stage.is-hidden { visibility: hidden; }
</style>

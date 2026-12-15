import * as echarts from 'echarts'
import { onBeforeUnmount, onMounted } from 'vue'

/**
 * ECharts 生命周期管理（解决"内存泄漏"和"动画重播"两个坑）。
 *
 * 三个问题都在这一个文件里解决：
 *   1) 内存泄漏：组件卸载必须 chart.dispose()，否则每进一次页面就多留一个 canvas + 定时器；
 *   2) 动画重播：只有第一次 setOption 开 animation，之后所有刷新都关掉，
 *      否则每 5 秒推一次数据，柱子会疯狂重新长一遍，看起来像卡顿；
 *   3) 尺寸为 0 时初始化失败：大屏容器是 scale 缩放的固定舞台，父级可能还没显示，
 *      此时 echarts.init 会拿到 0×0 并抛 "Can't get DOM width or height"。
 *      所以不在 onMounted 里硬 init，而是等容器真正有宽高再 init，
 *      期间 setOption 的配置先存起来，init 完成后补一次。
 *
 * 还有一个坑容易被忽略：painted 依赖 requestAnimationFrame。
 * 页面在后台标签页时浏览器会把 rAF 节流到几乎不执行（实测完全不触发），
 * 此时如果初始化时容器是 0 尺寸，canvas 就永远建不出来。
 * 所以：第一次绘制不带 lazyUpdate（同步出图），rAF 不可用时降级成 setTimeout。
 *
 * 用法：
 *   const { setOption } = useEChart(elRef)
 *   setOption({ tooltip: {...}, series: [...] })
 */
export function useEChart(elRef) {
  let chart = null
  let first = true
  let raf = 0
  let timer = 0
  let ro = null
  let pending = null   // init 之前来的配置，等有尺寸了一次性补上

  function resize() {
    if (raf || timer) return
    if (typeof requestAnimationFrame === 'function' && !document.hidden) {
      raf = requestAnimationFrame(() => {
        raf = 0
        if (chart) chart.resize()
      })
    } else {
      // 后台标签页 / 无 rAF 环境：直接同步 resize，别等下一帧
      timer = setTimeout(() => {
        timer = 0
        if (chart) chart.resize()
      }, 16)
    }
  }

  /** 容器有宽高了才初始化；返回是否已就绪 */
  function ensureChart() {
    if (chart) return true
    const el = elRef.value
    if (!el || !el.clientWidth || !el.clientHeight) return false
    chart = echarts.init(el, null, { renderer: 'canvas' })
    if (import.meta.env.DEV) {
      // 开发期排查用：控制台敲 window.__charts 就能拿到所有图表实例（生产构建会被摇掉）
      ;(window.__charts || (window.__charts = [])).push(chart)
    }
    if (pending) {
      const opt = pending
      pending = null
      chart.setOption({ ...opt, animation: first }, { notMerge: true })
      first = false
    }
    return true
  }

  function onVisibility() {
    if (!document.hidden && chart) resize()
  }

  onMounted(() => {
    ensureChart()
    if ('ResizeObserver' in window) {
      ro = new ResizeObserver(() => {
        // 容器从隐藏变可见（尺寸 0 → 有值）时，这里才真正把图建起来
        if (!ensureChart()) return
        resize()
      })
      if (elRef.value) ro.observe(elRef.value)
    } else {
      window.addEventListener('resize', resize)
    }
    document.addEventListener('visibilitychange', onVisibility)
  })

  onBeforeUnmount(() => {
    if (raf) cancelAnimationFrame(raf)
    if (timer) clearTimeout(timer)
    raf = 0
    timer = 0
    document.removeEventListener('visibilitychange', onVisibility)
    if (ro) {
      ro.disconnect()
      ro = null
    } else {
      window.removeEventListener('resize', resize)
    }
    if (chart) {
      chart.dispose()   // 关键：不 dispose 一定是内存泄漏
      chart = null
    }
    pending = null
    first = false
  })

  function setOption(option) {
    if (!ensureChart()) {
      pending = option
      return
    }
    // 不带 lazyUpdate：保证这一帧就把 canvas 画出来（后台标签页里也不会白屏）
    chart.setOption({ ...option, animation: first }, { notMerge: true })
    first = false
  }

  return { setOption, resize, getChart: () => chart }
}

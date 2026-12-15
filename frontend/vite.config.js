import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'

// 后端地址：默认 8080；本机 8080 被别的程序占用时，
// 用 VITE_API_TARGET=http://localhost:8083 再启动即可，不用改这个文件。
const apiTarget = process.env.VITE_API_TARGET || 'http://localhost:8080'

// https://vitejs.dev/config/
export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': resolve(import.meta.dirname, 'src') // 配置@指向src文件夹
    }
  },
  server: {
    host: true,
    // 允许通过 Cloudflare 隧道域名访问（trycloudflare.com 子域名）
    allowedHosts: ['.trycloudflare.com'],
    proxy: {
      // 前端 /api/** 转发到后端，避开跨域
      '/api': {
        target: apiTarget,
        changeOrigin: true
      },
      // WebSocket（实训群聊 + 数据大屏）：/ws/** 升级转发到后端
      '/ws': {
        target: apiTarget,
        changeOrigin: true,
        ws: true
      }
    }
  }
})

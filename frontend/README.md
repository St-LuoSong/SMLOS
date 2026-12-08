# SMLOS 前端工程（`frontend/`）

基于 **Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router + Lucide Icons** 构建，内置严格对齐 `docs/UI-Design/` 的**日间浅色 / 夜间深色双主题 Design Tokens**（默认跟随系统偏好）。

## 本地开发与构建

```powershell
cd frontend
npm install
npm run dev      # 默认监听 http://localhost:5173，/api 代理至 http://localhost:8080
npm run build    # 执行 vue-tsc 类型检查与 Vite 生产构建
```

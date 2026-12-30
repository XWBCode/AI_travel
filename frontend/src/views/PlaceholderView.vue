<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const route = useRoute()

const meta: Record<string, { title: string; phase: string; desc: string }> = {
  plans: {
    title: '我的旅行',
    phase: 'Phase 2 / Phase 3',
    desc: '结构化旅行计划列表、计划详情、开始旅行与行程进度跟踪。当前版本仅完成 AI 对话闭环。',
  },
  community: {
    title: '旅行社区',
    phase: 'Phase 4',
    desc: '文章发布、Markdown 编辑、点赞收藏评论、用户主页与 AI 文章检索。',
  },
  settings: {
    title: '个人设置',
    phase: 'Phase 1（待补）',
    desc: '头像、昵称、简介修改，以及账号安全设置。',
  },
}

const info = computed(() => meta[String(route.params.module)] || {
  title: '功能建设中',
  phase: '-',
  desc: '该模块尚未进入开发排期。',
})
</script>

<template>
  <div class="placeholder">
    <div class="card">
      <div class="badge">待开发</div>
      <h2>{{ info.title }}</h2>
      <p>{{ info.desc }}</p>
      <div class="phase">计划阶段：{{ info.phase }}</div>
    </div>
  </div>
</template>

<style scoped>
.placeholder {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.card {
  max-width: 460px;
  padding: 36px 32px;
  background: var(--at-surface);
  border: 1px solid var(--at-border);
  border-radius: var(--at-radius);
  text-align: center;
}

.badge {
  display: inline-block;
  padding: 3px 10px;
  border-radius: 20px;
  background: #f2f4f7;
  color: var(--at-text-secondary);
  font-size: 11px;
  margin-bottom: 14px;
}

h2 {
  margin: 0 0 10px;
  font-size: 18px;
}

p {
  margin: 0 0 16px;
  font-size: 13px;
  color: var(--at-text-secondary);
  line-height: 1.7;
}

.phase {
  font-size: 12px;
  color: #a8b1bd;
}
</style>

<style scoped>
.placeholder {
  padding: 24px;
  background: var(--at-canvas);
}

.card {
  position: relative;
  max-width: 480px;
  padding: 44px 38px 38px;
  overflow: hidden;
  border: 1px solid var(--at-border-soft);
  border-radius: 24px;
  background:
    radial-gradient(circle at 100% 0, rgba(255, 214, 221, 0.55) 0, rgba(255, 214, 221, 0) 36%),
    #ffffff;
  box-shadow: var(--at-shadow);
}

.badge {
  margin-bottom: 16px;
  padding: 4px 11px;
  border-radius: 999px;
  background: var(--at-primary-light);
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 600;
}

h2 {
  margin: 0 0 10px;
  color: var(--at-text);
  font-size: 24px;
  font-weight: 700;
  letter-spacing: -0.4px;
}

p {
  margin: 0 0 18px;
  color: var(--at-text-secondary);
  font-size: 14px;
  line-height: 1.75;
}

.phase {
  color: var(--at-text-muted);
  font-size: 12px;
}
</style>

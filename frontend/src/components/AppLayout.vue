<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/store/user'
import NotificationBell from '@/components/NotificationBell.vue'
import AppIcon from '@/components/AppIcon.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const menus = [
  { key: '/chat', label: 'AI 助手', icon: 'message-circle', ready: true },
  { key: '/plans', label: '我的旅行', icon: 'map', ready: true },
  { key: '/community', label: '旅行社区', icon: 'book-open', ready: true },
  { key: '/placeholder/settings', label: '设置', icon: 'sliders', ready: false },
]

const active = computed(() => {
  if (route.path.startsWith('/chat')) return '/chat'
  // 详情页 /plans/:id 也要点亮「我的旅行」
  if (route.path.startsWith('/plans')) return '/plans'
  if (route.path.startsWith('/community')) return '/community'
  return route.path
})

const displayName = computed(() => userStore.user?.nickname || userStore.user?.username || '未登录')
const initial = computed(() => displayName.value.slice(0, 1).toUpperCase())

function go(key: string): void {
  router.push(key)
}

function logout(): void {
  userStore.logout()
  router.replace('/login')
}

/**
 * 后端健康灯。
 * 之前后端没起时，用户只能在发消息后看到一句「请求失败(500)」，
 * 完全猜不到原因。这里直接轮询 /api/health，把服务状态摆在顶栏上。
 */
const serviceOnline = ref<boolean | null>(null)
let healthTimer: number | undefined

const healthClass = computed(() => {
  if (serviceOnline.value === null) return 'unknown'
  return serviceOnline.value ? 'ok' : 'bad'
})

const healthText = computed(() => {
  if (serviceOnline.value === null) return '检测中'
  return serviceOnline.value ? '服务正常' : '服务未连接'
})

async function probeHealth(): Promise<void> {
  try {
    // 用原生 fetch：健康探测失败不应该弹全局错误提示
    const resp = await fetch('/api/health', { headers: { Accept: 'application/json' } })
    serviceOnline.value = resp.ok
  } catch {
    serviceOnline.value = false
  }
}

onMounted(() => {
  void probeHealth()
  healthTimer = window.setInterval(probeHealth, 20_000)
  // 刷新页面后 pinia 是空的，顶栏会一直显示「未登录」。
  // token 还在的话补拉一次用户信息，让顶栏与后端登录态一致。
  if (!userStore.user) void userStore.restore()
})

onUnmounted(() => {
  if (healthTimer) window.clearInterval(healthTimer)
})
</script>

<template>
  <div class="app-shell">
    <header class="topbar">
      <div class="topbar-inner">
        <button type="button" class="brand" aria-label="AI 旅行助手首页" @click="go('/chat')">
          <span class="brand-mark"><AppIcon name="compass" :size="22" /></span>
          <span class="brand-copy">
            <span class="brand-name">AI 旅行助手</span>
            <span class="brand-sub">TRIP PLANNER</span>
          </span>
        </button>

        <nav class="nav" aria-label="主导航">
          <button
            v-for="m in menus"
            :key="m.key"
            type="button"
            class="nav-item"
            :class="{ active: active === m.key, disabled: !m.ready }"
            @click="go(m.key)"
          >
            <AppIcon :name="m.icon" :size="18" />
            <span>{{ m.label }}</span>
            <span v-if="!m.ready" class="soon">待开发</span>
          </button>
        </nav>

        <div class="actions">
          <NotificationBell v-if="userStore.token || userStore.user" />
          <span class="health" :class="healthClass" :title="`/api/health · ${healthText}`">
            <i class="dot" />{{ healthText }}
          </span>
          <el-dropdown trigger="click">
            <button type="button" class="user-chip" aria-label="账户菜单">
              <span class="avatar">{{ initial }}</span>
              <span class="user-name">{{ displayName }}</span>
              <AppIcon name="chevron-down" :size="14" />
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item @click="go('/account/privacy')">
                  <span class="logout-item"><AppIcon name="shield" :size="15" />账号与隐私</span>
                </el-dropdown-item>
                <el-dropdown-item @click="logout">
                  <span class="logout-item"><AppIcon name="log-out" :size="15" />退出登录</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>
    </header>

    <main class="content">
      <router-view />
    </main>
  </div>
</template>

<style scoped>
.app-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  background: var(--at-canvas);
}

.topbar {
  flex: 0 0 auto;
  background: var(--at-canvas);
  border-bottom: 1px solid var(--at-border-soft);
}

.topbar-inner {
  display: flex;
  align-items: center;
  gap: 36px;
  max-width: 1280px;
  height: 80px;
  margin: 0 auto;
  padding: 0 32px;
}

.brand {
  display: inline-flex;
  align-items: center;
  gap: 12px;
  flex: none;
  padding: 0;
  border: none;
  background: transparent;
  color: var(--at-text);
  cursor: pointer;
}

.brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  border-radius: 50%;
  background: var(--at-primary);
  color: #ffffff;
}

.brand-copy {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  line-height: 1.2;
}

.brand-name {
  font-size: 17px;
  font-weight: 700;
  letter-spacing: -0.3px;
  color: var(--at-text);
}

.brand-sub {
  margin-top: 3px;
  font-size: 9px;
  font-weight: 600;
  letter-spacing: 0.16em;
  color: var(--at-text-muted);
}

.nav {
  display: flex;
  align-self: stretch;
  align-items: center;
  gap: 4px;
  margin: 0 auto;
}

.nav-item {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 100%;
  padding: 0 14px;
  border: none;
  background: transparent;
  color: var(--at-text-secondary);
  font-size: 15px;
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
  transition: color 0.18s ease;
}

.nav-item:hover {
  color: var(--at-text);
}

.nav-item.active {
  color: var(--at-text);
  font-weight: 600;
}

.nav-item.active::after {
  content: '';
  position: absolute;
  left: 14px;
  right: 14px;
  bottom: 18px;
  height: 2px;
  border-radius: 999px;
  background: var(--at-text);
}

.nav-item.disabled {
  color: var(--at-text-muted);
}

.soon {
  padding: 2px 6px;
  border-radius: 999px;
  background: var(--at-surface-soft);
  color: var(--at-text-muted);
  font-size: 10px;
  font-weight: 600;
  line-height: 1.4;
}

.actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex: none;
}

.health {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  padding: 0 12px;
  border: 1px solid var(--at-border-soft);
  border-radius: 999px;
  background: var(--at-canvas);
  color: var(--at-text-secondary);
  font-size: 12px;
  font-weight: 500;
  user-select: none;
  white-space: nowrap;
}

.health .dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #c1c1c1;
}

.health.ok .dot {
  background: #1f9d63;
}

.health.bad {
  border-color: #ffd6dd;
  background: var(--at-error-soft);
  color: var(--at-error);
}

.health.bad .dot {
  background: var(--at-error);
}

.user-chip {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 40px;
  padding: 4px 10px 4px 4px;
  border: 1px solid var(--at-border-soft);
  border-radius: 999px;
  background: var(--at-canvas);
  color: var(--at-text);
  cursor: pointer;
  transition: box-shadow 0.18s ease, border-color 0.18s ease;
}

.user-chip:hover {
  border-color: var(--at-border);
  box-shadow: var(--at-shadow);
}

.avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border-radius: 50%;
  background: var(--at-text);
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
}

.user-name {
  max-width: 96px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 500;
}

.logout-item {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.content {
  flex: 1;
  min-height: 0;
  overflow: hidden;
  background: var(--at-canvas);
}

@media (max-width: 960px) {
  .topbar-inner {
    flex-wrap: wrap;
    height: auto;
    padding: 14px 20px 0;
    gap: 8px 16px;
  }

  .brand { order: 1; }
  .actions { order: 2; margin-left: auto; }
  .nav {
    order: 3;
    width: 100%;
    height: 48px;
    margin: 0;
    overflow-x: auto;
    gap: 0;
  }

  .nav-item {
    height: 48px;
    padding: 0 12px;
  }

  .nav-item.active::after { bottom: 0; left: 12px; right: 12px; }
  .brand-sub { display: none; }
  .user-name { display: none; }
  .health { padding: 0 10px; }
}

@media (max-width: 560px) {
  .topbar-inner { padding: 12px 16px 0; }
  .brand-name { font-size: 15px; }
  .brand-mark { width: 34px; height: 34px; }
  .nav-item { font-size: 14px; gap: 6px; }
  .soon { display: none; }
  .health { height: 32px; font-size: 11px; padding: 0 9px; }
  .actions { gap: 8px; }
}
</style>

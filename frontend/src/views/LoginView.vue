<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/store/user'
import AppIcon from '@/components/AppIcon.vue'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const mode = ref<'login' | 'register'>('login')
const loading = ref(false)
const form = ref({ username: '', password: '', nickname: '' })

onMounted(async () => {
  // 已有有效 token 直接进主界面
  if (await userStore.restore()) {
    router.replace('/chat')
  }
})

async function submit(): Promise<void> {
  if (!form.value.username || !form.value.password) {
    ElMessage.warning('请填写用户名和密码')
    return
  }
  loading.value = true
  try {
    if (mode.value === 'register') {
      await userStore.register(form.value.username, form.value.password, form.value.nickname)
      ElMessage.success('注册成功，正在登录')
    }
    await userStore.login(form.value.username, form.value.password)
    const redirect = (route.query.redirect as string) || '/chat'
    router.replace(redirect)
  } catch {
    // 错误提示已由 axios 拦截器统一处理
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-shell">
      <section class="hero">
        <div class="hero-brand">
          <span class="brand-mark"><AppIcon name="compass" :size="22" /></span>
          <span class="brand-name">AI 旅行助手</span>
        </div>

        <div class="hero-copy">
          <span class="hero-eyebrow"><AppIcon name="sparkles" :size="15" /> 会规划行程的旅行搭子</span>
          <h1>把想去的地方，<br />排成一段好旅程。</h1>
          <p>
            告诉我们目的地、天数和偏好，几秒钟得到一份结构化行程。
            每一步都能修改、确认，未核实的实时信息如实标明。
          </p>
        </div>

        <div class="hero-card" aria-hidden="true">
          <div class="hero-card-top">
            <span class="hero-kicker">TRIP PREVIEW</span>
            <span class="hero-pill">3 天 · 2 人</span>
          </div>
          <div class="hero-destination">
            <AppIcon name="map-pin" :size="22" />
            <span>成都 · 美食慢游</span>
          </div>
          <div class="hero-days">
            <div class="hero-day">
              <span>Day 1</span>
              <strong>老城食味</strong>
              <em>街区漫步 · 本地小吃</em>
            </div>
            <div class="hero-day">
              <span>Day 2</span>
              <strong>茶馆与博物馆</strong>
              <em>慢下来感受一座城</em>
            </div>
            <div class="hero-day">
              <span>Day 3</span>
              <strong>近郊一日</strong>
              <em>把风景留给最后一天</em>
            </div>
          </div>
        </div>

        <p class="hero-foot">让规划更从容，把时间留给出发。</p>
      </section>

      <section class="auth-panel">
        <div class="auth-card">
          <div class="auth-head">
            <span class="auth-eyebrow">{{ mode === 'login' ? 'WELCOME BACK' : 'JOIN THE JOURNEY' }}</span>
            <h2>{{ mode === 'login' ? '欢迎回来' : '开始你的下一段旅程' }}</h2>
            <p>{{ mode === 'login' ? '登录后继续规划你的下一站。' : '创建一个账号，几十秒就能开始。' }}</p>
          </div>

          <el-form class="auth-form" :model="form" @submit.prevent="submit">
            <el-form-item>
              <el-input v-model="form.username" placeholder="用户名" size="large" autocomplete="username" />
            </el-form-item>
            <el-form-item v-if="mode === 'register'">
              <el-input v-model="form.nickname" placeholder="昵称（可选）" size="large" />
            </el-form-item>
            <el-form-item>
              <el-input
                v-model="form.password"
                type="password"
                placeholder="密码（至少 8 位）"
                size="large"
                show-password
                autocomplete="current-password"
                @keyup.enter="submit"
              />
            </el-form-item>
            <el-button type="primary" size="large" class="submit" :loading="loading" @click="submit">
              {{ mode === 'login' ? '登录' : '注册并登录' }}
            </el-button>
          </el-form>

          <div class="switch-row">
            <span>{{ mode === 'login' ? '还没有账号？' : '已有账号？' }}</span>
            <button type="button" class="switch-btn" @click="mode = mode === 'login' ? 'register' : 'login'">
              {{ mode === 'login' ? '创建新账号' : '返回登录' }}
            </button>
          </div>
          <p class="auth-foot">继续即表示你同意我们的服务条款与隐私政策。</p>
          <p class="cancel-deletion-link">
            <router-link to="/account/cancel-deletion">账号注销冷静期？撤回注销申请</router-link>
          </p>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  height: 100%;
  overflow-y: auto;
  background: var(--at-canvas);
}

.login-shell {
  display: grid;
  grid-template-columns: minmax(0, 1.08fr) minmax(0, 0.92fr);
  gap: 24px;
  align-items: stretch;
  max-width: 1280px;
  min-height: 100%;
  margin: 0 auto;
  padding: 24px;
}

.hero {
  position: relative;
  display: flex;
  flex-direction: column;
  min-height: 640px;
  padding: 40px 48px 32px;
  border-radius: 32px;
  overflow: hidden;
  background:
    radial-gradient(circle at 88% 10%, rgba(255, 255, 255, 0.86) 0, rgba(255, 255, 255, 0) 34%),
    radial-gradient(circle at 8% 92%, rgba(255, 184, 193, 0.55) 0, rgba(255, 184, 193, 0) 40%),
    linear-gradient(145deg, #fff3f2 0%, #ffe4e6 42%, #ffd6dc 100%);
}

.hero::after {
  content: '';
  position: absolute;
  right: -120px;
  top: 36%;
  width: 300px;
  height: 300px;
  border-radius: 50%;
  border: 1px solid rgba(255, 255, 255, 0.65);
  pointer-events: none;
}

.hero-brand {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  position: relative;
  z-index: 1;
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

.brand-name {
  font-size: 17px;
  font-weight: 700;
  letter-spacing: -0.2px;
  color: var(--at-text);
}

.hero-copy {
  position: relative;
  z-index: 1;
  margin-top: 64px;
  max-width: 560px;
}

.hero-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  margin-bottom: 20px;
  color: var(--at-primary-active);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.04em;
}

.hero-copy h1 {
  margin: 0 0 20px;
  color: var(--at-text);
  font-size: clamp(34px, 4vw, 48px);
  font-weight: 700;
  line-height: 1.16;
  letter-spacing: -1.4px;
}

.hero-copy p {
  margin: 0;
  max-width: 440px;
  color: #5b4a4c;
  font-size: 15px;
  line-height: 1.8;
}

.hero-card {
  position: relative;
  z-index: 1;
  width: min(430px, 100%);
  margin-top: auto;
  padding: 22px 24px 20px;
  border: 1px solid rgba(255, 255, 255, 0.9);
  border-radius: 24px;
  background: #ffffff;
  box-shadow: var(--at-shadow);
  transform: rotate(-1.2deg);
  transition: transform 0.35s ease;
}

.hero-card:hover {
  transform: rotate(0deg) translateY(-3px);
}

.hero-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.hero-kicker {
  color: var(--at-text-muted);
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.16em;
}

.hero-pill {
  padding: 4px 10px;
  border-radius: 999px;
  background: var(--at-primary-light);
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 600;
}

.hero-destination {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 12px 0 16px;
  color: var(--at-text);
  font-size: 22px;
  font-weight: 700;
  letter-spacing: -0.4px;
}

.hero-destination .app-icon {
  color: var(--at-primary);
}

.hero-days {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.hero-day {
  display: grid;
  grid-template-columns: 48px 1fr;
  column-gap: 12px;
  align-items: center;
  padding: 11px 14px;
  border-radius: 14px;
  background: var(--at-surface-soft);
}

.hero-day span {
  grid-row: span 2;
  color: var(--at-primary);
  font-size: 12px;
  font-weight: 700;
}

.hero-day strong {
  color: var(--at-text);
  font-size: 13px;
  font-weight: 600;
}

.hero-day em {
  margin-top: 2px;
  color: var(--at-text-muted);
  font-size: 11px;
  font-style: normal;
}

.hero-foot {
  position: relative;
  z-index: 1;
  margin: 22px 0 0;
  color: rgba(34, 34, 34, 0.5);
  font-size: 12px;
}

.auth-panel {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px 32px;
}

.auth-card {
  width: 100%;
  max-width: 400px;
}

.auth-head {
  margin-bottom: 28px;
}

.auth-eyebrow {
  display: block;
  margin-bottom: 10px;
  color: var(--at-primary);
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.16em;
}

.auth-head h2 {
  margin: 0 0 8px;
  color: var(--at-text);
  font-size: 28px;
  font-weight: 700;
  letter-spacing: -0.7px;
  line-height: 1.2;
}

.auth-head p {
  margin: 0;
  color: var(--at-text-secondary);
  font-size: 14px;
  line-height: 1.6;
}

.auth-form :deep(.el-form-item) {
  margin-bottom: 16px;
}

.auth-form :deep(.el-input__wrapper) {
  min-height: 52px;
  padding: 0 16px;
  border-radius: 10px;
}

.auth-form :deep(.el-input__inner) {
  font-size: 15px;
}

.submit {
  width: 100%;
  height: 52px;
  margin-top: 6px;
  border-radius: 10px;
  font-size: 15px;
}

.switch-row {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  margin-top: 24px;
  color: var(--at-text-secondary);
  font-size: 13px;
}

.switch-btn {
  padding: 0;
  border: none;
  background: transparent;
  color: var(--at-text);
  font-size: 13px;
  font-weight: 600;
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
}

.switch-btn:hover {
  color: var(--at-primary);
}

.auth-foot {
  margin: 22px 0 0;
  color: var(--at-text-muted);
  font-size: 11px;
  line-height: 1.6;
  text-align: center;
}

.cancel-deletion-link {
  margin: 10px 0 0;
  text-align: center;
  font-size: 12px;
}

.cancel-deletion-link a {
  color: var(--at-text-secondary);
  text-decoration: underline;
  text-underline-offset: 3px;
}

.cancel-deletion-link a:hover {
  color: var(--at-primary);
}

@media (max-width: 960px) {
  .login-shell {
    grid-template-columns: 1fr;
    gap: 12px;
    padding: 16px;
  }

  .hero {
    min-height: auto;
    padding: 28px 28px 26px;
    border-radius: 24px;
  }

  .hero-copy {
    margin-top: 36px;
  }

  .hero-copy h1 {
    font-size: 32px;
  }

  .hero-card {
    margin-top: 32px;
    transform: none;
  }

  .hero-foot {
    display: none;
  }

  .auth-panel {
    padding: 20px 12px 36px;
  }
}

@media (max-width: 560px) {
  .hero {
    padding: 22px 20px;
  }

  .hero-copy h1 {
    font-size: 28px;
    letter-spacing: -0.9px;
  }

  .hero-copy p {
    font-size: 14px;
  }

  .hero-card {
    padding: 18px 16px;
  }

  .auth-head h2 {
    font-size: 24px;
  }
}
</style>

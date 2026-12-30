<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { communityApi } from '@/api'
import type { BootstrapStatus } from '@/api/types'
import { useUserStore } from '@/store/user'
import AppIcon from '@/components/AppIcon.vue'

const router = useRouter()
const userStore = useUserStore()

const status = ref<BootstrapStatus | null>(null)
const loading = ref(false)
const loadError = ref('')
const submitting = ref<'primary' | 'secondary' | null>(null)
const primaryPassword = ref('')
const primaryToken = ref('')
const secondaryPassword = ref('')
const secondaryToken = ref('')

const phaseText = computed(() => {
  switch (status.value?.phase) {
    case 'INITIAL':
      return '尚未初始化'
    case 'PRIMARY_DONE':
      return '已建立第一位管理员，等待第二位独立初始化'
    case 'CLOSED':
      return '初始化通道已永久关闭'
    default:
      return '未知状态'
  }
})

const reasonText = computed(() => {
  switch (status.value?.reason) {
    case 'NOT_CONFIGURED':
      return '本环境未配置完整的两套初始化账号/凭据，入口不可用。'
    case 'DEADLINE_PASSED':
      return '初始化截止时间已过，入口不可用。'
    case 'ADMIN_EXISTS':
      return '系统已存在管理员，不能执行首次初始化。'
    case 'CLOSED':
      return '初始化通道已永久关闭；后续管理员变更只能通过邀请与双人复核。'
    case 'WAITING_FOR_SECONDARY':
      return '第一位管理员已完成；请由另一位部署托管人使用自己的账号、独立凭据与当前密码完成第二步。'
    default:
      return ''
  }
})

async function load(): Promise<void> {
  loading.value = true
  loadError.value = ''
  try {
    status.value = await communityApi.bootstrapStatus()
  } catch {
    loadError.value = '无法读取初始化状态，请稍后重试。'
  } finally {
    loading.value = false
  }
}

async function submitPrimary(): Promise<void> {
  if (!primaryPassword.value || !primaryToken.value) {
    ElMessage.warning('请填写当前密码和部署期初始化凭据')
    return
  }
  submitting.value = 'primary'
  try {
    const res = await communityApi.bootstrapPrimary(primaryPassword.value, primaryToken.value)
    status.value = res
    primaryPassword.value = ''
    primaryToken.value = ''
    await userStore.restore()
    ElMessage.success('第一位管理员已完成；初始化通道尚未关闭，必须由第二位独立完成')
  } catch {
    // 拦截器统一提示
  } finally {
    submitting.value = null
  }
}

async function submitSecondary(): Promise<void> {
  if (!secondaryPassword.value || !secondaryToken.value) {
    ElMessage.warning('请填写当前密码和部署期初始化凭据')
    return
  }
  submitting.value = 'secondary'
  try {
    const res = await communityApi.bootstrapSecondary(secondaryPassword.value, secondaryToken.value)
    status.value = res
    secondaryPassword.value = ''
    secondaryToken.value = ''
    await userStore.restore()
    ElMessage.success('第二位管理员已完成，初始化通道已永久关闭')
  } catch {
    // 拦截器统一提示
  } finally {
    submitting.value = null
  }
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="admin-page">
    <div class="admin-inner">
      <div class="back-row">
        <button type="button" class="back" @click="router.push('/community')">
          <AppIcon name="arrow-left" :size="15" />返回社区
        </button>
        <button
          v-if="(userStore.user?.role || '').toUpperCase() === 'ADMIN'"
          type="button"
          class="back"
          @click="router.push('/community/admin/governance')"
        >
          治理与审计
        </button>
      </div>

      <header class="head">
        <span class="eyebrow">ADMIN INITIALIZATION</span>
        <h1>管理员初始化</h1>
        <p>
          初始化只在系统没有管理员时开放，由部署期两位托管人分别完成。每一步都需要
          <strong>指定账号 + 独立初始化凭据 + 当前密码</strong>；成功两步后通道永久关闭。
          凭据不会写入代码、数据库、日志或页面。
        </p>
      </header>

      <div v-loading="loading" class="status-card">
        <span class="status-label">当前阶段</span>
        <strong>{{ phaseText }}</strong>
        <span v-if="status" class="phase-chip">{{ status.phase }}</span>
        <p v-if="reasonText" class="reason">{{ reasonText }}</p>
        <p v-if="loadError" class="reason error">{{ loadError }}</p>
      </div>

      <template v-if="status">
        <section v-if="status.phase === 'INITIAL' && status.primaryAvailable" class="step-card">
          <div class="step-head">
            <span class="step-no">01</span>
            <div>
              <h2>第一位管理员（PRIMARY）</h2>
              <p>只能由部署配置的 PRIMARY 账号完成；成功后只进入 PRIMARY_DONE，不会关闭通道。</p>
            </div>
          </div>
          <div class="form-grid">
            <label>
              <span>当前密码</span>
              <input
                v-model="primaryPassword"
                type="password"
                autocomplete="current-password"
                placeholder="当前登录账号的密码"
              />
            </label>
            <label>
              <span>初始化凭据（PRIMARY）</span>
              <input
                v-model="primaryToken"
                type="password"
                autocomplete="off"
                placeholder="由部署环境注入，不会保存"
              />
            </label>
          </div>
          <p class="hint">当前登录账号：{{ userStore.user?.username || '（未加载）' }}</p>
          <el-button
            type="primary"
            round
            :loading="submitting === 'primary'"
            :disabled="submitting !== null"
            @click="submitPrimary"
          >
            完成第一位管理员初始化
          </el-button>
        </section>

        <section v-else-if="status.phase === 'PRIMARY_DONE' && status.secondaryAvailable" class="step-card">
          <div class="step-head">
            <span class="step-no">02</span>
            <div>
              <h2>第二位管理员（SECONDARY）</h2>
              <p>
                必须使用与 PRIMARY 不同的部署账号和独立凭据。成功后才是两位管理员，通道立即永久关闭；
                后续管理员只能走邀请与双人复核。
              </p>
            </div>
          </div>
          <div class="form-grid">
            <label>
              <span>当前密码</span>
              <input
                v-model="secondaryPassword"
                type="password"
                autocomplete="current-password"
                placeholder="当前登录账号的密码"
              />
            </label>
            <label>
              <span>初始化凭据（SECONDARY）</span>
              <input
                v-model="secondaryToken"
                type="password"
                autocomplete="off"
                placeholder="另一套独立凭据，不会保存"
              />
            </label>
          </div>
          <p class="hint">当前登录账号：{{ userStore.user?.username || '（未加载）' }}</p>
          <el-button
            type="primary"
            round
            :loading="submitting === 'secondary'"
            :disabled="submitting !== null"
            @click="submitSecondary"
          >
            完成第二位管理员初始化并永久关闭入口
          </el-button>
        </section>

        <section v-else-if="status.phase === 'CLOSED'" class="closed-card">
          <span class="closed-icon"><AppIcon name="shield" :size="26" /></span>
          <h2>初始化入口已永久关闭</h2>
          <p>
            即使今后没有管理员或部署环境仍有残留配置，初始化入口也不会重新开放。
            管理员角色变更请由现有管理员发起邀请/撤权，并经另一名管理员复核。
          </p>
          <el-button
            v-if="(userStore.user?.role || '').toUpperCase() === 'ADMIN'"
            round
            @click="router.push('/community/admin/governance')"
          >
            前往治理与审计
          </el-button>
        </section>
      </template>
    </div>
  </div>
</template>

<style scoped>
.admin-page {
  height: 100%;
  overflow-y: auto;
  padding: 28px 32px 64px;
  background: var(--at-canvas);
}

.admin-inner { max-width: 900px; margin: 0 auto; }

.back-row { display: flex; gap: 8px; margin-bottom: 20px; }

.back {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  border: none;
  border-radius: 999px;
  background: var(--at-surface-soft);
  color: var(--at-text);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
}

.head { margin-bottom: 20px; }

.eyebrow {
  display: block;
  margin-bottom: 8px;
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.16em;
}

.head h1 { margin: 0 0 8px; font-size: 32px; letter-spacing: -0.7px; }

.head p { margin: 0; color: var(--at-text-secondary); font-size: 14px; line-height: 1.75; }

.status-card,
.step-card,
.closed-card {
  padding: 22px;
  margin-bottom: 16px;
  border: 1px solid var(--at-border-soft);
  border-radius: 20px;
  background: #ffffff;
}

.status-card { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.status-label { color: var(--at-text-muted); font-size: 12px; }
.status-card strong { font-size: 16px; }

.phase-chip {
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--at-primary-light);
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 700;
}

.reason { flex-basis: 100%; margin: 4px 0 0; color: var(--at-text-secondary); font-size: 13px; line-height: 1.6; }
.reason.error { color: var(--at-error); }

.step-head { display: flex; gap: 14px; margin-bottom: 18px; }

.step-no {
  flex: 0 0 auto;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  border-radius: 12px;
  background: var(--at-text);
  color: #ffffff;
  font-size: 13px;
  font-weight: 700;
}

.step-head h2,
.closed-card h2 { margin: 0 0 6px; font-size: 19px; }
.step-head p,
.closed-card p { margin: 0; color: var(--at-text-secondary); font-size: 13px; line-height: 1.7; }

.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; }

.form-grid label { display: flex; flex-direction: column; gap: 7px; }
.form-grid label span { color: var(--at-text-secondary); font-size: 12px; font-weight: 600; }

.form-grid input {
  width: 100%;
  box-sizing: border-box;
  padding: 11px 12px;
  border: 1px solid var(--at-border-soft);
  border-radius: 12px;
  background: var(--at-surface-soft);
  color: var(--at-text);
  font-size: 14px;
  outline: none;
}

.form-grid input:focus { border-color: var(--at-primary); background: #ffffff; }

.hint { margin: 14px 0; color: var(--at-text-muted); font-size: 12px; }

.closed-card { display: flex; flex-direction: column; align-items: flex-start; gap: 10px; }

.closed-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 52px;
  height: 52px;
  border-radius: 50%;
  background: var(--at-primary-light);
  color: var(--at-primary);
}

@media (max-width: 700px) {
  .admin-page { padding: 16px 14px 48px; }
  .head h1 { font-size: 27px; }
  .form-grid { grid-template-columns: 1fr; }
}
</style>

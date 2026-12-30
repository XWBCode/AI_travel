<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { communityApi } from '@/api'
import { useUserStore } from '@/store/user'
import AppIcon from '@/components/AppIcon.vue'

const router = useRouter()
const userStore = useUserStore()

const code = ref('')
const password = ref('')
const submitting = ref(false)
const accepted = ref(false)
const role = computed(() => (userStore.user?.role || 'USER').toUpperCase())
const roleLabel = computed(() => {
  if (role.value === 'ADMIN') return '管理员'
  if (role.value === 'COMMUNITY_MODERATOR') return '社区审核员'
  return '普通用户'
})

async function submit(): Promise<void> {
  if (!code.value.trim() || !password.value) {
    ElMessage.warning('请填写邀请码和当前密码')
    return
  }
  submitting.value = true
  try {
    await communityApi.acceptInvite(code.value.trim(), password.value)
    password.value = ''
    code.value = ''
    accepted.value = true
    await userStore.restore()
    ElMessage.success('角色已生效')
  } catch {
    // 拦截器统一提示
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="admin-page">
    <div class="admin-inner">
      <button type="button" class="back" @click="router.push('/community')">
        <AppIcon name="arrow-left" :size="15" />返回社区
      </button>

      <header class="head">
        <span class="eyebrow">ROLE INVITATION</span>
        <h1>接受管理角色邀请</h1>
        <p>
          邀请码只显示一次、24 小时内有效，且只能由被指定的账号本人使用。
          接受时需要再次验证当前登录密码；角色提升立即生效，无需重新登录。
        </p>
      </header>

      <section v-if="accepted" class="card success-card">
        <span class="success-icon"><AppIcon name="shield" :size="26" /></span>
        <h2>邀请已接受</h2>
        <p>
          当前账号 {{ userStore.user?.username }} 的角色为
          <strong>{{ roleLabel }}</strong>（{{ role }}）。
        </p>
        <div class="actions">
          <el-button
            v-if="role === 'ADMIN'"
            type="primary"
            round
            @click="router.push('/community/admin/governance')"
          >
            前往治理与审计
          </el-button>
          <el-button
            v-if="role === 'ADMIN' || role === 'COMMUNITY_MODERATOR'"
            round
            @click="router.push('/community/admin')"
          >
            前往审核台
          </el-button>
          <el-button round @click="router.push('/community')">返回社区</el-button>
        </div>
      </section>

      <section v-else class="card">
        <label>
          <span>一次性邀请码</span>
          <input v-model="code" type="password" autocomplete="off" placeholder="粘贴管理员转交的邀请码" />
        </label>
        <label>
          <span>当前登录密码</span>
          <input v-model="password" type="password" autocomplete="current-password" placeholder="用于二次验证身份" />
        </label>
        <p class="hint">当前登录账号：{{ userStore.user?.username }}（{{ userStore.user?.role }}）</p>
        <el-button type="primary" round :loading="submitting" @click="submit">
          验证并接受邀请
        </el-button>
      </section>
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

.admin-inner { max-width: 760px; margin: 0 auto; }

.back {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 20px;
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

.card {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 24px;
  border: 1px solid var(--at-border-soft);
  border-radius: 20px;
  background: #ffffff;
}

.card label { display: flex; flex-direction: column; gap: 7px; }
.card label span { color: var(--at-text-secondary); font-size: 12px; font-weight: 600; }

.card input {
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

.card input:focus { border-color: var(--at-primary); background: #ffffff; }
.hint { margin: 0; color: var(--at-text-muted); font-size: 12px; }

.success-card { align-items: flex-start; }
.success-card h2 { margin: 0; font-size: 21px; }
.success-card p { margin: 0; color: var(--at-text-secondary); font-size: 14px; line-height: 1.7; }

.success-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 52px;
  height: 52px;
  border-radius: 50%;
  background: var(--at-primary-light);
  color: var(--at-primary);
}

.actions { display: flex; flex-wrap: wrap; gap: 8px; }

@media (max-width: 700px) {
  .admin-page { padding: 16px 14px 48px; }
  .head h1 { font-size: 27px; }
}
</style>

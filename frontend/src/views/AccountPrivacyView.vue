<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { accountApi } from '@/api'
import type { ExportTicketVO } from '@/api/types'
import { useUserStore } from '@/store/user'
import AppIcon from '@/components/AppIcon.vue'
import { deletionDeadlineText, remainingText } from '@/utils/account'

const router = useRouter()
const userStore = useUserStore()

const exportPassword = ref('')
const exporting = ref(false)
const ticket = ref<ExportTicketVO | null>(null)
const ticketDownloaded = ref(false)

const deletionPassword = ref('')
const deleting = ref(false)

const role = computed(() => (userStore.user?.role || 'USER').toUpperCase())
const canDelete = computed(() => role.value === 'USER')

async function requestExport(): Promise<void> {
  const password = exportPassword.value
  if (!password) {
    ElMessage.warning('请输入当前密码以验证身份')
    return
  }
  exporting.value = true
  try {
    ticket.value = await accountApi.exportData(password)
    ticketDownloaded.value = false
    exportPassword.value = ''
    ElMessage.success('导出包已生成，请在有效期内下载')
  } catch {
    // 拦截器统一提示（密码错误 REAUTH_FAILED 等）
  } finally {
    exporting.value = false
  }
}

function downloadExport(): void {
  if (!ticket.value) return
  const a = document.createElement('a')
  a.href = ticket.value.downloadUrl
  a.download = ticket.value.fileName
  document.body.appendChild(a)
  a.click()
  a.remove()
  ticketDownloaded.value = true
}

async function requestDeletion(): Promise<void> {
  const password = deletionPassword.value
  if (!password) {
    ElMessage.warning('请输入当前密码以验证身份')
    return
  }
  try {
    await ElMessageBox.confirm(
      '提交注销申请后：账号立即禁用并退出所有登录、公开文章与评论立即下架；7 天冷静期内可凭用户名和密码撤回；到期后将删除个人数据并匿名化，无法恢复。是否继续？',
      '申请注销账号',
      { type: 'warning', confirmButtonText: '确认申请注销', cancelButtonText: '再想想' },
    )
  } catch {
    return
  }
  deleting.value = true
  try {
    const result = await accountApi.requestDeletion(password)
    deletionPassword.value = ''
    userStore.logout()
    await ElMessageBox.alert(
      `注销申请已受理。账号已禁用、公开内容已下架。请在 ${deletionDeadlineText(result.executeAt)} 前，通过登录页「撤回注销申请」使用用户名和密码撤回；到期后将删除并匿名化，无法恢复。`,
      '注销申请已提交',
      { type: 'warning', confirmButtonText: '知道了' },
    ).catch(() => undefined)
    router.replace('/login')
  } catch {
    // 拦截器统一提示（密码错误、管理角色需先撤权等）
  } finally {
    deleting.value = false
  }
}
</script>

<template>
  <div class="privacy-page">
    <div class="privacy-inner">
      <button type="button" class="back" @click="router.push('/chat')">
        <AppIcon name="arrow-left" :size="15" />返回首页
      </button>

      <header class="page-head">
        <span class="eyebrow">ACCOUNT &amp; PRIVACY</span>
        <h1>账号与隐私</h1>
        <p>导出你的数据副本，或申请注销账号。所有导出与注销操作都需要重新验证当前密码，并写入只追加的隐私审计。</p>
      </header>

      <section class="account-card">
        <div class="avatar"><AppIcon name="user" :size="22" /></div>
        <div class="account-copy">
          <strong>{{ userStore.user?.nickname || userStore.user?.username }}</strong>
          <span>@{{ userStore.user?.username }} · {{ role === 'ADMIN' ? '管理员' : role === 'COMMUNITY_MODERATOR' ? '社区审核员' : '普通用户' }}</span>
        </div>
      </section>

      <section class="panel">
        <div class="panel-head">
          <div>
            <h2><AppIcon name="file" :size="18" />导出我的数据</h2>
            <p>生成 JSON + Markdown 的 ZIP：账号资料、旅行计划与版本、聊天记录、社区文章/评论/互动、本人举报与申诉、通知。不包含密码、密钥、内部审核规则、其他用户资料或 AI 原始响应日志。</p>
          </div>
        </div>
        <div class="form-row">
          <el-input
            v-model="exportPassword"
            type="password"
            show-password
            placeholder="输入当前密码以验证身份"
            autocomplete="current-password"
            @keyup.enter="requestExport"
          />
          <el-button type="primary" round :loading="exporting" @click="requestExport">生成导出包</el-button>
        </div>
        <div v-if="ticket" class="ticket-box">
          <div class="ticket-info">
            <strong>{{ ticket.fileName }}</strong>
            <span>{{ (ticket.size / 1024).toFixed(1) }} KB · 链接{{ remainingText(ticket.expiresAt) === '已到期' ? '已过期' : remainingText(ticket.expiresAt) }} · 仅可下载一次</span>
          </div>
          <el-button type="primary" round :disabled="ticketDownloaded" @click="downloadExport">
            {{ ticketDownloaded ? '已下载（链接作废）' : '下载导出包' }}
          </el-button>
        </div>
        <p class="hint">下载链接 24 小时内有效且只能使用一次；请勿转发给他人。下载或过期后文件会被删除。</p>
      </section>

      <section class="panel danger-panel">
        <div class="panel-head">
          <div>
            <h2><AppIcon name="alert-triangle" :size="18" />注销账号</h2>
            <p>提交后账号立即禁用，公开文章与评论立即下架；<strong>7 天冷静期</strong>内可通过登录页「撤回注销申请」恢复；到期后删除个人数据并匿名化，原用户名可重新注册但不恢复旧数据。</p>
          </div>
        </div>
        <p v-if="!canDelete" class="role-warning">当前账号具有管理/审核角色，需先在管理员治理流程中完成撤权或移交，之后才能申请注销。</p>
        <div class="form-row">
          <el-input
            v-model="deletionPassword"
            type="password"
            show-password
            placeholder="输入当前密码以验证身份"
            autocomplete="current-password"
            :disabled="!canDelete"
          />
          <el-button type="danger" plain round :loading="deleting" :disabled="!canDelete || !deletionPassword" @click="requestDeletion">
            申请注销账号
          </el-button>
        </div>
        <p class="hint">提交前建议先导出个人数据。注销后原登录凭证立即失效。</p>
      </section>
    </div>
  </div>
</template>

<style scoped>
.privacy-page { height: 100%; overflow-y: auto; padding: 28px 32px 64px; background: var(--at-canvas); }
.privacy-inner { max-width: 840px; margin: 0 auto; }
.back { display: inline-flex; align-items: center; gap: 6px; margin-bottom: 20px; padding: 8px 14px; border: none; border-radius: 999px; background: var(--at-surface-soft); color: var(--at-text); font-size: 13px; font-weight: 500; cursor: pointer; }
.back:hover { background: #fff; color: var(--at-primary); box-shadow: var(--at-shadow); }
.page-head { margin-bottom: 22px; }
.eyebrow { display: block; margin-bottom: 8px; color: var(--at-primary); font-size: 11px; font-weight: 700; letter-spacing: 0.16em; }
.page-head h1 { margin: 0 0 8px; color: var(--at-text); font-size: 32px; font-weight: 700; letter-spacing: -0.7px; }
.page-head p { max-width: 680px; margin: 0; color: var(--at-text-secondary); font-size: 14px; line-height: 1.7; }
.account-card { display: flex; align-items: center; gap: 14px; padding: 18px 20px; margin-bottom: 22px; border: 1px solid var(--at-border-soft); border-radius: 20px; background: #fff; }
.avatar { display: inline-flex; align-items: center; justify-content: center; width: 46px; height: 46px; border-radius: 50%; background: var(--at-primary-light); color: var(--at-primary); }
.account-copy { display: flex; flex-direction: column; gap: 3px; }
.account-copy strong { color: var(--at-text); font-size: 16px; }
.account-copy span { color: var(--at-text-muted); font-size: 12px; }
.panel { padding: 22px; margin-bottom: 20px; border: 1px solid var(--at-border-soft); border-radius: 22px; background: #fff; }
.danger-panel { border-color: #f0d3d3; }
.panel-head h2 { display: flex; align-items: center; gap: 8px; margin: 0 0 8px; color: var(--at-text); font-size: 19px; font-weight: 700; }
.panel-head p { margin: 0 0 16px; color: var(--at-text-secondary); font-size: 13px; line-height: 1.75; }
.form-row { display: flex; gap: 10px; align-items: center; }
.form-row :deep(.el-input) { max-width: 340px; }
.ticket-box { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; margin-top: 14px; padding: 12px 14px; border: 1px solid var(--at-border-soft); border-radius: 14px; background: var(--at-surface-soft); }
.ticket-info { display: flex; flex-direction: column; gap: 4px; min-width: 0; }
.ticket-info strong { color: var(--at-text); font-size: 13px; word-break: break-all; }
.ticket-info span { color: var(--at-text-muted); font-size: 11.5px; }
.hint { margin: 12px 0 0; color: var(--at-text-muted); font-size: 11.5px; line-height: 1.65; }
.role-warning { margin: 0 0 12px; padding: 10px 12px; border-radius: 12px; background: var(--at-warn-bg); border: 1px solid var(--at-warn-border); color: var(--at-warn-text); font-size: 12.5px; line-height: 1.65; }
@media (max-width: 700px) {
  .privacy-page { padding: 16px 14px 48px; }
  .page-head h1 { font-size: 27px; }
  .panel { padding: 18px 14px; border-radius: 18px; }
  .form-row { align-items: stretch; flex-direction: column; }
  .form-row :deep(.el-input) { max-width: none; }
}
</style>

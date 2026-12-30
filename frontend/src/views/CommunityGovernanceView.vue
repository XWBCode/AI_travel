<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { communityApi } from '@/api'
import type {
  AdminAuditLogVO,
  AuditVerifyVO,
  CommunityRole,
  RoleChangeAction,
  RoleChangeVO,
} from '@/api/types'
import { useUserStore } from '@/store/user'
import AppIcon from '@/components/AppIcon.vue'

const router = useRouter()
const userStore = useUserStore()

const isAdmin = computed(() => (userStore.user?.role || '').toUpperCase() === 'ADMIN')
const currentUserId = computed(() => String(userStore.user?.id ?? ''))
const activeTab = ref<'requests' | 'audit'>('requests')

const issuing = ref(false)
const form = reactive<{ action: RoleChangeAction; username: string; role: CommunityRole; reason: string }>({
  action: 'GRANT',
  username: '',
  role: 'COMMUNITY_MODERATOR',
  reason: '',
})
const issuedInvite = ref<{ code: string; target: string; role: string; expiresAt: string } | null>(null)

const requests = ref<RoleChangeVO[]>([])
const requestTotal = ref(0)
const requestPage = ref(1)
const requestSize = 10
const requestFilter = ref('')
const loadingRequests = ref(false)
const actingId = ref<string | null>(null)

const audits = ref<AdminAuditLogVO[]>([])
const auditTotal = ref(0)
const auditLoading = ref(false)
const auditLoaded = ref(false)
const expectedHash = ref('')
const verifying = ref(false)
const verifyResult = ref<AuditVerifyVO | null>(null)

const STATUS_FILTERS = [
  { label: '全部', value: '' },
  { label: '待复核', value: 'PENDING_REVIEW' },
  { label: '待接受', value: 'APPROVED' },
  { label: '已完成', value: 'COMPLETED' },
  { label: '已驳回', value: 'REJECTED' },
  { label: '已过期', value: 'EXPIRED' },
]

const ACTION_LABELS: Record<string, string> = { GRANT: '授予', REVOKE: '撤销' }
const ROLE_LABELS: Record<string, string> = {
  USER: '普通用户',
  COMMUNITY_MODERATOR: '社区审核员',
  ADMIN: '管理员',
}
const STATUS_LABELS: Record<string, string> = {
  PENDING_REVIEW: '待复核',
  APPROVED: '待目标接受',
  COMPLETED: '已完成',
  REJECTED: '已驳回',
  EXPIRED: '已过期',
}

function fmt(value?: string | null): string {
  if (!value) return '—'
  const d = new Date(value)
  return Number.isNaN(d.getTime()) ? value : d.toLocaleString('zh-CN', { hour12: false })
}

function shortHash(value?: string): string {
  return value ? `${value.slice(0, 10)}…${value.slice(-6)}` : '—'
}

function canReview(r: RoleChangeVO): boolean {
  return (
    r.status === 'PENDING_REVIEW' &&
    String(r.initiatorId) !== currentUserId.value &&
    String(r.targetUserId) !== currentUserId.value
  )
}

function reviewBlockReason(r: RoleChangeVO): string {
  if (r.status !== 'PENDING_REVIEW') return ''
  if (String(r.initiatorId) === currentUserId.value) return '本人发起 · 需其他管理员复核'
  if (String(r.targetUserId) === currentUserId.value) return '涉及本人 · 需其他管理员复核'
  return ''
}

async function loadRequests(): Promise<void> {
  if (!isAdmin.value) return
  loadingRequests.value = true
  try {
    const data = await communityApi.roleRequests({
      page: requestPage.value,
      size: requestSize,
      status: requestFilter.value || undefined,
    })
    requests.value = data.records
    requestTotal.value = data.total
  } catch {
    requests.value = []
    requestTotal.value = 0
  } finally {
    loadingRequests.value = false
  }
}

function setRequestFilter(value: string): void {
  requestFilter.value = value
  requestPage.value = 1
  void loadRequests()
}

function changeRequestPage(value: number): void {
  requestPage.value = value
  void loadRequests()
}

async function submitCreate(): Promise<void> {
  if (!form.username.trim()) {
    ElMessage.warning('请填写目标用户名')
    return
  }
  issuing.value = true
  try {
    const res = await communityApi.createRoleRequest({
      action: form.action,
      username: form.username.trim(),
      role: form.action === 'GRANT' ? form.role : undefined,
      reason: form.reason.trim() || undefined,
    })
    issuedInvite.value = res.inviteCode
      ? {
          code: res.inviteCode,
          target: res.targetUsername || form.username.trim(),
          role: res.role,
          expiresAt: res.expiresAt,
        }
      : null
    form.username = ''
    form.reason = ''
    ElMessage.success(res.inviteCode ? '申请已创建；邀请码仅在下方显示这一次' : '撤权申请已创建，等待另一名管理员复核')
    requestPage.value = 1
    await loadRequests()
  } catch {
    // 拦截器统一提示
  } finally {
    issuing.value = false
  }
}

async function approve(r: RoleChangeVO): Promise<void> {
  const verb = r.action === 'GRANT' ? '通过复核' : '通过并立即撤销'
  try {
    await ElMessageBox.confirm(
      r.action === 'REVOKE'
        ? `确认${verb}「${r.targetUsername || r.targetUserId}」的 ${ROLE_LABELS[r.role] || r.role} 角色？复核通过后立即生效，旧登录凭证下一次请求失效。`
        : `确认${verb}对「${r.targetUsername || r.targetUserId}」的 ${ROLE_LABELS[r.role] || r.role} 授权？目标还需本人用邀请码与密码接受。`,
      `复核 · ${ACTION_LABELS[r.action]}`,
      { type: 'warning', confirmButtonText: verb, cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  actingId.value = r.id
  try {
    await communityApi.reviewRoleRequest(r.id, { decision: 'APPROVE' })
    ElMessage.success('复核通过')
    await loadRequests()
  } catch {
    // 拦截器统一提示
  } finally {
    actingId.value = null
  }
}

async function reject(r: RoleChangeVO): Promise<void> {
  let reason = ''
  try {
    const result = await ElMessageBox.prompt('请填写驳回原因，会记录在申请与不可变审计中。', '驳回申请', {
      confirmButtonText: '驳回',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：目标与角色不匹配',
      inputValidator: (value) => (value && value.trim().length > 0 ? true : '驳回原因不能为空'),
    })
    reason = String(result.value || '').trim()
  } catch {
    return
  }
  actingId.value = r.id
  try {
    await communityApi.reviewRoleRequest(r.id, { decision: 'REJECT', reason })
    ElMessage.success('已驳回')
    await loadRequests()
  } catch {
    // 拦截器统一提示
  } finally {
    actingId.value = null
  }
}

async function copyInvite(): Promise<void> {
  if (!issuedInvite.value) return
  try {
    await navigator.clipboard.writeText(issuedInvite.value.code)
    ElMessage.success('邀请码已复制')
  } catch {
    ElMessage.warning('复制失败，请手动选择文本复制')
  }
}

function dismissInvite(): void {
  issuedInvite.value = null
}

async function loadAudit(): Promise<void> {
  if (!isAdmin.value) return
  auditLoading.value = true
  try {
    const data = await communityApi.audit({ page: 1, size: 50 })
    audits.value = data.records
    auditTotal.value = data.total
    auditLoaded.value = true
  } catch {
    audits.value = []
    auditTotal.value = 0
  } finally {
    auditLoading.value = false
  }
}

function switchTab(tab: 'requests' | 'audit'): void {
  activeTab.value = tab
  if (tab === 'audit' && !auditLoaded.value) void loadAudit()
}

async function runVerify(): Promise<void> {
  const expected = expectedHash.value.trim()
  if (expected && !/^[0-9a-fA-F]{64}$/.test(expected)) {
    ElMessage.warning('外部锚点必须是 64 位十六进制哈希')
    return
  }
  verifying.value = true
  try {
    verifyResult.value = await communityApi.verifyAudit(expected || undefined)
    if (verifyResult.value.ok) {
      ElMessage.success('审计链完整，校验通过')
    } else {
      ElMessage.error(`审计链校验失败：发现 ${verifyResult.value.failures.length} 项问题`)
    }
  } catch {
    // 拦截器统一提示
  } finally {
    verifying.value = false
  }
}

onMounted(() => {
  if (isAdmin.value) void loadRequests()
})
</script>

<template>
  <div class="admin-page">
    <div class="admin-inner">
      <div class="back-row">
        <button type="button" class="back" @click="router.push('/community/admin')">
          <AppIcon name="arrow-left" :size="15" />返回审核台
        </button>
        <button type="button" class="back" @click="router.push('/community/admin/bootstrap')">
          管理员初始化
        </button>
        <button type="button" class="back" @click="router.push('/community/admin/accept-invite')">
          接受邀请
        </button>
      </div>

      <div v-if="!isAdmin" class="no-access">
        <span class="no-access-icon"><AppIcon name="shield" :size="28" /></span>
        <h1>需要管理员权限</h1>
        <p>角色治理与审计仅对管理员开放。审核员仍可使用审核台处理文章，但不能开通、复核或撤销角色。</p>
        <el-button type="primary" round @click="router.push('/community/admin')">返回审核台</el-button>
      </div>

      <template v-else>
        <header class="head">
          <span class="eyebrow">GOVERNANCE & AUDIT</span>
          <h1>管理员治理</h1>
          <p>
            授权先由一名管理员发起，再由<strong>不同的</strong>另一名管理员复核；目标本人用邀请码+当前密码接受。
            撤权由复核通过的同一次事务立即生效并递增凭证版本。所有状态变化写入不可变哈希链审计。
          </p>
        </header>

        <div class="tab-row">
          <button
            type="button"
            class="tab-pill"
            :class="{ active: activeTab === 'requests' }"
            @click="switchTab('requests')"
          >
            角色申请
          </button>
          <button
            type="button"
            class="tab-pill"
            :class="{ active: activeTab === 'audit' }"
            @click="switchTab('audit')"
          >
            不可变审计
          </button>
        </div>

        <template v-if="activeTab === 'requests'">
          <section class="card">
            <div class="card-head">
              <div>
                <h2>发起角色申请</h2>
                <p>同一目标同一时刻只能有一条活跃申请；不能对自己发起，也不能复核自己发起或作为目标的申请。</p>
              </div>
            </div>
            <div class="form-grid form-grid-4">
              <label>
                <span>动作</span>
                <select v-model="form.action">
                  <option value="GRANT">授予（GRANT）</option>
                  <option value="REVOKE">撤销（REVOKE）</option>
                </select>
              </label>
              <label>
                <span>目标用户名</span>
                <input v-model="form.username" type="text" autocomplete="off" placeholder="对方登录用户名（不是昵称）" />
              </label>
              <label v-if="form.action === 'GRANT'">
                <span>授予角色</span>
                <select v-model="form.role">
                  <option value="COMMUNITY_MODERATOR">社区审核员（COMMUNITY_MODERATOR）</option>
                  <option value="ADMIN">管理员（ADMIN）</option>
                </select>
              </label>
              <label v-else>
                <span>撤销角色</span>
                <input type="text" value="按目标当前管理角色快照" disabled />
              </label>
              <label class="wide">
                <span>原因 / 备注（可选，最多 300 字）</span>
                <input v-model="form.reason" type="text" maxlength="300" placeholder="写入申请与不可变审计，不会写入任何凭据" />
              </label>
            </div>
            <p class="hint">
              撤销管理员需要至少 3 名有效管理员（目标 + 发起人 + 复核人）；只有 2 名管理员时系统拒绝撤权，禁止绕过。
            </p>
            <el-button type="primary" round :loading="issuing" @click="submitCreate">
              提交申请
            </el-button>
          </section>

          <section v-if="issuedInvite" class="invite-card">
            <div class="invite-head">
              <div>
                <span class="invite-tag">仅显示一次</span>
                <h2>授予 {{ ROLE_LABELS[issuedInvite.role] || issuedInvite.role }} 的邀请码</h2>
              </div>
              <button type="button" class="dismiss" @click="dismissInvite">我已转交，关闭</button>
            </div>
            <p>
              请通过可信渠道交给目标账号 <strong>{{ issuedInvite.target }}</strong> 本人，并让其在登录状态下前往
              「接受邀请」输入。有效期至 {{ fmt(issuedInvite.expiresAt) }}；系统只保存哈希，关闭后无法再次查看。
            </p>
            <div class="invite-code-row">
              <code>{{ issuedInvite.code }}</code>
              <el-button round size="small" @click="copyInvite">复制邀请码</el-button>
              <el-button round size="small" @click="router.push('/community/admin/accept-invite')">
                打开接受页
              </el-button>
            </div>
          </section>

          <section class="card">
            <div class="card-head">
              <div>
                <h2>角色申请与复核</h2>
                <p>共 {{ requestTotal }} 条。复核按钮由服务端再次校验：非管理员、发起人、目标或状态已变化都会被拒绝。</p>
              </div>
            </div>
            <div class="filter-row">
              <button
                v-for="f in STATUS_FILTERS"
                :key="f.value"
                type="button"
                class="filter-pill"
                :class="{ active: requestFilter === f.value }"
                @click="setRequestFilter(f.value)"
              >
                {{ f.label }}
              </button>
            </div>
            <div v-loading="loadingRequests" class="request-list">
              <div v-if="!loadingRequests && requests.length === 0" class="empty">
                当前筛选下没有角色申请。
              </div>
              <article v-for="r in requests" :key="r.id" class="request-card">
                <div class="request-meta">
                  <span class="action-chip">{{ ACTION_LABELS[r.action] || r.action }}</span>
                  <span class="role-chip">{{ ROLE_LABELS[r.role] || r.role }}</span>
                  <span class="status-chip" :class="`status-${r.status.toLowerCase()}`">
                    {{ STATUS_LABELS[r.status] || r.status }}
                  </span>
                  <span v-if="reviewBlockReason(r)" class="block-note">{{ reviewBlockReason(r) }}</span>
                  <span class="request-time">创建 {{ fmt(r.createTime) }} · 到期 {{ fmt(r.expiresAt) }}</span>
                </div>
                <h3>
                  {{ r.targetName || r.targetUsername || r.targetUserId }}
                  <small v-if="r.targetUsername">@{{ r.targetUsername }}</small>
                </h3>
                <div class="request-info">
                  <span>发起人：{{ r.initiatorName || r.initiatorId }}</span>
                  <span>复核人：{{ r.reviewerName || (r.reviewerId ? r.reviewerId : '尚未复核') }}</span>
                  <span v-if="r.reviewReason">原因：{{ r.reviewReason }}</span>
                  <span v-if="r.completedAt">完成：{{ fmt(r.completedAt) }}</span>
                </div>
                <div v-if="canReview(r)" class="request-actions">
                  <el-button
                    type="primary"
                    round
                    size="small"
                    :loading="actingId === r.id"
                    @click="approve(r)"
                  >
                    通过复核
                  </el-button>
                  <el-button round size="small" :loading="actingId === r.id" @click="reject(r)">
                    驳回
                  </el-button>
                </div>
              </article>
            </div>
            <div v-if="requestTotal > requestSize" class="pager">
              <el-pagination
                layout="prev, pager, next"
                :current-page="requestPage"
                :page-size="requestSize"
                :total="Number(requestTotal)"
                @current-change="changeRequestPage"
              />
            </div>
          </section>
        </template>

        <template v-else>
          <section class="card">
            <div class="card-head">
              <div>
                <h2>不可变审计</h2>
                <p>
                  共 {{ auditTotal }} 条记录。哈希链字段包含 seq / prev_hash / event_id / 时间 / 操作者 / 复核人 /
                  目标 / 动作 / 结果 / 明细；应用层只追加，数据库触发器阻止 UPDATE/DELETE。校验会扫描全表并核对链头。
                </p>
              </div>
              <el-button round :loading="auditLoading" @click="loadAudit">刷新记录</el-button>
            </div>
            <div class="verify-row">
              <input
                v-model="expectedHash"
                type="text"
                spellcheck="false"
                placeholder="可选：粘贴独立保存的外部锚点 last_hash（64 位十六进制）"
              />
              <el-button type="primary" round :loading="verifying" @click="runVerify">
                一键校验全链
              </el-button>
            </div>
            <p class="hint">
              只检查数据库内数据时，整链与链头被一致重写可能无法发现；生产必须把链头定期锚定到独立、不可回写的位置，
              校验时填入上面的外部锚点。
            </p>

            <div v-if="verifyResult" class="verify-result" :class="{ ok: verifyResult.ok, bad: !verifyResult.ok }">
              <strong>{{ verifyResult.ok ? '校验通过' : `校验失败（${verifyResult.failures.length} 项）` }}</strong>
              <span>记录数 {{ verifyResult.count }} · 最后 seq {{ verifyResult.lastSeq }}</span>
              <span class="hash-line">重算链头：<code>{{ verifyResult.computedHeadHash }}</code></span>
              <span v-if="verifyResult.recordedHead" class="hash-line">
                数据库链头：<code>{{ verifyResult.recordedHead.lastHash }}</code>
                （seq {{ verifyResult.recordedHead.lastSeq }} / {{ verifyResult.recordedHead.recordCount }} 条）
              </span>
              <ul v-if="verifyResult.failures.length">
                <li v-for="(f, idx) in verifyResult.failures" :key="idx">
                  <code>{{ f.type }}</code> seq={{ f.seq ?? '—' }}：{{ f.detail }}
                </li>
              </ul>
            </div>

            <div v-loading="auditLoading" class="audit-list">
              <div v-if="!auditLoading && audits.length === 0" class="empty">暂无审计记录。</div>
              <article v-for="a in audits" :key="a.seq" class="audit-item">
                <div class="audit-line">
                  <span class="seq">#{{ a.seq }}</span>
                  <span class="action-chip">{{ a.action }}</span>
                  <span class="result-chip">{{ a.result }}</span>
                  <span class="audit-time">{{ fmt(a.eventTimeUtc) }}</span>
                </div>
                <p class="audit-detail">{{ a.detail || '（无明细）' }}</p>
                <div class="audit-meta">
                  <span>操作者 {{ a.actorId }}</span>
                  <span v-if="a.reviewerId">复核人 {{ a.reviewerId }}</span>
                  <span v-if="a.targetUserId">目标 {{ a.targetUserId }}</span>
                  <span v-if="a.role">角色 {{ a.role }}</span>
                  <span title="前一条哈希">prev {{ shortHash(a.prevHash) }}</span>
                  <span title="本条哈希">hash {{ shortHash(a.hash) }}</span>
                </div>
              </article>
            </div>
          </section>
        </template>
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

.admin-inner { max-width: 1040px; margin: 0 auto; }
.back-row { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 20px; }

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
.head p { margin: 0; max-width: 820px; color: var(--at-text-secondary); font-size: 14px; line-height: 1.75; }

.tab-row { display: flex; gap: 8px; margin-bottom: 16px; }

.tab-pill {
  padding: 8px 16px;
  border: 1px solid var(--at-border-soft);
  border-radius: 999px;
  background: #ffffff;
  color: var(--at-text-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
}

.tab-pill.active { border-color: var(--at-text); background: var(--at-text); color: #ffffff; }

.card,
.invite-card {
  padding: 22px;
  margin-bottom: 16px;
  border: 1px solid var(--at-border-soft);
  border-radius: 20px;
  background: #ffffff;
}

.card-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 14px; margin-bottom: 14px; }
.card-head h2 { margin: 0 0 5px; font-size: 18px; }
.card-head p { margin: 0; color: var(--at-text-secondary); font-size: 12.5px; line-height: 1.65; }

.form-grid { display: grid; gap: 12px; }
.form-grid-4 { grid-template-columns: 1fr 1.2fr 1.3fr; margin-bottom: 10px; }
.form-grid label { display: flex; flex-direction: column; gap: 6px; }
.form-grid label.wide { grid-column: 1 / -1; }
.form-grid label span { color: var(--at-text-secondary); font-size: 12px; font-weight: 600; }

.form-grid input,
.form-grid select,
.verify-row input {
  width: 100%;
  box-sizing: border-box;
  padding: 10px 12px;
  border: 1px solid var(--at-border-soft);
  border-radius: 12px;
  background: var(--at-surface-soft);
  color: var(--at-text);
  font-size: 13px;
  outline: none;
}

.form-grid input:focus,
.form-grid select:focus,
.verify-row input:focus { border-color: var(--at-primary); background: #ffffff; }
.form-grid input:disabled { color: var(--at-text-muted); }

.hint { margin: 8px 0 14px; color: var(--at-text-muted); font-size: 12px; line-height: 1.65; }

.invite-card { border-color: #f0d59a; background: #fffaf0; }
.invite-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; }
.invite-head h2 { margin: 6px 0 0; font-size: 18px; }

.invite-tag {
  display: inline-block;
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--at-text);
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
}

.invite-card p { margin: 10px 0 14px; color: var(--at-text-secondary); font-size: 13px; line-height: 1.7; }

.invite-code-row { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.invite-code-row code {
  flex: 1;
  min-width: 220px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #ffffff;
  border: 1px dashed #d9b76f;
  color: var(--at-text);
  font-size: 12.5px;
  word-break: break-all;
}

.dismiss {
  border: none;
  background: transparent;
  color: var(--at-text-secondary);
  font-size: 12px;
  cursor: pointer;
  text-decoration: underline;
}

.filter-row { display: flex; flex-wrap: wrap; gap: 7px; margin-bottom: 14px; }

.filter-pill {
  padding: 5px 12px;
  border: 1px solid var(--at-border-soft);
  border-radius: 999px;
  background: #ffffff;
  color: var(--at-text-secondary);
  font-size: 12px;
  cursor: pointer;
}

.filter-pill.active { border-color: var(--at-text); background: var(--at-text); color: #ffffff; }

.request-list,
.audit-list { display: flex; flex-direction: column; gap: 10px; min-height: 80px; }

.request-card { padding: 16px; border: 1px solid var(--at-border-soft); border-radius: 16px; background: var(--at-surface-soft); }
.request-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 7px; }

.action-chip,
.role-chip,
.status-chip,
.result-chip {
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
}

.action-chip { background: var(--at-text); color: #ffffff; }
.role-chip { background: var(--at-primary-light); color: var(--at-primary); }
.status-chip { background: #fff0d6; color: #805a17; }
.status-chip.status-completed { background: #e9f6ee; color: var(--at-success); }
.status-chip.status-rejected,
.status-chip.status-expired { background: var(--at-error-soft); color: var(--at-error); }
.status-chip.status-approved { background: #e8f1fb; color: #1d4f91; }
.result-chip { background: #e9f6ee; color: var(--at-success); }

.block-note { color: #805a17; font-size: 11.5px; }
.request-time { margin-left: auto; color: var(--at-text-muted); font-size: 11px; }
.request-card h3 { margin: 10px 0 8px; font-size: 17px; }
.request-card h3 small { margin-left: 6px; color: var(--at-text-muted); font-size: 12px; font-weight: 400; }
.request-info { display: flex; flex-wrap: wrap; gap: 8px 18px; color: var(--at-text-secondary); font-size: 12px; line-height: 1.6; }
.request-actions { display: flex; gap: 8px; margin-top: 12px; }

.pager { display: flex; justify-content: center; margin-top: 18px; }

.empty { padding: 28px 16px; text-align: center; color: var(--at-text-muted); font-size: 13px; }

.verify-row { display: flex; gap: 8px; }
.verify-row input { flex: 1; }

.verify-result {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 14px;
  padding: 14px;
  border-radius: 14px;
  font-size: 12.5px;
  line-height: 1.6;
}

.verify-result.ok { background: #e9f6ee; color: #1d5e3a; }
.verify-result.bad { background: var(--at-error-soft); color: var(--at-error); }
.verify-result ul { margin: 4px 0 0; padding-left: 18px; }
.hash-line code { word-break: break-all; font-size: 11px; }

.audit-item { padding: 14px 16px; border: 1px solid var(--at-border-soft); border-radius: 14px; background: var(--at-surface-soft); }
.audit-line { display: flex; flex-wrap: wrap; align-items: center; gap: 7px; }
.seq { color: var(--at-text-muted); font-size: 12px; font-weight: 600; }
.audit-time { margin-left: auto; color: var(--at-text-muted); font-size: 11px; }
.audit-detail { margin: 8px 0; color: var(--at-text); font-size: 13px; line-height: 1.65; white-space: pre-wrap; word-break: break-word; }
.audit-meta { display: flex; flex-wrap: wrap; gap: 5px 14px; color: var(--at-text-muted); font-size: 11px; }

.no-access {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 58px 20px;
  border: 1px solid var(--at-border-soft);
  border-radius: 24px;
  background: var(--at-surface-soft);
  text-align: center;
}

.no-access-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 66px;
  height: 66px;
  margin-bottom: 16px;
  border-radius: 50%;
  background: var(--at-primary-light);
  color: var(--at-primary);
}

.no-access h1 { margin: 0 0 8px; font-size: 21px; }
.no-access p { margin: 0 0 18px; max-width: 560px; color: var(--at-text-secondary); font-size: 13px; line-height: 1.7; }

@media (max-width: 760px) {
  .admin-page { padding: 16px 14px 48px; }
  .head h1 { font-size: 27px; }
  .form-grid-4 { grid-template-columns: 1fr; }
  .verify-row { flex-direction: column; }
  .request-time { width: 100%; margin-left: 0; }
}
</style>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { communityApi } from '@/api'
import type { CommunityAppealAdminVO, CommunityReportAdminVO, ModerationAuditLogVO, PendingCommentVO } from '@/api/types'
import { useUserStore } from '@/store/user'
import AppIcon from '@/components/AppIcon.vue'
import { formatCommunityTime } from '@/utils/community'
import {
  appealStatusClass,
  appealStatusLabel,
  moderationActionLabel,
  moderationHitText,
  moderationTargetLabel,
  reportDecisionLabel,
  reportReasonLabel,
  reportRiskClass,
  reportRiskLabel,
  reportStatusClass,
  reportStatusLabel,
} from '@/utils/moderation'

type Tab = 'reports' | 'appeals' | 'comments' | 'audit'
type ReportDecision = 'DISMISS' | 'REMOVE_COMMENT' | 'TAKEDOWN_ARTICLE'
type AppealDecision = 'UPHOLD' | 'OVERTURN'

const router = useRouter()
const userStore = useUserStore()
const isReviewer = computed(() =>
  ['ADMIN', 'COMMUNITY_MODERATOR'].includes((userStore.user?.role || '').toUpperCase()),
)
const tab = ref<Tab>('reports')

const REPORT_FILTERS = [
  { label: '待处理', value: 'PENDING' },
  { label: '已处理', value: 'RESOLVED' },
  { label: '不受理', value: 'DISMISSED' },
  { label: '全部', value: 'ALL' },
]
const APPEAL_FILTERS = [
  { label: '待复核', value: 'PENDING_REVIEW' },
  { label: '维持原处置', value: 'UPHELD' },
  { label: '撤销并恢复', value: 'OVERTURNED' },
  { label: '全部', value: 'ALL' },
]
const AUDIT_ACTION_OPTIONS = [
  { label: '文章通过', value: 'ARTICLE_APPROVE' },
  { label: '文章驳回', value: 'ARTICLE_REJECT' },
  { label: '文章下架', value: 'ARTICLE_TAKEDOWN' },
  { label: '文章恢复', value: 'ARTICLE_RESTORE' },
  { label: '评论通过', value: 'COMMENT_APPROVE' },
  { label: '评论删除', value: 'COMMENT_REMOVE' },
  { label: '评论恢复', value: 'COMMENT_RESTORE' },
  { label: '举报不受理', value: 'REPORT_DISMISS' },
  { label: '举报处置', value: 'REPORT_RESOLVE' },
  { label: '申诉复核', value: 'APPEAL_REVIEW' },
]

const reports = ref<CommunityReportAdminVO[]>([])
const reportTotal = ref(0)
const reportPage = ref(1)
const reportSize = 10
const reportFilter = ref('PENDING')
const reportsLoading = ref(false)
const actingReportId = ref<string | null>(null)

const appeals = ref<CommunityAppealAdminVO[]>([])
const appealTotal = ref(0)
const appealPage = ref(1)
const appealSize = 10
const appealFilter = ref('PENDING_REVIEW')
const appealsLoading = ref(false)
const actingAppealId = ref<string | null>(null)

const pendingComments = ref<PendingCommentVO[]>([])
const pendingTotal = ref(0)
const pendingPage = ref(1)
const pendingSize = 10
const pendingLoading = ref(false)
const actingCommentId = ref<string | null>(null)

const audits = ref<ModerationAuditLogVO[]>([])
const auditTotal = ref(0)
const auditPage = ref(1)
const auditSize = 15
const auditAction = ref('')
const auditLoading = ref(false)

async function loadReports(): Promise<void> {
  if (!isReviewer.value) return
  reportsLoading.value = true
  try {
    const data = await communityApi.adminReports({
      page: reportPage.value,
      size: reportSize,
      status: reportFilter.value,
    })
    reports.value = data.records
    reportTotal.value = data.total
  } catch {
    reports.value = []
    reportTotal.value = 0
  } finally {
    reportsLoading.value = false
  }
}

async function loadAppeals(): Promise<void> {
  if (!isReviewer.value) return
  appealsLoading.value = true
  try {
    const data = await communityApi.adminAppeals({
      page: appealPage.value,
      size: appealSize,
      status: appealFilter.value,
    })
    appeals.value = data.records
    appealTotal.value = data.total
  } catch {
    appeals.value = []
    appealTotal.value = 0
  } finally {
    appealsLoading.value = false
  }
}

async function loadPendingComments(): Promise<void> {
  if (!isReviewer.value) return
  pendingLoading.value = true
  try {
    const data = await communityApi.pendingComments({ page: pendingPage.value, size: pendingSize })
    pendingComments.value = data.records
    pendingTotal.value = data.total
  } catch {
    pendingComments.value = []
    pendingTotal.value = 0
  } finally {
    pendingLoading.value = false
  }
}

async function loadAudit(): Promise<void> {
  if (!isReviewer.value) return
  auditLoading.value = true
  try {
    const data = await communityApi.moderationAudit({
      page: auditPage.value,
      size: auditSize,
      action: auditAction.value || undefined,
    })
    audits.value = data.records
    auditTotal.value = data.total
  } catch {
    audits.value = []
    auditTotal.value = 0
  } finally {
    auditLoading.value = false
  }
}

function changeTab(next: Tab): void {
  if (tab.value === next) return
  tab.value = next
  if (next === 'reports') void loadReports()
  else if (next === 'appeals') void loadAppeals()
  else if (next === 'comments') void loadPendingComments()
  else void loadAudit()
}

function setReportFilter(value: string): void {
  if (reportFilter.value === value) return
  reportFilter.value = value
  reportPage.value = 1
  void loadReports()
}

function setAppealFilter(value: string): void {
  if (appealFilter.value === value) return
  appealFilter.value = value
  appealPage.value = 1
  void loadAppeals()
}

function changeReportPage(value: number): void {
  reportPage.value = value
  void loadReports()
}

function changeAppealPage(value: number): void {
  appealPage.value = value
  void loadAppeals()
}

function changeAuditPage(value: number): void {
  auditPage.value = value
  void loadAudit()
}

function changePendingPage(value: number): void {
  pendingPage.value = value
  void loadPendingComments()
}

function changeAuditAction(): void {
  auditPage.value = 1
  void loadAudit()
}

function openArticle(report: CommunityReportAdminVO): void {
  if (report.articleId) router.push(`/community/articles/${report.articleId}`)
}

async function promptRequired(
  title: string,
  message: string,
  placeholder: string,
  confirmButtonText: string,
): Promise<string | null> {
  try {
    const result = await ElMessageBox.prompt(message, title, {
      confirmButtonText,
      cancelButtonText: '取消',
      inputType: 'textarea',
      inputPlaceholder: placeholder,
      inputValidator: (value: string) => (value && value.trim().length > 0 ? true : '请填写说明（必填）'),
    })
    return String(result.value || '').trim()
  } catch {
    return null
  }
}

function reportPrompt(decision: ReportDecision): { title: string; message: string; placeholder: string; confirm: string } {
  if (decision === 'DISMISS') {
    return {
      title: '不受理举报',
      message: '请填写不受理理由（必填），举报人会看到处理结果。',
      placeholder: '例如：经核查内容未违反社区规范',
      confirm: '确认不受理',
    }
  }
  if (decision === 'REMOVE_COMMENT') {
    return {
      title: '删除被举报评论',
      message: '删除后评论不再展示，评论作者可在 7 天内申诉。请填写处置原因（必填）。',
      placeholder: '例如：包含广告导流或人身攻击',
      confirm: '删除评论',
    }
  }
  return {
    title: '下架被举报文章',
    message: '下架后文章不再公开，作者可在 7 天内申诉。请填写处置原因（必填）。',
    placeholder: '例如：内容含有不实信息或站外交易诱导',
    confirm: '下架文章',
  }
}

async function resolveReport(report: CommunityReportAdminVO, decision: ReportDecision): Promise<void> {
  const copy = reportPrompt(decision)
  const note = await promptRequired(copy.title, copy.message, copy.placeholder, copy.confirm)
  if (!note) return
  actingReportId.value = report.id
  try {
    await communityApi.resolveReport(report.id, { decision, note })
    ElMessage.success(decision === 'DISMISS' ? '已不受理' : '已处置并记录')
    await loadReports()
  } catch {
    // 拦截器统一提示（已被其他审核员处理等）
  } finally {
    actingReportId.value = null
  }
}

async function reviewAppeal(appeal: CommunityAppealAdminVO, decision: AppealDecision): Promise<void> {
  const note = await promptRequired(
    decision === 'UPHOLD' ? '维持原处置' : '撤销并恢复展示',
    decision === 'UPHOLD'
      ? '维持后内容保持不可见。请填写复核说明（必填），申诉人会看到结果。'
      : '撤销后将恢复展示（文章恢复已发布 / 评论恢复可见）。请填写复核说明（必填）。',
    decision === 'UPHOLD' ? '例如：经复核，原处置依据充分' : '例如：原处置误判，内容未违反规范',
    decision === 'UPHOLD' ? '确认维持' : '确认撤销并恢复',
  )
  if (!note) return
  actingAppealId.value = appeal.id
  try {
    await communityApi.reviewAppeal(appeal.id, { decision, note })
    ElMessage.success(decision === 'UPHOLD' ? '已维持原处置' : '已撤销并恢复展示')
    await loadAppeals()
  } catch {
    // 拦截器统一提示（内容状态不可恢复等）
  } finally {
    actingAppealId.value = null
  }
}

async function approveComment(comment: PendingCommentVO): Promise<void> {
  try {
    await ElMessageBox.confirm(
      '通过后评论将立即公开，并计入文章评论数。辅助命中不等同于违规，请结合内容人工判断。',
      '通过待审评论',
      { type: 'info', confirmButtonText: '通过并发布', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  actingCommentId.value = comment.id
  try {
    await communityApi.reviewComment(comment.id, { decision: 'APPROVE' })
    ElMessage.success('已通过并发布评论')
    await loadPendingComments()
  } catch {
    // 拦截器统一提示（已被其他审核员复核等）
  } finally {
    actingCommentId.value = null
  }
}

async function rejectComment(comment: PendingCommentVO): Promise<void> {
  const note = await promptRequired(
    '驳回并隐藏评论',
    '驳回后评论不公开，评论作者可在 7 天内申诉。请填写驳回原因（必填）。',
    '例如：评论包含站外导流或联系方式',
    '驳回评论',
  )
  if (!note) return
  actingCommentId.value = comment.id
  try {
    await communityApi.reviewComment(comment.id, { decision: 'REJECT', note })
    ElMessage.success('已驳回并隐藏评论')
    await loadPendingComments()
  } catch {
    // 拦截器统一提示
  } finally {
    actingCommentId.value = null
  }
}

watch(
  isReviewer,
  (allowed) => {
    if (allowed) void loadReports()
  },
  { immediate: true },
)
</script>

<template>
  <div class="moderation-page">
    <div class="page-inner">
      <button type="button" class="back" @click="router.push('/community/admin')">
        <AppIcon name="arrow-left" :size="15" />返回审核台
      </button>

      <div v-if="!isReviewer" class="no-access">
        <span class="no-access-icon"><AppIcon name="shield" :size="28" /></span>
        <h1>需要审核权限</h1>
        <p>举报与申诉处理台只对社区审核员与管理员开放。</p>
        <el-button type="primary" round @click="router.push('/community')">返回社区</el-button>
      </div>

      <template v-else>
        <header class="page-head">
          <div>
            <span class="eyebrow">TRUST &amp; SAFETY</span>
            <h1>举报与申诉处理台</h1>
            <p>人工处理举报与申诉。涉及本人内容或本人经手处置的案件必须回避；所有处置写入只追加的审核记录。</p>
          </div>
          <div class="head-links">
            <el-button round size="small" @click="router.push('/community/admin')">文章审核</el-button>
            <el-button v-if="(userStore.user?.role || '').toUpperCase() === 'ADMIN'" round size="small" @click="router.push('/community/admin/governance')">治理与审计</el-button>
          </div>
        </header>

        <div class="tabs">
          <button type="button" class="tab-btn" :class="{ active: tab === 'reports' }" @click="changeTab('reports')">举报队列</button>
          <button type="button" class="tab-btn" :class="{ active: tab === 'appeals' }" @click="changeTab('appeals')">申诉复核</button>
          <button type="button" class="tab-btn" :class="{ active: tab === 'comments' }" @click="changeTab('comments')">评论复核</button>
          <button type="button" class="tab-btn" :class="{ active: tab === 'audit' }" @click="changeTab('audit')">审核记录</button>
        </div>

        <!-- 举报队列 -->
        <template v-if="tab === 'reports'">
          <div class="filter-row">
            <button v-for="f in REPORT_FILTERS" :key="f.value" type="button" class="filter-pill" :class="{ active: reportFilter === f.value }" @click="setReportFilter(f.value)">
              {{ f.label }}
            </button>
            <span class="count-note">共 {{ reportTotal }} 条</span>
          </div>
          <div v-loading="reportsLoading" class="list-wrap">
            <div v-if="!reportsLoading && reports.length === 0" class="empty-box">
              <span class="empty-icon"><AppIcon name="check-circle" :size="28" /></span>
              <h2>当前没有需要处理的举报</h2>
              <p>换个状态筛选，或等待用户提交新的举报。</p>
            </div>
            <div v-else class="card-list">
              <article v-for="r in reports" :key="r.id" class="review-card">
                <div class="review-meta">
                  <span class="category-pill">{{ moderationTargetLabel(r.targetType) }}举报</span>
                  <span class="risk-pill" :class="reportRiskClass(r.riskLevel)">{{ reportRiskLabel(r.riskLevel) }}</span>
                  <span class="status-pill" :class="reportStatusClass(r.status)">{{ reportStatusLabel(r.status) }}</span>
                  <span class="meta-time">举报于 {{ formatCommunityTime(r.createTime) }}</span>
                </div>
                <h2>{{ r.articleTitle || '内容已删除' }}</h2>
                <p class="target-preview">{{ r.targetPreview || '原内容不可用' }}</p>
                <div class="context-row">
                  <span>内容作者：{{ r.targetAuthorName || '—' }}</span>
                  <span v-if="r.targetType === 'COMMENT'">评论 ID：{{ r.targetId }}</span>
                  <span>内容状态：{{ r.targetStatus || '—' }}</span>
                </div>
                <p class="report-reason">
                  <strong>举报类型：</strong>{{ reportReasonLabel(r.reasonCode) }}
                  <template v-if="r.detail"> · {{ r.detail }}</template>
                </p>
                <p v-if="r.status === 'PENDING' && r.handleBlockedReason" class="own-flag">{{ r.handleBlockedReason }}</p>
                <p v-else-if="r.status === 'PENDING' && !r.targetActionable" class="hint-line">原内容已删除或不可见，只能不受理并说明理由。</p>
                <div v-if="r.status !== 'PENDING'" class="handled-box">
                  <span class="handled-badge">{{ reportDecisionLabel(r.decision) }}</span>
                  <span v-if="r.resolution">{{ r.resolution }}</span>
                  <span v-if="r.handledByName">处理人：{{ r.handledByName }}</span>
                  <span v-if="r.handledAt">{{ formatCommunityTime(r.handledAt) }}</span>
                </div>
                <div class="review-actions">
                  <el-button v-if="r.articleId" round size="small" @click="openArticle(r)">查看原文</el-button>
                  <template v-if="r.status === 'PENDING'">
                    <el-button
                      round
                      size="small"
                      :loading="actingReportId === r.id"
                      :disabled="!!r.handleBlockedReason"
                      @click="resolveReport(r, 'DISMISS')"
                    >不受理</el-button>
                    <el-button
                      v-if="r.targetType === 'COMMENT'"
                      type="primary"
                      round
                      size="small"
                      :loading="actingReportId === r.id"
                      :disabled="!!r.handleBlockedReason || !r.targetActionable"
                      @click="resolveReport(r, 'REMOVE_COMMENT')"
                    >删除评论</el-button>
                    <el-button
                      v-if="r.targetType === 'ARTICLE'"
                      type="primary"
                      round
                      size="small"
                      :loading="actingReportId === r.id"
                      :disabled="!!r.handleBlockedReason || !r.targetActionable"
                      @click="resolveReport(r, 'TAKEDOWN_ARTICLE')"
                    >下架文章</el-button>
                  </template>
                </div>
              </article>
            </div>
            <div v-if="reportTotal > reportSize" class="pager">
              <el-pagination layout="prev, pager, next" :current-page="reportPage" :page-size="reportSize" :total="reportTotal" @current-change="changeReportPage" />
            </div>
          </div>
        </template>

        <!-- 申诉复核 -->
        <template v-else-if="tab === 'appeals'">
          <div class="filter-row">
            <button v-for="f in APPEAL_FILTERS" :key="f.value" type="button" class="filter-pill" :class="{ active: appealFilter === f.value }" @click="setAppealFilter(f.value)">
              {{ f.label }}
            </button>
            <span class="count-note">共 {{ appealTotal }} 条</span>
          </div>
          <div v-loading="appealsLoading" class="list-wrap">
            <div v-if="!appealsLoading && appeals.length === 0" class="empty-box">
              <span class="empty-icon"><AppIcon name="check-circle" :size="28" /></span>
              <h2>当前没有需要复核的申诉</h2>
              <p>换个状态筛选，或等待被处置作者提交申诉。</p>
            </div>
            <div v-else class="card-list">
              <article v-for="a in appeals" :key="a.id" class="review-card">
                <div class="review-meta">
                  <span class="status-pill" :class="appealStatusClass(a.status)">{{ appealStatusLabel(a.status) }}</span>
                  <span class="category-pill">{{ moderationActionLabel(a.actionType) }}</span>
                  <span class="meta-time">申诉于 {{ formatCommunityTime(a.createTime) }}</span>
                </div>
                <h2>{{ a.articleTitle || '内容已删除' }}</h2>
                <p class="target-preview">{{ a.targetPreview || '原内容不可用' }}</p>
                <div class="context-row">
                  <span>申诉人：{{ a.appellantName || '—' }}</span>
                  <span>原处置人：{{ a.actionActorName || '—' }}</span>
                  <span>原处置原因：{{ a.actionReason || '—' }}</span>
                  <span v-if="a.appealDeadline">申诉截止：{{ formatCommunityTime(a.appealDeadline) }}</span>
                </div>
                <p class="report-reason"><strong>申诉说明：</strong>{{ a.reason }}</p>
                <p v-if="a.status === 'PENDING_REVIEW' && a.reviewBlockedReason" class="own-flag">{{ a.reviewBlockedReason }}</p>
                <div v-if="a.status !== 'PENDING_REVIEW'" class="handled-box">
                  <span class="handled-badge">{{ appealStatusLabel(a.status) }}</span>
                  <span v-if="a.reviewNote">{{ a.reviewNote }}</span>
                  <span v-if="a.reviewerName">复核人：{{ a.reviewerName }}</span>
                  <span v-if="a.reviewedAt">{{ formatCommunityTime(a.reviewedAt) }}</span>
                </div>
                <div v-if="a.status === 'PENDING_REVIEW'" class="review-actions">
                  <el-button
                    round
                    size="small"
                    :loading="actingAppealId === a.id"
                    :disabled="!a.canReview"
                    @click="reviewAppeal(a, 'UPHOLD')"
                  >维持原处置</el-button>
                  <el-button
                    type="primary"
                    round
                    size="small"
                    :loading="actingAppealId === a.id"
                    :disabled="!a.canReview"
                    @click="reviewAppeal(a, 'OVERTURN')"
                  >撤销并恢复展示</el-button>
                </div>
              </article>
            </div>
            <div v-if="appealTotal > appealSize" class="pager">
              <el-pagination layout="prev, pager, next" :current-page="appealPage" :page-size="appealSize" :total="appealTotal" @current-change="changeAppealPage" />
            </div>
          </div>
        </template>

        <!-- 评论复核（S2-4） -->
        <template v-else-if="tab === 'comments'">
          <div class="filter-row">
            <span class="count-note" style="margin-left: 0">待人工复核评论（按提交时间从旧到新）</span>
            <span class="count-note">共 {{ pendingTotal }} 条</span>
          </div>
          <div v-loading="pendingLoading" class="list-wrap">
            <div v-if="!pendingLoading && pendingComments.length === 0" class="empty-box">
              <span class="empty-icon"><AppIcon name="check-circle" :size="28" /></span>
              <h2>没有待人工复核的评论</h2>
              <p>命中高置信度规则的评论会出现在这里，等待审核员人工通过或驳回。</p>
            </div>
            <div v-else class="card-list">
              <article v-for="c in pendingComments" :key="c.id" class="review-card">
                <div class="review-meta">
                  <span class="category-pill">待审评论</span>
                  <span class="risk-pill" :class="reportRiskClass(c.riskLevel)">{{ reportRiskLabel(c.riskLevel) }}</span>
                  <span class="status-pill pending">待人工复核</span>
                  <span class="meta-time">提交于 {{ formatCommunityTime(c.createTime) }}</span>
                </div>
                <h2>{{ c.articleTitle || '文章已删除或不存在' }}</h2>
                <p class="comment-content">{{ c.content }}</p>
                <div class="context-row">
                  <span>评论作者：{{ c.authorName || '—' }}</span>
                  <span v-if="c.ruleVersion">规则版本：{{ c.ruleVersion }}</span>
                  <span v-if="c.hits?.length">命中 {{ c.hits.length }} 条</span>
                </div>
                <div v-if="c.hits?.length" class="hit-list">
                  <span class="hit-title">辅助命中（不构成最终处置）</span>
                  <ul>
                    <li v-for="(h, idx) in c.hits" :key="`${h.code}-${idx}`">{{ moderationHitText(h) }}</li>
                  </ul>
                </div>
                <p v-if="c.reviewBlockedReason" class="own-flag">{{ c.reviewBlockedReason }}</p>
                <div class="review-actions">
                  <el-button
                    round
                    size="small"
                    :loading="actingCommentId === c.id"
                    :disabled="!c.canReview"
                    @click="approveComment(c)"
                  >通过并发布</el-button>
                  <el-button
                    type="danger"
                    plain
                    round
                    size="small"
                    :loading="actingCommentId === c.id"
                    :disabled="!c.canReview"
                    @click="rejectComment(c)"
                  >驳回并隐藏</el-button>
                </div>
              </article>
            </div>
            <div v-if="pendingTotal > pendingSize" class="pager">
              <el-pagination layout="prev, pager, next" :current-page="pendingPage" :page-size="pendingSize" :total="pendingTotal" @current-change="changePendingPage" />
            </div>
          </div>
        </template>

        <!-- 审核记录 -->
        <template v-else>
          <div class="filter-row">
            <el-select v-model="auditAction" placeholder="全部动作" clearable size="small" style="width: 170px" @change="changeAuditAction">
              <el-option v-for="opt in AUDIT_ACTION_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
            </el-select>
            <span class="count-note">共 {{ auditTotal }} 条 · 只追加，不允许修改或删除</span>
          </div>
          <div v-loading="auditLoading" class="audit-wrap">
            <el-table :data="audits" stripe size="small" empty-text="暂无审核记录">
              <el-table-column label="时间" min-width="140">
                <template #default="{ row }">{{ formatCommunityTime(row.createTime) }}</template>
              </el-table-column>
              <el-table-column label="操作人" min-width="100">
                <template #default="{ row }">{{ row.actorName || row.actorId }}</template>
              </el-table-column>
              <el-table-column label="动作" min-width="110">
                <template #default="{ row }">{{ moderationActionLabel(row.action) }}</template>
              </el-table-column>
              <el-table-column label="对象" min-width="150">
                <template #default="{ row }">
                  {{ moderationTargetLabel(row.targetType) }} #{{ row.targetId }}
                  <span v-if="row.targetUserName" class="table-sub">· {{ row.targetUserName }}</span>
                </template>
              </el-table-column>
              <el-table-column label="原因/说明" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">
                  <span>{{ row.reason || '—' }}</span>
                  <span v-if="row.detail" class="table-sub"> · {{ row.detail }}</span>
                </template>
              </el-table-column>
              <el-table-column label="状态变化" min-width="150">
                <template #default="{ row }">
                  {{ row.beforeStatus || '—' }} → {{ row.afterStatus || '—' }}
                </template>
              </el-table-column>
            </el-table>
            <div v-if="auditTotal > auditSize" class="pager">
              <el-pagination layout="prev, pager, next" :current-page="auditPage" :page-size="auditSize" :total="auditTotal" @current-change="changeAuditPage" />
            </div>
          </div>
        </template>
      </template>
    </div>
  </div>
</template>

<style scoped>
.moderation-page {
  height: 100%;
  overflow-y: auto;
  padding: 28px 32px 64px;
  background: var(--at-canvas);
}
.page-inner { max-width: 1040px; margin: 0 auto; }
.back {
  display: inline-flex; align-items: center; gap: 6px; margin-bottom: 20px; padding: 8px 14px;
  border: none; border-radius: 999px; background: var(--at-surface-soft); color: var(--at-text);
  font-size: 13px; font-weight: 500; cursor: pointer;
}
.back:hover { background: #ffffff; color: var(--at-primary); box-shadow: var(--at-shadow); }
.page-head { display: flex; align-items: flex-end; justify-content: space-between; flex-wrap: wrap; gap: 16px; margin-bottom: 22px; }
.eyebrow { display: block; margin-bottom: 8px; color: var(--at-primary); font-size: 11px; font-weight: 700; letter-spacing: 0.16em; }
.page-head h1 { margin: 0 0 8px; color: var(--at-text); font-size: 32px; font-weight: 700; letter-spacing: -0.7px; }
.page-head p { max-width: 680px; margin: 0; color: var(--at-text-secondary); font-size: 14px; line-height: 1.7; }
.head-links { display: flex; flex-wrap: wrap; gap: 8px; }
.tabs { display: flex; gap: 8px; margin-bottom: 20px; }
.tab-btn {
  padding: 8px 18px; border: 1px solid var(--at-border-soft); border-radius: 999px; background: #ffffff;
  color: var(--at-text-secondary); font-size: 13px; font-weight: 500; cursor: pointer;
}
.tab-btn:hover { border-color: var(--at-text); color: var(--at-text); }
.tab-btn.active { border-color: var(--at-text); background: var(--at-text); color: #ffffff; }
.filter-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-bottom: 18px; }
.filter-pill { padding: 7px 15px; border: 1px solid var(--at-border-soft); border-radius: 999px; background: #ffffff; color: var(--at-text-secondary); font-size: 12.5px; font-weight: 500; cursor: pointer; }
.filter-pill:hover { border-color: var(--at-text); color: var(--at-text); }
.filter-pill.active { border-color: var(--at-text); background: var(--at-text); color: #ffffff; }
.count-note { margin-left: auto; color: var(--at-text-muted); font-size: 11.5px; }
.list-wrap { min-height: 220px; }
.card-list { display: flex; flex-direction: column; gap: 14px; }
.review-card { padding: 20px 22px; border: 1px solid var(--at-border-soft); border-radius: 20px; background: #ffffff; }
.review-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.category-pill, .status-pill, .risk-pill, .handled-badge { padding: 4px 10px; border-radius: 999px; font-size: 11px; font-weight: 600; }
.category-pill { background: var(--at-primary-light); color: var(--at-primary); }
.status-pill { background: var(--at-surface-strong); color: var(--at-text-secondary); }
.status-pill.pending, .status-pill.pending_review { background: #fff3dd; color: #805a17; }
.status-pill.resolved, .status-pill.upheld { background: #e9f6ee; color: var(--at-success); }
.status-pill.overturned { background: var(--at-primary-light); color: var(--at-primary); }
.status-pill.dismissed { background: var(--at-surface-strong); color: var(--at-text-muted); }
.risk-pill.high { background: var(--at-error-soft); color: var(--at-error); }
.risk-pill.medium { background: #fff3dd; color: #805a17; }
.risk-pill.low { background: var(--at-surface-strong); color: var(--at-text-secondary); }
.meta-time { margin-left: auto; color: var(--at-text-muted); font-size: 11.5px; }
.review-card h2 { margin: 12px 0 8px; color: var(--at-text); font-size: 19px; font-weight: 600; line-height: 1.4; }
.target-preview { margin: 0 0 10px; padding: 10px 12px; border-radius: 12px; background: var(--at-surface-soft); color: var(--at-body); font-size: 12.5px; line-height: 1.65; white-space: pre-wrap; word-break: break-word; }
.context-row { display: flex; flex-wrap: wrap; gap: 6px 16px; color: var(--at-text-muted); font-size: 11.5px; line-height: 1.6; }
.report-reason { margin: 10px 0 0; color: var(--at-text-secondary); font-size: 12.5px; line-height: 1.7; white-space: pre-wrap; word-break: break-word; }
.report-reason strong { color: var(--at-text); }
.own-flag { display: inline-block; margin: 10px 0 0; padding: 5px 10px; border-radius: 999px; background: var(--at-surface-strong); color: var(--at-text-secondary); font-size: 11.5px; font-weight: 500; }
.hint-line { margin: 10px 0 0; color: var(--at-text-muted); font-size: 11.5px; }
.handled-box { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 12px; margin-top: 12px; padding: 10px 12px; border-radius: 12px; background: var(--at-surface-soft); color: var(--at-text-secondary); font-size: 12px; line-height: 1.6; }
.handled-badge { background: #e9f6ee; color: var(--at-success); }
.review-actions { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 6px; margin-top: 14px; padding-top: 12px; border-top: 1px solid var(--at-border-soft); }
.empty-box, .no-access { display: flex; flex-direction: column; align-items: center; padding: 58px 20px; border: 1px solid var(--at-border-soft); border-radius: 24px; background: var(--at-surface-soft); text-align: center; }
.empty-icon, .no-access-icon { display: inline-flex; align-items: center; justify-content: center; width: 64px; height: 64px; margin-bottom: 14px; border-radius: 50%; background: var(--at-primary-light); color: var(--at-primary); }
.empty-box h2, .no-access h1 { margin: 0 0 8px; color: var(--at-text); font-size: 20px; font-weight: 600; }
.empty-box p, .no-access p { margin: 0 0 16px; color: var(--at-text-secondary); font-size: 13px; line-height: 1.7; }
.pager { display: flex; justify-content: center; margin-top: 22px; }
.audit-wrap { min-height: 200px; }

.comment-content {
  margin: 0 0 12px;
  padding: 12px 14px;
  border: 1px solid var(--at-border-soft);
  border-radius: 14px;
  background: var(--at-surface-soft);
  color: var(--at-text);
  font-size: 13.5px;
  line-height: 1.75;
  white-space: pre-wrap;
  word-break: break-word;
}

.hit-list {
  margin-top: 10px;
  padding: 10px 12px;
  border: 1px solid var(--at-warn-border);
  border-radius: 12px;
  background: var(--at-warn-bg);
  color: var(--at-warn-text);
  font-size: 12px;
  line-height: 1.65;
}

.hit-title { display: block; margin-bottom: 4px; font-weight: 600; }
.hit-list ul { margin: 0; padding-left: 18px; }
.hit-list li { margin: 2px 0; word-break: break-word; }
.audit-wrap :deep(.el-table) { border-radius: 16px; overflow: hidden; font-size: 12px; }
.table-sub { color: var(--at-text-muted); font-size: 11px; }
@media (max-width: 700px) {
  .moderation-page { padding: 16px 14px 48px; }
  .page-head h1 { font-size: 27px; }
  .review-card { padding: 16px 14px; border-radius: 18px; }
  .meta-time { width: 100%; margin-left: 0; }
  .count-note { width: 100%; margin-left: 0; }
}
</style>

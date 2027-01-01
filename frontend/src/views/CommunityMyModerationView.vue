<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { communityApi } from '@/api'
import type { CommunityAppealVO, CommunityModerationActionVO, CommunityReportVO } from '@/api/types'
import AppIcon from '@/components/AppIcon.vue'
import { formatCommunityTime } from '@/utils/community'
import {
  appealDeadlineText,
  appealStatusClass,
  appealStatusLabel,
  moderationActionLabel,
  moderationTargetLabel,
  reportDecisionLabel,
  reportReasonLabel,
  reportRiskClass,
  reportRiskLabel,
  reportStatusClass,
  reportStatusLabel,
} from '@/utils/moderation'

type Tab = 'appeals' | 'reports'

const router = useRouter()
const tab = ref<Tab>('appeals')

const eligible = ref<CommunityModerationActionVO[]>([])
const eligibleLoading = ref(false)
const appeals = ref<CommunityAppealVO[]>([])
const appealTotal = ref(0)
const appealPage = ref(1)
const appealSize = 10
const appealLoading = ref(false)
const reports = ref<CommunityReportVO[]>([])
const reportTotal = ref(0)
const reportPage = ref(1)
const reportSize = 10
const reportLoading = ref(false)
const reportFilter = ref('')

const REPORT_FILTERS = [
  { label: '全部', value: '' },
  { label: '待处理', value: 'PENDING' },
  { label: '已处理', value: 'RESOLVED' },
  { label: '不受理', value: 'DISMISSED' },
]

const appealDialogVisible = ref(false)
const selectedAction = ref<CommunityModerationActionVO | null>(null)
const appealReason = ref('')
const submittingAppeal = ref(false)

async function loadEligible(): Promise<void> {
  eligibleLoading.value = true
  try {
    eligible.value = await communityApi.eligibleAppeals()
  } catch {
    eligible.value = []
  } finally {
    eligibleLoading.value = false
  }
}

async function loadAppeals(): Promise<void> {
  appealLoading.value = true
  try {
    const data = await communityApi.myAppeals({ page: appealPage.value, size: appealSize })
    appeals.value = data.records
    appealTotal.value = data.total
  } catch {
    appeals.value = []
    appealTotal.value = 0
  } finally {
    appealLoading.value = false
  }
}

async function loadReports(): Promise<void> {
  reportLoading.value = true
  try {
    const data = await communityApi.myReports({
      page: reportPage.value,
      size: reportSize,
      status: reportFilter.value || undefined,
    })
    reports.value = data.records
    reportTotal.value = data.total
  } catch {
    reports.value = []
    reportTotal.value = 0
  } finally {
    reportLoading.value = false
  }
}

function changeTab(next: Tab): void {
  tab.value = next
  if (next === 'appeals') {
    void loadEligible()
    void loadAppeals()
  } else {
    void loadReports()
  }
}

function setReportFilter(value: string): void {
  if (reportFilter.value === value) return
  reportFilter.value = value
  reportPage.value = 1
  void loadReports()
}

function changeAppealPage(value: number): void {
  appealPage.value = value
  void loadAppeals()
}

function changeReportPage(value: number): void {
  reportPage.value = value
  void loadReports()
}

function openAppeal(action: CommunityModerationActionVO): void {
  selectedAction.value = action
  appealReason.value = ''
  appealDialogVisible.value = true
}

async function submitAppeal(): Promise<void> {
  const action = selectedAction.value
  if (!action || submittingAppeal.value) return
  const reason = appealReason.value.trim()
  if (!reason) {
    ElMessage.warning('请填写申诉说明')
    return
  }
  submittingAppeal.value = true
  try {
    await communityApi.createAppeal({ actionId: action.id, reason })
    ElMessage.success('申诉已提交，等待其他审核员复核')
    appealDialogVisible.value = false
    await Promise.all([loadEligible(), loadAppeals()])
  } catch {
    // 拦截器统一提示（重复/过期等）
  } finally {
    submittingAppeal.value = false
  }
}

onMounted(() => {
  void Promise.all([loadEligible(), loadAppeals(), loadReports()])
})
</script>

<template>
  <div class="my-moderation-page">
    <div class="page-inner">
      <button type="button" class="back" @click="router.push('/community')">
        <AppIcon name="arrow-left" :size="15" />返回社区
      </button>

      <header class="page-head">
        <span class="eyebrow">MY REPORTS &amp; APPEALS</span>
        <h1>举报与申诉</h1>
        <p>查看你提交的举报处理进度；被下架的文章或被删除的评论，作者本人可在 7 天内提交一次申诉。</p>
      </header>

      <div class="tabs">
        <button type="button" class="tab-btn" :class="{ active: tab === 'appeals' }" @click="changeTab('appeals')">
          我的申诉
        </button>
        <button type="button" class="tab-btn" :class="{ active: tab === 'reports' }" @click="changeTab('reports')">
          我的举报
        </button>
      </div>

      <template v-if="tab === 'appeals'">
        <section class="block">
          <div class="block-head">
            <h2>可申诉的处置</h2>
            <span class="block-note">仅显示仍处于被处置状态、未过期且尚未申诉的记录</span>
          </div>
          <div v-loading="eligibleLoading" class="block-body">
            <div v-if="!eligibleLoading && eligible.length === 0" class="empty-soft">
              <AppIcon name="check-circle" :size="20" />
              <span>暂无可申诉的处置。被下架文章或被删除评论的作者会在 7 天内看到申诉入口。</span>
            </div>
            <div v-else class="card-list">
              <article v-for="a in eligible" :key="a.id" class="item-card">
                <div class="item-meta">
                  <span class="pill action">{{ moderationActionLabel(a.actionType) }}</span>
                  <span class="pill">{{ moderationTargetLabel(a.targetType) }}</span>
                  <span class="deadline">{{ appealDeadlineText(a.appealDeadline) }}</span>
                </div>
                <h3>{{ a.articleTitle || '内容已删除' }}</h3>
                <p v-if="a.targetPreview" class="preview">{{ a.targetPreview }}</p>
                <p v-if="a.reason" class="reason">处置原因：{{ a.reason }}</p>
                <div class="item-footer">
                  <span class="time">处置于 {{ formatCommunityTime(a.createTime) }} · 截止 {{ formatCommunityTime(a.appealDeadline) }}</span>
                  <el-button type="primary" round size="small" @click="openAppeal(a)">提交申诉</el-button>
                </div>
              </article>
            </div>
          </div>
        </section>

        <section class="block">
          <div class="block-head">
            <h2>我的申诉记录</h2>
            <span class="block-note">复核期间内容保持不可见；撤销后恢复展示</span>
          </div>
          <div v-loading="appealLoading" class="block-body">
            <div v-if="!appealLoading && appeals.length === 0" class="empty-soft">
              <AppIcon name="file" :size="20" />
              <span>你还没有提交过申诉。</span>
            </div>
            <div v-else class="card-list">
              <article v-for="a in appeals" :key="a.id" class="item-card">
                <div class="item-meta">
                  <span class="pill status" :class="appealStatusClass(a.status)">{{ appealStatusLabel(a.status) }}</span>
                  <span class="pill">{{ moderationActionLabel(a.actionType) }}</span>
                </div>
                <h3>{{ a.articleTitle || '内容已删除' }}</h3>
                <p v-if="a.targetPreview" class="preview">{{ a.targetPreview }}</p>
                <p class="reason">申诉理由：{{ a.reason }}</p>
                <p v-if="a.reviewNote" class="resolution">复核说明：{{ a.reviewNote }}</p>
                <div class="item-footer">
                  <span class="time">提交于 {{ formatCommunityTime(a.createTime) }}<template v-if="a.reviewedAt"> · 复核于 {{ formatCommunityTime(a.reviewedAt) }}</template></span>
                </div>
              </article>
            </div>
            <div v-if="appealTotal > appealSize" class="pager">
              <el-pagination layout="prev, pager, next" :current-page="appealPage" :page-size="appealSize" :total="appealTotal" @current-change="changeAppealPage" />
            </div>
          </div>
        </section>
      </template>

      <template v-else>
        <div class="filter-row">
          <button v-for="f in REPORT_FILTERS" :key="f.value" type="button" class="filter-pill" :class="{ active: reportFilter === f.value }" @click="setReportFilter(f.value)">
            {{ f.label }}
          </button>
        </div>
        <div v-loading="reportLoading" class="block-body">
          <div v-if="!reportLoading && reports.length === 0" class="empty-soft">
            <AppIcon name="flag" :size="20" />
            <span>还没有举报记录。在已发布文章或评论旁点击「举报」即可提交。</span>
          </div>
          <div v-else class="card-list">
            <article v-for="r in reports" :key="r.id" class="item-card">
              <div class="item-meta">
                <span class="pill status" :class="reportStatusClass(r.status)">{{ reportStatusLabel(r.status) }}</span>
                <span class="pill risk" :class="reportRiskClass(r.riskLevel)">{{ reportRiskLabel(r.riskLevel) }}</span>
                <span class="pill">{{ moderationTargetLabel(r.targetType) }} · {{ reportReasonLabel(r.reasonCode) }}</span>
              </div>
              <h3>{{ r.articleTitle || '内容已删除' }}</h3>
              <p v-if="r.targetPreview" class="preview">{{ r.targetPreview }}</p>
              <p v-if="r.detail" class="reason">补充说明：{{ r.detail }}</p>
              <p v-if="r.resolution" class="resolution">处理结果：{{ r.resolution }}<template v-if="r.decision">（{{ reportDecisionLabel(r.decision) }}）</template></p>
              <div class="item-footer">
                <span class="time">提交于 {{ formatCommunityTime(r.createTime) }}<template v-if="r.handledAt"> · 处理于 {{ formatCommunityTime(r.handledAt) }}</template></span>
              </div>
            </article>
          </div>
          <div v-if="reportTotal > reportSize" class="pager">
            <el-pagination layout="prev, pager, next" :current-page="reportPage" :page-size="reportSize" :total="reportTotal" @current-change="changeReportPage" />
          </div>
        </div>
      </template>

      <el-dialog v-model="appealDialogVisible" title="提交申诉" width="540px" align-center append-to-body>
        <div v-if="selectedAction" class="appeal-target">
          <div class="item-meta">
            <span class="pill action">{{ moderationActionLabel(selectedAction.actionType) }}</span>
            <span class="pill">{{ moderationTargetLabel(selectedAction.targetType) }}</span>
          </div>
          <strong>{{ selectedAction.articleTitle || '内容已删除' }}</strong>
          <p v-if="selectedAction.reason" class="reason">处置原因：{{ selectedAction.reason }}</p>
        </div>
        <div class="appeal-form">
          <label for="appeal-reason">申诉说明</label>
          <el-input id="appeal-reason" v-model="appealReason" type="textarea" :rows="4" resize="none" maxlength="500" show-word-limit placeholder="请说明你认为处置有误的理由，便于复核人判断。" />
          <p class="appeal-hint">每个处置只能申诉一次，请在 7 天内提交；复核期间内容保持不可见，由未参与原处置的审核员复核。</p>
        </div>
        <template #footer>
          <el-button round @click="appealDialogVisible = false">取消</el-button>
          <el-button type="primary" round :loading="submittingAppeal" :disabled="!appealReason.trim()" @click="submitAppeal">提交申诉</el-button>
        </template>
      </el-dialog>
    </div>
  </div>
</template>

<style scoped>
.my-moderation-page {
  height: 100%;
  overflow-y: auto;
  padding: 28px 32px 64px;
  background: var(--at-canvas);
}
.page-inner { max-width: 920px; margin: 0 auto; }
.back {
  display: inline-flex; align-items: center; gap: 6px; margin-bottom: 20px; padding: 8px 14px;
  border: none; border-radius: 999px; background: var(--at-surface-soft); color: var(--at-text);
  font-size: 13px; font-weight: 500; cursor: pointer;
}
.back:hover { background: #ffffff; color: var(--at-primary); box-shadow: var(--at-shadow); }
.page-head { margin-bottom: 22px; }
.eyebrow { display: block; margin-bottom: 8px; color: var(--at-primary); font-size: 11px; font-weight: 700; letter-spacing: 0.16em; }
.page-head h1 { margin: 0 0 8px; color: var(--at-text); font-size: 32px; font-weight: 700; letter-spacing: -0.7px; }
.page-head p { max-width: 680px; margin: 0; color: var(--at-text-secondary); font-size: 14px; line-height: 1.7; }
.tabs { display: flex; gap: 8px; margin-bottom: 22px; }
.tab-btn {
  padding: 8px 18px; border: 1px solid var(--at-border-soft); border-radius: 999px; background: #ffffff;
  color: var(--at-text-secondary); font-size: 13px; font-weight: 500; cursor: pointer;
}
.tab-btn:hover { border-color: var(--at-text); color: var(--at-text); }
.tab-btn.active { border-color: var(--at-text); background: var(--at-text); color: #ffffff; }
.block { margin-bottom: 28px; }
.block-head { display: flex; align-items: baseline; justify-content: space-between; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; }
.block-head h2 { margin: 0; color: var(--at-text); font-size: 19px; font-weight: 700; }
.block-note { color: var(--at-text-muted); font-size: 11.5px; }
.block-body { min-height: 80px; }
.card-list { display: flex; flex-direction: column; gap: 12px; }
.item-card { padding: 18px 20px; border: 1px solid var(--at-border-soft); border-radius: 20px; background: #ffffff; }
.item-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-bottom: 10px; }
.pill { padding: 4px 10px; border-radius: 999px; background: var(--at-surface-strong); color: var(--at-text-secondary); font-size: 11px; font-weight: 600; }
.pill.action { background: var(--at-primary-light); color: var(--at-primary); }
.pill.risk.high { background: var(--at-error-soft); color: var(--at-error); }
.pill.risk.medium { background: #fff3dd; color: #805a17; }
.pill.status.pending, .pill.status.pending_review { background: #fff3dd; color: #805a17; }
.pill.status.resolved, .pill.status.done, .pill.status.upheld { background: #e9f6ee; color: var(--at-success); }
.pill.status.dismissed, .pill.status.muted { background: var(--at-surface-strong); color: var(--at-text-muted); }
.pill.status.overturned, .pill.status.restored { background: var(--at-primary-light); color: var(--at-primary); }
.deadline { margin-left: auto; color: var(--at-primary); font-size: 11.5px; font-weight: 600; }
.item-card h3 { margin: 0 0 8px; color: var(--at-text); font-size: 16.5px; font-weight: 650; line-height: 1.45; }
.preview { margin: 0 0 8px; color: var(--at-text-secondary); font-size: 12.5px; line-height: 1.65; display: -webkit-box; overflow: hidden; -webkit-line-clamp: 2; -webkit-box-orient: vertical; white-space: pre-wrap; }
.reason { margin: 6px 0 0; color: var(--at-body); font-size: 12.5px; line-height: 1.65; white-space: pre-wrap; word-break: break-word; }
.resolution { margin: 8px 0 0; padding: 8px 12px; border-radius: 10px; background: var(--at-surface-soft); color: var(--at-text-secondary); font-size: 12.5px; line-height: 1.6; white-space: pre-wrap; }
.item-footer { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 10px; margin-top: 12px; }
.time { color: var(--at-text-muted); font-size: 11.5px; }
.filter-row { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 18px; }
.filter-pill { padding: 7px 15px; border: 1px solid var(--at-border-soft); border-radius: 999px; background: #ffffff; color: var(--at-text-secondary); font-size: 12.5px; font-weight: 500; cursor: pointer; }
.filter-pill:hover { border-color: var(--at-text); color: var(--at-text); }
.filter-pill.active { border-color: var(--at-text); background: var(--at-text); color: #ffffff; }
.empty-soft { display: flex; align-items: center; gap: 10px; padding: 22px 18px; border: 1px dashed var(--at-border); border-radius: 18px; background: var(--at-surface-soft); color: var(--at-text-secondary); font-size: 13px; line-height: 1.6; }
.empty-soft :deep(.app-icon) { color: var(--at-primary); }
.pager { display: flex; justify-content: center; margin-top: 16px; }
.appeal-target { margin-bottom: 14px; padding: 12px 14px; border-radius: 14px; background: var(--at-surface-soft); }
.appeal-target strong { color: var(--at-text); font-size: 14px; }
.appeal-target .reason { margin-top: 6px; }
.appeal-form { display: flex; flex-direction: column; gap: 7px; }
.appeal-form label { color: var(--at-text); font-size: 12.5px; font-weight: 600; }
.appeal-hint { margin: 2px 0 0; color: var(--at-text-muted); font-size: 11.5px; line-height: 1.6; }
@media (max-width: 700px) {
  .my-moderation-page { padding: 16px 14px 48px; }
  .page-head h1 { font-size: 27px; }
  .item-card { padding: 15px 14px; border-radius: 18px; }
  .deadline { margin-left: 0; width: 100%; }
}
</style>

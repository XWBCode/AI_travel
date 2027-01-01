<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { communityApi } from '@/api'
import type { CommunityArticleSummary } from '@/api/types'
import { useUserStore } from '@/store/user'
import AppIcon from '@/components/AppIcon.vue'
import {
  communityInitial,
  communityStatusClass,
  communityStatusText,
  formatCommunityTime,
} from '@/utils/community'
import { moderationHitText, reportRiskClass, reportRiskLabel } from '@/utils/moderation'

const router = useRouter()
const userStore = useUserStore()

const FILTERS = [
  { label: '待审核', value: 'PENDING' },
  { label: '已发布', value: 'PUBLISHED' },
  { label: '未通过', value: 'REJECTED' },
  { label: '已下架', value: 'ARCHIVED' },
  { label: '全部', value: 'ALL' },
]

const articles = ref<CommunityArticleSummary[]>([])
const total = ref(0)
const page = ref(1)
const size = 12
const filter = ref('PENDING')
const loading = ref(false)
const acting = ref<string | null>(null)
const isReviewer = computed(() =>
  ['ADMIN', 'COMMUNITY_MODERATOR'].includes((userStore.user?.role || '').toUpperCase()),
)
const isAdminRole = computed(() => (userStore.user?.role || '').toUpperCase() === 'ADMIN')

function isOwn(article: CommunityArticleSummary): boolean {
  return String(article.authorId) === String(userStore.user?.id ?? '')
}

async function load(): Promise<void> {
  if (!isReviewer.value) return
  loading.value = true
  try {
    const data = await communityApi.adminList({ page: page.value, size, status: filter.value })
    articles.value = data.records
    total.value = data.total
  } catch {
    articles.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

watch(
  isReviewer,
  (allowed) => {
    if (allowed) void load()
  },
  { immediate: true },
)

function setFilter(value: string): void {
  if (filter.value === value) return
  filter.value = value
  page.value = 1
  void load()
}

function changePage(value: number): void {
  page.value = value
  void load()
}

function openArticle(article: CommunityArticleSummary): void {
  router.push(`/community/articles/${article.id}`)
}

async function approve(article: CommunityArticleSummary): Promise<void> {
  const label = `《${article.title}》`
  try {
    await ElMessageBox.confirm(`通过审核后 ${label} 会立即公开，确定通过？`, '通过审核', {
      type: 'info',
      confirmButtonText: '通过并发布',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  acting.value = article.id
  try {
    await communityApi.approve(article.id)
    ElMessage.success('已通过并发布')
    await load()
  } catch {
    // 拦截器统一提示
  } finally {
    acting.value = null
  }
}

async function reject(article: CommunityArticleSummary): Promise<void> {
  let reason: string
  try {
    const result = await ElMessageBox.prompt('驳回原因会展示给作者，请写明需要修改的地方。', `驳回《${article.title}》`, {
      confirmButtonText: '驳回',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：缺少实用信息，或包含不确定的实时数据',
      inputValidator: (value) => (value && value.trim().length > 0 ? true : '驳回原因不能为空'),
    })
    reason = String(result.value || '').trim()
  } catch {
    return
  }
  acting.value = article.id
  try {
    await communityApi.reject(article.id, reason)
    ElMessage.success('已驳回')
    await load()
  } catch {
    // 拦截器统一提示
  } finally {
    acting.value = null
  }
}

async function takedown(article: CommunityArticleSummary): Promise<void> {
  let reason: string
  try {
    const result = await ElMessageBox.prompt('填写下架原因。下架后文章不再公开展示。', `下架《${article.title}》`, {
      confirmButtonText: '下架',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：内容已过时或不符合社区规范',
      inputValidator: (value) => (value && value.trim().length > 0 ? true : '请填写下架原因'),
    })
    reason = String(result.value || '').trim()
  } catch {
    return
  }
  acting.value = article.id
  try {
    await communityApi.takedown(article.id, reason)
    ElMessage.success('已下架')
    await load()
  } catch {
    // 拦截器统一提示
  } finally {
    acting.value = null
  }
}
</script>

<template>
  <div class="admin-page">
    <div class="admin-inner">
      <button type="button" class="back" @click="router.push('/community')">
        <AppIcon name="arrow-left" :size="15" />返回社区
      </button>

      <div v-if="!isReviewer" class="no-access">
        <span class="no-access-icon"><AppIcon name="shield" :size="28" /></span>
        <h1>需要审核权限</h1>
        <p>审核台只对社区审核员与管理员开放。当前账号没有审核权限。</p>
        <el-button type="primary" round @click="router.push('/community')">返回社区</el-button>
      </div>

      <template v-else>
        <header class="admin-head">
          <div>
            <span class="eyebrow">MODERATION</span>
            <h1>社区审核台</h1>
            <p>社区采用先审后发。请检查标题、正文与事实表述；通过后文章立即公开，驳回时请给作者明确的修改建议。</p>
          </div>
          <span class="admin-count">共 {{ total }} 篇</span>
        </header>

        <div class="governance-links">
          <el-button round size="small" @click="router.push('/community/admin/moderation')">
            举报与申诉处理台
          </el-button>
          <template v-if="isAdminRole">
            <el-button round size="small" @click="router.push('/community/admin/governance')">
              治理与审计
            </el-button>
            <el-button round size="small" @click="router.push('/community/admin/bootstrap')">
              管理员初始化
            </el-button>
          </template>
        </div>

        <div class="filter-row">
          <button
            v-for="f in FILTERS"
            :key="f.value"
            type="button"
            class="filter-pill"
            :class="{ active: filter === f.value }"
            @click="setFilter(f.value)"
          >
            {{ f.label }}
          </button>
        </div>

        <div v-loading="loading" class="review-list-wrap">
          <div v-if="!loading && articles.length === 0" class="empty-review">
            <span class="empty-icon"><AppIcon name="check-circle" :size="30" /></span>
            <h2>当前没有需要处理的文章</h2>
            <p>换个状态筛选，或等待作者提交新的游记。</p>
          </div>

          <div v-else class="review-list">
            <article v-for="a in articles" :key="a.id" class="review-card">
              <div class="review-main">
                <div class="review-meta">
                  <span class="category-pill">{{ a.category }}</span>
                  <span class="status-pill" :class="communityStatusClass(a.status)">
                    {{ communityStatusText(a.status) }}
                  </span>
                  <span v-if="a.aiGenerated" class="ai-flag">AI 辅助整理</span>
                  <span v-if="isOwn(a)" class="own-flag">本人文章 · 需其他管理员处理</span>
                  <span class="meta-time">
                    提交于 {{ formatCommunityTime(a.submittedAt || a.updatedAt) }}
                  </span>
                </div>
                <div v-if="a.moderationHits?.length" class="aux-hint">
                  <span class="aux-head"><AppIcon name="alert-triangle" :size="13" />辅助提示（供参考，不构成处置）</span>
                  <span class="aux-risk" :class="reportRiskClass(a.moderationRiskLevel)">
                    {{ reportRiskLabel(a.moderationRiskLevel) }}
                  </span>
                  <span class="aux-version">规则 {{ a.moderationRuleVersion }}</span>
                  <ul class="aux-list">
                    <li v-for="(h, idx) in a.moderationHits" :key="`${h.code}-${idx}`">{{ moderationHitText(h) }}</li>
                  </ul>
                </div>
                <h2 @click="openArticle(a)">{{ a.title }}</h2>
                <p class="review-summary">{{ a.summary }}</p>
                <div v-if="a.rejectReason" class="reason-line">
                  {{ a.status === 'ARCHIVED' ? '下架原因' : '驳回原因' }}：{{ a.rejectReason }}
                </div>
                <div class="review-footer">
                  <span class="author">
                    <span class="avatar">{{ communityInitial(a.authorName) }}</span>
                    {{ a.authorName }}
                    <template v-if="a.destination"> · {{ a.destination }}</template>
                    <template v-if="a.days"> · {{ a.days }} 天</template>
                  </span>
                  <div class="review-actions">
                    <el-button round size="small" @click="openArticle(a)">查看全文</el-button>
                    <el-button
                      v-if="a.status === 'PENDING'"
                      type="primary"
                      round
                      size="small"
                      :loading="acting === a.id"
                      :disabled="isOwn(a)"
                      @click="approve(a)"
                    >
                      通过
                    </el-button>
                    <el-button
                      v-if="a.status === 'PENDING'"
                      round
                      size="small"
                      :loading="acting === a.id"
                      :disabled="isOwn(a)"
                      @click="reject(a)"
                    >
                      驳回
                    </el-button>
                    <el-button
                      v-if="a.status === 'PUBLISHED'"
                      round
                      size="small"
                      :loading="acting === a.id"
                      :disabled="isOwn(a)"
                      @click="takedown(a)"
                    >
                      下架
                    </el-button>
                  </div>
                </div>
              </div>
            </article>
          </div>

          <div v-if="total > size" class="pager">
            <el-pagination
              layout="prev, pager, next"
              :current-page="page"
              :page-size="size"
              :total="Number(total)"
              @current-change="changePage"
            />
          </div>
        </div>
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

.admin-inner {
  max-width: 1000px;
  margin: 0 auto;
}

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

.back:hover {
  background: #ffffff;
  color: var(--at-primary);
  box-shadow: var(--at-shadow);
}

.admin-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 16px;
  margin-bottom: 22px;
}

.eyebrow {
  display: block;
  margin-bottom: 8px;
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.16em;
}

.admin-head h1 {
  margin: 0 0 8px;
  color: var(--at-text);
  font-size: 32px;
  font-weight: 700;
  letter-spacing: -0.7px;
}

.admin-head p {
  max-width: 660px;
  margin: 0;
  color: var(--at-text-secondary);
  font-size: 14px;
  line-height: 1.7;
}

.admin-count {
  color: var(--at-text-muted);
  font-size: 12px;
  white-space: nowrap;
}

.governance-links {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 16px;
}

.filter-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 22px;
}

.filter-pill {
  padding: 7px 15px;
  border: 1px solid var(--at-border-soft);
  border-radius: 999px;
  background: #ffffff;
  color: var(--at-text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
}

.filter-pill:hover { border-color: var(--at-text); color: var(--at-text); }

.filter-pill.active {
  border-color: var(--at-text);
  background: var(--at-text);
  color: #ffffff;
}

.review-list-wrap { min-height: 240px; }

.review-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.review-card {
  padding: 20px 22px;
  border: 1px solid var(--at-border-soft);
  border-radius: 20px;
  background: #ffffff;
}

.review-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.category-pill,
.status-pill,
.ai-flag {
  padding: 4px 10px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
}

.category-pill { background: var(--at-primary-light); color: var(--at-primary); }
.status-pill { background: var(--at-surface-strong); color: var(--at-text-secondary); }
.status-pill.published { background: #e9f6ee; color: var(--at-success); }
.status-pill.rejected { background: var(--at-error-soft); color: var(--at-error); }
.status-pill.pending { background: #fff3dd; color: #805a17; }
.ai-flag { background: var(--at-text); color: #ffffff; font-weight: 500; }

.own-flag {
  padding: 4px 10px;
  border-radius: 999px;
  background: var(--at-surface-strong);
  color: var(--at-text-secondary);
  font-size: 11px;
  font-weight: 500;
}

.meta-time {
  margin-left: auto;
  color: var(--at-text-muted);
  font-size: 11.5px;
}

.review-main h2 {
  margin: 12px 0 8px;
  color: var(--at-text);
  font-size: 19px;
  font-weight: 600;
  line-height: 1.4;
  cursor: pointer;
}

.review-main h2:hover { color: var(--at-primary); }

.review-summary {
  margin: 0;
  color: var(--at-text-secondary);
  font-size: 13px;
  line-height: 1.65;
  display: -webkit-box;
  overflow: hidden;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
}

.reason-line {
  margin-top: 10px;
  padding: 9px 12px;
  border-radius: 10px;
  background: var(--at-error-soft);
  color: var(--at-error);
  font-size: 12px;
  line-height: 1.6;
}

.review-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--at-border-soft);
}

.author {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--at-text-secondary);
  font-size: 12px;
}

.avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 50%;
  background: var(--at-text);
  color: #ffffff;
  font-size: 10.5px;
  font-weight: 600;
}

.review-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.empty-review,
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

.empty-icon,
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

.empty-review h2,
.no-access h1 {
  margin: 0 0 8px;
  color: var(--at-text);
  font-size: 21px;
  font-weight: 600;
}

.empty-review p,
.no-access p {
  margin: 0 0 18px;
  color: var(--at-text-secondary);
  font-size: 13px;
  line-height: 1.7;
}

.pager {
  display: flex;
  justify-content: center;
  margin-top: 26px;
}

.aux-hint {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px 10px;
  margin-top: 12px;
  padding: 10px 12px;
  border: 1px solid var(--at-warn-border);
  border-radius: 12px;
  background: var(--at-warn-bg);
  color: var(--at-warn-text);
  font-size: 12px;
  line-height: 1.6;
}

.aux-head { display: inline-flex; align-items: center; gap: 5px; font-weight: 600; }
.aux-risk { padding: 2px 8px; border-radius: 999px; background: var(--at-surface-strong); font-size: 11px; font-weight: 600; color: var(--at-text-secondary); }
.aux-risk.high { background: var(--at-error-soft); color: var(--at-error); }
.aux-risk.medium { background: #fff3dd; color: #805a17; }
.aux-version { font-size: 11px; opacity: 0.8; }
.aux-list { flex-basis: 100%; margin: 2px 0 0; padding-left: 18px; }
.aux-list li { margin: 2px 0; word-break: break-word; }

@media (max-width: 700px) {
  .admin-page { padding: 16px 14px 48px; }
  .admin-head h1 { font-size: 27px; }
  .review-card { padding: 16px 14px; border-radius: 18px; }
  .meta-time { width: 100%; margin-left: 0; }
  .review-footer { align-items: flex-start; flex-direction: column; }
}
</style>

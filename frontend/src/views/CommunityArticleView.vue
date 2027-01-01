<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { communityApi } from '@/api'
import type { CommunityArticleDetail, CommunityComment, ModerationTargetType } from '@/api/types'
import { useUserStore } from '@/store/user'
import AppIcon from '@/components/AppIcon.vue'
import CommunityReportDialog from '@/components/CommunityReportDialog.vue'
import { moderationHitText, reportRiskClass, reportRiskLabel } from '@/utils/moderation'
import {
  communityInitial,
  communityStatusClass,
  communityStatusText,
  formatCommunityTime,
  renderCommunityMarkdown,
} from '@/utils/community'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const article = ref<CommunityArticleDetail | null>(null)
const loading = ref(true)
const notFound = ref(false)
const acting = ref(false)
const reacting = ref(false)
const comments = ref<CommunityComment[]>([])
const commentsTotal = ref(0)
const commentsLoading = ref(false)
const commentsPage = ref(1)
const commentSize = 20
const commentInput = ref('')
const commenting = ref(false)

const pendingNotice = ref('')

const reportVisible = ref(false)
const reportTarget = ref<{ type: ModerationTargetType; id: string; label: string }>({
  type: 'ARTICLE',
  id: '',
  label: '',
})

function openReport(type: ModerationTargetType, id: string, label: string): void {
  reportTarget.value = { type, id, label }
  reportVisible.value = true
}

const articleId = computed(() => String(route.params.id || ''))
const currentUserId = computed(() => userStore.user?.id)
const isAdmin = computed(() => (userStore.user?.role || '').toUpperCase() === 'ADMIN')
const isPublished = computed(() => article.value?.status === 'PUBLISHED')
const renderedContent = computed(() => renderCommunityMarkdown(article.value?.content || ''))
const isOwner = computed(() => !!article.value && article.value.authorId === currentUserId.value)

function canDeleteComment(c: CommunityComment): boolean {
  return (
    c.authorId === currentUserId.value ||
    article.value?.authorId === currentUserId.value ||
    isAdmin.value
  )
}

async function loadArticle(): Promise<void> {
  loading.value = true
  notFound.value = false
  pendingNotice.value = ''
  try {
    article.value = await communityApi.detail(articleId.value)
    await loadComments(true)
  } catch {
    article.value = null
    notFound.value = true
  } finally {
    loading.value = false
  }
}

async function loadComments(reset = false): Promise<void> {
  if (!article.value) return
  commentsLoading.value = true
  try {
    if (reset) commentsPage.value = 1
    const data = await communityApi.comments(articleId.value, {
      page: commentsPage.value,
      size: commentSize,
    })
    comments.value = reset ? data.records : [...comments.value, ...data.records]
    commentsTotal.value = data.total
    if (article.value) {
      // 评论总数与列表同源刷新，避免角标和列表数不一致
      article.value.commentCount = data.total
    }
  } catch {
    // 拦截器已提示；保留已有列表
  } finally {
    commentsLoading.value = false
  }
}

async function loadMoreComments(): Promise<void> {
  commentsPage.value += 1
  await loadComments(false)
}

async function toggleLike(): Promise<void> {
  if (!article.value || reacting.value || !isPublished.value) return
  reacting.value = true
  try {
    const state = article.value.liked
      ? await communityApi.unlike(article.value.id)
      : await communityApi.like(article.value.id)
    article.value.liked = state.liked
    article.value.likeCount = state.likeCount
    article.value.favorited = state.favorited
    article.value.favoriteCount = state.favoriteCount
  } catch {
    // 拦截器统一提示
  } finally {
    reacting.value = false
  }
}

async function toggleFavorite(): Promise<void> {
  if (!article.value || reacting.value || !isPublished.value) return
  reacting.value = true
  try {
    const state = article.value.favorited
      ? await communityApi.unfavorite(article.value.id)
      : await communityApi.favorite(article.value.id)
    article.value.liked = state.liked
    article.value.likeCount = state.likeCount
    article.value.favorited = state.favorited
    article.value.favoriteCount = state.favoriteCount
  } catch {
    // 拦截器统一提示
  } finally {
    reacting.value = false
  }
}

async function submitComment(): Promise<void> {
  const content = commentInput.value.trim()
  if (!article.value || !content || commenting.value) return
  commenting.value = true
  try {
    const created = await communityApi.addComment(article.value.id, content)
    commentInput.value = ''
    if (created.status === 'PENDING') {
      pendingNotice.value = '评论已提交，命中辅助审核规则，待人工复核通过后展示。'
      ElMessage.warning('评论已提交，等待人工复核')
    } else {
      pendingNotice.value = ''
      ElMessage.success('评论已发布')
    }
    await loadComments(true)
  } catch {
    // 拦截器统一提示
  } finally {
    commenting.value = false
  }
}

async function deleteComment(c: CommunityComment): Promise<void> {
  try {
    await ElMessageBox.confirm('确认删除这条评论？', '删除评论', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  try {
    await communityApi.removeComment(c.id)
    ElMessage.success('评论已删除')
    await loadComments(true)
  } catch {
    // 拦截器统一提示
  }
}

function editArticle(): void {
  if (article.value) router.push(`/community/editor/${article.value.id}`)
}

async function deleteArticle(): Promise<void> {
  if (!article.value || acting.value) return
  try {
    await ElMessageBox.confirm(`确认删除《${article.value.title}》？删除后无法恢复。`, '删除文章', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  acting.value = true
  try {
    await communityApi.remove(article.value.id)
    ElMessage.success('文章已删除')
    router.replace('/community')
  } catch {
    // 拦截器统一提示
  } finally {
    acting.value = false
  }
}

async function approveArticle(): Promise<void> {
  if (!article.value || acting.value) return
  try {
    await ElMessageBox.confirm('通过审核后文章会立即公开到社区，确定通过？', '通过审核', {
      type: 'info',
      confirmButtonText: '通过并发布',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  acting.value = true
  try {
    await communityApi.approve(article.value.id)
    ElMessage.success('已通过并发布')
    await loadArticle()
  } catch {
    // 拦截器统一提示
  } finally {
    acting.value = false
  }
}

async function rejectArticle(): Promise<void> {
  if (!article.value || acting.value) return
  let reason: string
  try {
    const result = await ElMessageBox.prompt('请填写驳回原因，作者会看到这段说明。', '驳回文章', {
      confirmButtonText: '驳回',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：缺少实用信息，或包含不确定的实时数据',
      inputValidator: (value) => (value && value.trim().length > 0 ? true : '驳回原因不能为空'),
    })
    reason = String(result.value || '').trim()
  } catch {
    return
  }
  acting.value = true
  try {
    await communityApi.reject(article.value.id, reason)
    ElMessage.success('已驳回')
    await loadArticle()
  } catch {
    // 拦截器统一提示
  } finally {
    acting.value = false
  }
}

async function takedownArticle(): Promise<void> {
  if (!article.value || acting.value) return
  let reason: string
  try {
    const result = await ElMessageBox.prompt('填写下架原因（可选），仅管理员可见记录。', '下架文章', {
      confirmButtonText: '下架',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：内容已过时或不符合社区规范',
      inputValidator: (value) => (value && value.trim().length > 0 ? true : '请填写下架原因'),
    })
    reason = String(result.value || '').trim()
  } catch {
    return
  }
  acting.value = true
  try {
    await communityApi.takedown(article.value.id, reason)
    ElMessage.success('文章已下架')
    await loadArticle()
  } catch {
    // 拦截器统一提示
  } finally {
    acting.value = false
  }
}

function goBack(): void {
  router.push('/community')
}

onMounted(loadArticle)
</script>

<template>
  <div class="article-page" v-loading="loading">
    <div class="article-inner">
      <button type="button" class="back" @click="goBack">
        <AppIcon name="arrow-left" :size="15" />返回社区
      </button>

      <template v-if="article">
        <div v-if="article.status !== 'PUBLISHED'" class="moderation-banner">
          <AppIcon name="shield" :size="16" />
          <span>
            当前状态：{{ communityStatusText(article.status) }}。这篇文章尚未公开，
            只有作者本人与管理员可以查看。
            <template v-if="article.status === 'REJECTED' && article.rejectReason">
              未通过原因：{{ article.rejectReason }}
            </template>
            <template v-else-if="article.status === 'ARCHIVED' && article.rejectReason">
              下架原因：{{ article.rejectReason }}
            </template>
            <button
              v-if="isOwner && article.status === 'ARCHIVED'"
              type="button"
              class="appeal-link"
              @click="router.push('/community/reports')"
            >
              去申诉
            </button>
          </span>
        </div>

        <div v-if="article.moderationHits?.length" class="aux-hint">
          <span class="aux-head"><AppIcon name="alert-triangle" :size="13" />辅助提示（供参考，不构成处置）</span>
          <span class="aux-risk" :class="reportRiskClass(article.moderationRiskLevel)">
            {{ reportRiskLabel(article.moderationRiskLevel) }}
          </span>
          <span class="aux-version">规则 {{ article.moderationRuleVersion }}</span>
          <ul class="aux-list">
            <li v-for="(h, idx) in article.moderationHits" :key="`${h.code}-${idx}`">{{ moderationHitText(h) }}</li>
          </ul>
        </div>

        <header class="article-head">
          <div class="meta-row">
            <span class="category-pill">{{ article.category }}</span>
            <span v-if="article.aiGenerated" class="ai-badge">
              <AppIcon name="sparkles" :size="13" />AI 辅助整理
            </span>
            <span v-if="isOwner || isAdmin" class="status-pill" :class="communityStatusClass(article.status)">
              {{ communityStatusText(article.status) }}
            </span>
          </div>
          <h1>{{ article.title }}</h1>
          <p class="lead">{{ article.summary }}</p>
          <div class="byline">
            <span class="avatar">{{ communityInitial(article.authorName) }}</span>
            <div class="byline-text">
              <strong>{{ article.authorName }}</strong>
              <span>
                {{ formatCommunityTime(article.publishedAt || article.createdAt) }}
                <template v-if="article.destination"> · {{ article.destination }}</template>
                <template v-if="article.days"> · {{ article.days }} 天</template>
              </span>
            </div>
          </div>

          <div v-if="article.canEdit || article.canDelete || article.canModerate" class="head-actions">
            <el-button v-if="article.canEdit" round size="small" @click="editArticle">
              <AppIcon name="edit" :size="14" />编辑
            </el-button>
            <el-button v-if="article.canDelete" round size="small" :loading="acting" @click="deleteArticle">
              删除文章
            </el-button>
            <template v-if="article.canModerate">
              <el-button
                v-if="article.status === 'PENDING'"
                type="primary"
                round
                size="small"
                :loading="acting"
                @click="approveArticle"
              >
                通过审核
              </el-button>
              <el-button
                v-if="article.status === 'PENDING'"
                round
                size="small"
                :loading="acting"
                @click="rejectArticle"
              >
                驳回
              </el-button>
              <el-button
                v-if="article.status === 'PUBLISHED'"
                round
                size="small"
                :loading="acting"
                @click="takedownArticle"
              >
                下架
              </el-button>
            </template>
          </div>
          <p v-if="isOwner && isAdmin" class="self-review-note">
            <AppIcon name="shield" :size="14" />本人文章不能审核，需由其他管理员处理。
          </p>
        </header>

        <article class="article-content-wrap">
          <div class="article-content markdown-body" v-html="renderedContent" />

          <div v-if="article.tags?.length" class="tag-row">
            <span v-for="tag in article.tags" :key="tag" class="tag">#{{ tag }}</span>
          </div>

          <div class="interact-bar">
            <button
              type="button"
              class="react-btn"
              :class="{ active: article.liked }"
              :disabled="!isPublished || reacting"
              @click="toggleLike"
            >
              <AppIcon name="heart" :size="17" />
              <span>{{ article.liked ? '已赞' : '点赞' }} · {{ article.likeCount }}</span>
            </button>
            <button
              type="button"
              class="react-btn"
              :class="{ active: article.favorited }"
              :disabled="!isPublished || reacting"
              @click="toggleFavorite"
            >
              <AppIcon name="bookmark" :size="17" />
              <span>{{ article.favorited ? '已收藏' : '收藏' }} · {{ article.favoriteCount }}</span>
            </button>
            <button
              v-if="isPublished"
              type="button"
              class="report-btn"
              @click="openReport('ARTICLE', article.id, article.title)"
            >
              <AppIcon name="flag" :size="14" />举报文章
            </button>
            <span class="view-count"><AppIcon name="eye" :size="16" />{{ article.viewCount }} 阅读</span>
            <span v-if="!isPublished" class="interact-hint">文章发布后开放点赞与收藏</span>
          </div>
        </article>

        <section class="comments-section">
          <div class="section-head">
            <h2>评论 <span>{{ commentsTotal }}</span></h2>
            <span class="section-note">仅已发布文章可以评论，评论不可修改、可被本人/作者/管理员删除。</span>
          </div>

          <div v-if="isPublished" class="comment-form">
            <el-input
              v-model="commentInput"
              type="textarea"
              :rows="3"
              resize="none"
              maxlength="500"
              show-word-limit
              placeholder="分享你的想法，或补充一条实用经验…"
            />
            <div class="form-actions">
              <span>友善交流 · 不要发布未核实的实时信息</span>
              <el-button
                type="primary"
                round
                :loading="commenting"
                :disabled="!commentInput.trim()"
                @click="submitComment"
              >
                发表评论
              </el-button>
            </div>
          </div>
          <p v-else class="comments-disabled">文章发布后才会开放评论。</p>
          <p v-if="pendingNotice" class="pending-notice">
            <AppIcon name="clock" :size="14" />{{ pendingNotice }}
          </p>

          <div v-loading="commentsLoading">
            <div v-if="!comments.length" class="comments-empty">还没有评论，来说第一句吧。</div>
            <ul v-else class="comment-list">
              <li v-for="c in comments" :key="c.id" class="comment-item">
                <span class="avatar small">{{ communityInitial(c.authorName) }}</span>
                <div class="comment-body">
                  <div class="comment-head">
                    <strong>{{ c.authorName }}</strong>
                    <span class="comment-time">{{ formatCommunityTime(c.createTime) }}</span>
                    <button
                      v-if="canDeleteComment(c)"
                      type="button"
                      class="comment-delete"
                      @click="deleteComment(c)"
                    >
                      删除
                    </button>
                    <button
                      v-if="isPublished"
                      type="button"
                      class="comment-report"
                      @click="openReport('COMMENT', c.id, '评论')"
                    >
                      举报
                    </button>
                  </div>
                  <p>{{ c.content }}</p>
                </div>
              </li>
            </ul>
          </div>
          <div v-if="commentsTotal > comments.length" class="comments-more">
            <el-button round :loading="commentsLoading" @click="loadMoreComments">
              加载更多评论（剩余 {{ commentsTotal - comments.length }} 条）
            </el-button>
          </div>
        </section>
      </template>

      <div v-else-if="!loading" class="not-found">
        <span class="not-found-icon"><AppIcon name="file" :size="30" /></span>
        <h2>文章不存在或暂不可见</h2>
        <p>它可能已被删除、下架，或仍在审核中。</p>
        <el-button type="primary" round @click="goBack">返回社区</el-button>
      </div>
    </div>

    <CommunityReportDialog
      v-model="reportVisible"
      :target-type="reportTarget.type"
      :target-id="reportTarget.id"
      :target-label="reportTarget.label"
    />
  </div>
</template>

<style scoped>
.article-page {
  height: 100%;
  overflow-y: auto;
  padding: 28px 32px 64px;
  background: var(--at-canvas);
}

.article-inner {
  max-width: 960px;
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

.moderation-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-bottom: 14px;
  padding: 12px 16px;
  border: 1px solid var(--at-warn-border);
  border-radius: 16px;
  background: var(--at-warn-bg);
  color: var(--at-warn-text);
  font-size: 13px;
  line-height: 1.65;
}

.moderation-banner .app-icon { margin-top: 2px; flex: none; }

.article-head {
  padding: 34px 38px 30px;
  border: 1px solid var(--at-border-soft);
  border-radius: 28px;
  background:
    radial-gradient(circle at 94% 6%, rgba(255, 214, 221, 0.68) 0, rgba(255, 214, 221, 0) 30%),
    linear-gradient(135deg, #fff7f7 0%, #fffaf6 52%, #ffffff 100%);
}

.meta-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.category-pill,
.status-pill {
  padding: 4px 11px;
  border-radius: 999px;
  background: var(--at-primary-light);
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 600;
}

.ai-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  border-radius: 999px;
  background: var(--at-text);
  color: #ffffff;
  font-size: 11px;
  font-weight: 500;
}

.status-pill {
  background: var(--at-surface-strong);
  color: var(--at-text-secondary);
}

.status-pill.published { background: #e9f6ee; color: var(--at-success); }
.status-pill.rejected { background: var(--at-error-soft); color: var(--at-error); }
.status-pill.archived { background: var(--at-surface-strong); color: var(--at-text-muted); }

.article-head h1 {
  margin: 0 0 14px;
  color: var(--at-text);
  font-size: clamp(26px, 3.4vw, 38px);
  font-weight: 700;
  line-height: 1.22;
  letter-spacing: -0.8px;
}

.lead {
  margin: 0 0 24px;
  max-width: 700px;
  color: var(--at-text-secondary);
  font-size: 15px;
  line-height: 1.75;
}

.byline {
  display: flex;
  align-items: center;
  gap: 10px;
}

.avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 38px;
  width: 38px;
  height: 38px;
  border-radius: 50%;
  background: var(--at-text);
  color: #ffffff;
  font-size: 13px;
  font-weight: 600;
}

.avatar.small {
  flex-basis: 30px;
  width: 30px;
  height: 30px;
  font-size: 11px;
}

.byline-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.byline-text strong {
  color: var(--at-text);
  font-size: 13px;
  font-weight: 600;
}

.byline-text span {
  color: var(--at-text-muted);
  font-size: 11.5px;
}

.head-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 20px;
}

.head-actions :deep(.app-icon) { margin-right: 4px; }

.self-review-note {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin: 14px 0 0;
  color: var(--at-text-muted);
  font-size: 12px;
}

.article-content-wrap {
  margin-top: 18px;
  padding: 28px 34px 20px;
  border: 1px solid var(--at-border-soft);
  border-radius: 24px;
  background: #ffffff;
}

.article-content {
  font-size: 15.5px;
  line-height: 1.85;
  color: var(--at-body);
}

.article-content :deep(h1) {
  margin: 0 0 20px;
  font-size: 26px;
  font-weight: 700;
  letter-spacing: -0.5px;
  color: var(--at-text);
}

.article-content :deep(h2) {
  margin: 32px 0 12px;
  padding-top: 18px;
  border-top: 1px solid var(--at-border-soft);
  font-size: 21px;
  font-weight: 600;
  color: var(--at-text);
}

.article-content :deep(h3) {
  margin: 22px 0 10px;
  font-size: 17px;
  font-weight: 600;
  color: var(--at-text);
}

.article-content :deep(blockquote) {
  margin: 14px 0;
  padding: 10px 16px;
  border-left: 3px solid var(--at-primary);
  border-radius: 0 10px 10px 0;
  background: var(--at-primary-light);
  color: var(--at-body);
}

.article-content :deep(ul),
.article-content :deep(ol) {
  padding-left: 22px;
}

.article-content :deep(li) {
  margin: 5px 0;
}

.tag-row {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  margin-top: 22px;
}

.tag {
  padding: 4px 11px;
  border-radius: 999px;
  background: var(--at-surface-soft);
  color: var(--at-text-secondary);
  font-size: 11.5px;
}

.interact-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-top: 24px;
  padding-top: 18px;
  border-top: 1px solid var(--at-border-soft);
}

.react-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 38px;
  padding: 0 16px;
  border: 1px solid var(--at-border);
  border-radius: 999px;
  background: #ffffff;
  color: var(--at-text);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.16s ease, color 0.16s ease, border-color 0.16s ease;
}

.react-btn:hover:not(:disabled) {
  border-color: var(--at-text);
  background: var(--at-surface-soft);
}

.react-btn.active {
  border-color: var(--at-primary);
  background: var(--at-primary-light);
  color: var(--at-primary);
}

.react-btn:disabled {
  opacity: 0.48;
  cursor: not-allowed;
}

.view-count {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-left: auto;
  color: var(--at-text-muted);
  font-size: 12px;
}

.report-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 38px;
  padding: 0 14px;
  border: 1px solid transparent;
  border-radius: 999px;
  background: transparent;
  color: var(--at-text-muted);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}

.report-btn:hover {
  border-color: var(--at-border-soft);
  background: var(--at-surface-soft);
  color: var(--at-text);
}

.appeal-link {
  margin-left: 8px;
  padding: 2px 10px;
  border: 1px solid currentColor;
  border-radius: 999px;
  background: transparent;
  color: var(--at-warn-text);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.appeal-link:hover { background: rgba(255, 255, 255, 0.5); }

.interact-hint {
  width: 100%;
  color: var(--at-text-muted);
  font-size: 11.5px;
}

.comments-section {
  margin-top: 34px;
}

.section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 16px;
}

.section-head h2 {
  margin: 0;
  color: var(--at-text);
  font-size: 22px;
  font-weight: 700;
}

.section-head h2 span {
  margin-left: 4px;
  color: var(--at-primary);
  font-size: 15px;
  font-weight: 600;
}

.section-note {
  color: var(--at-text-muted);
  font-size: 11.5px;
}

.comment-form {
  margin-bottom: 22px;
  padding: 16px;
  border: 1px solid var(--at-border-soft);
  border-radius: 20px;
  background: var(--at-surface-soft);
}

.comment-form :deep(.el-textarea__inner) {
  min-height: 82px;
  border-radius: 14px;
  background: #ffffff;
  font-size: 13.5px;
  line-height: 1.65;
}

.form-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 10px;
}

.form-actions span {
  color: var(--at-text-muted);
  font-size: 11.5px;
}

.comments-disabled {
  margin: 0 0 20px;
  padding: 14px 16px;
  border-radius: 14px;
  background: var(--at-surface-soft);
  color: var(--at-text-secondary);
  font-size: 12.5px;
}

.pending-notice {
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 0 0 16px;
  padding: 11px 14px;
  border: 1px solid var(--at-warn-border);
  border-radius: 14px;
  background: var(--at-warn-bg);
  color: var(--at-warn-text);
  font-size: 12.5px;
  line-height: 1.6;
}

.aux-hint {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px 10px;
  margin-bottom: 14px;
  padding: 10px 12px;
  border: 1px solid var(--at-warn-border);
  border-radius: 12px;
  background: var(--at-warn-bg);
  color: var(--at-warn-text);
  font-size: 12px;
  line-height: 1.6;
}

.aux-head { display: inline-flex; align-items: center; gap: 5px; font-weight: 600; }
.aux-risk { padding: 2px 8px; border-radius: 999px; background: var(--at-surface-strong); color: var(--at-text-secondary); font-size: 11px; font-weight: 600; }
.aux-risk.high { background: var(--at-error-soft); color: var(--at-error); }
.aux-risk.medium { background: #fff3dd; color: #805a17; }
.aux-version { font-size: 11px; opacity: 0.8; }
.aux-list { flex-basis: 100%; margin: 2px 0 0; padding-left: 18px; }
.aux-list li { margin: 2px 0; word-break: break-word; }

.comments-empty {
  padding: 26px 16px;
  border: 1px dashed var(--at-border);
  border-radius: 18px;
  color: var(--at-text-muted);
  font-size: 13px;
  text-align: center;
}

.comment-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.comment-item {
  display: flex;
  gap: 12px;
  padding: 16px 18px;
  border: 1px solid var(--at-border-soft);
  border-radius: 18px;
  background: #ffffff;
}

.comment-body {
  flex: 1;
  min-width: 0;
}

.comment-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.comment-head strong {
  color: var(--at-text);
  font-size: 13px;
  font-weight: 600;
}

.comment-time {
  color: var(--at-text-muted);
  font-size: 11px;
}

.comment-delete {
  margin-left: auto;
  padding: 0;
  border: none;
  background: transparent;
  color: var(--at-text-muted);
  font-size: 11.5px;
  cursor: pointer;
}

.comment-delete:hover { color: var(--at-error); }

.comment-report {
  margin-left: auto;
  padding: 0;
  border: none;
  background: transparent;
  color: var(--at-text-muted);
  font-size: 11.5px;
  cursor: pointer;
}

.comment-delete + .comment-report { margin-left: 0; }
.comment-report:hover { color: var(--at-primary); }

.comment-body p {
  margin: 7px 0 0;
  color: var(--at-body);
  font-size: 13.5px;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
}

.comments-more {
  display: flex;
  justify-content: center;
  margin-top: 16px;
}

.not-found {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 64px 20px;
  text-align: center;
}

.not-found-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 70px;
  height: 70px;
  margin-bottom: 16px;
  border-radius: 50%;
  background: var(--at-primary-light);
  color: var(--at-primary);
}

.not-found h2 {
  margin: 0 0 8px;
  color: var(--at-text);
  font-size: 21px;
  font-weight: 600;
}

.not-found p {
  margin: 0 0 18px;
  color: var(--at-text-secondary);
  font-size: 13px;
}

@media (max-width: 720px) {
  .article-page { padding: 16px 14px 48px; }
  .article-head { padding: 24px 20px; border-radius: 22px; }
  .article-content-wrap { padding: 22px 18px 16px; border-radius: 20px; }
  .form-actions { align-items: flex-end; flex-direction: column; }
  .comment-item { padding: 14px; gap: 9px; }
  .view-count { margin-left: 0; }
}
</style>

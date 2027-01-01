<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { communityApi } from '@/api'
import type { CommunityArticleSummary } from '@/api/types'
import { useUserStore } from '@/store/user'
import AppIcon from '@/components/AppIcon.vue'
import {
  COMMUNITY_CATEGORIES,
  communityInitial,
  communityStatusClass,
  communityStatusText,
  formatCommunityTime,
} from '@/utils/community'

type Tab = 'discover' | 'mine' | 'favorites'

const router = useRouter()
const userStore = useUserStore()

const tab = ref<Tab>('discover')
const category = ref('')
const keyword = ref('')
const sort = ref<'latest' | 'hot'>('latest')
const mineStatus = ref('')
const articles = ref<CommunityArticleSummary[]>([])
const total = ref(0)
const page = ref(1)
const size = 12
const loading = ref(false)

const isReviewer = computed(() =>
  ['ADMIN', 'COMMUNITY_MODERATOR'].includes((userStore.user?.role || '').toUpperCase()),
)

const MINE_STATUSES = [
  { label: '全部', value: '' },
  { label: '草稿', value: 'DRAFT' },
  { label: '待审核', value: 'PENDING' },
  { label: '已发布', value: 'PUBLISHED' },
  { label: '未通过', value: 'REJECTED' },
  { label: '已下架', value: 'ARCHIVED' },
]

const emptyCopy = computed(() => {
  if (tab.value === 'mine') {
    return {
      icon: 'file',
      title: '你还没有写过游记',
      desc: '把一次旅行、一家小店或一段路线写下来，提交审核后就会出现在社区。',
      action: '写第一篇游记',
    }
  }
  if (tab.value === 'favorites') {
    return {
      icon: 'bookmark',
      title: '还没有收藏的文章',
      desc: '在社区发现喜欢的游记或攻略，点击收藏就会出现在这里。',
      action: '去发现',
    }
  }
  return {
    icon: 'compass',
    title: keyword.value || category.value ? '没有找到匹配的文章' : '社区正在等第一批旅行故事',
    desc:
      keyword.value || category.value
        ? '换个关键词或分类再试试，或者把你的发现写成第一篇游记。'
        : '写下游记、攻略或一次周末小旅行，审核通过后就会展示在这里。',
    action: '写一篇游记',
  }
})

async function load(): Promise<void> {
  loading.value = true
  try {
    if (tab.value === 'discover') {
      const data = await communityApi.list({
        page: page.value,
        size,
        category: category.value || undefined,
        keyword: keyword.value.trim() || undefined,
        sort: sort.value,
      })
      articles.value = data.records
      total.value = data.total
    } else if (tab.value === 'mine') {
      const data = await communityApi.mine({
        page: page.value,
        size,
        status: mineStatus.value || undefined,
      })
      articles.value = data.records
      total.value = data.total
    } else {
      const data = await communityApi.favorites({ page: page.value, size })
      articles.value = data.records
      total.value = data.total
    }
  } catch {
    articles.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function changeTab(next: Tab): void {
  if (tab.value === next) return
  tab.value = next
  page.value = 1
  void load()
}

function setCategory(value: string): void {
  category.value = value
  page.value = 1
  void load()
}

function setSort(value: 'latest' | 'hot'): void {
  sort.value = value
  page.value = 1
  void load()
}

function setMineStatus(value: string): void {
  mineStatus.value = value
  page.value = 1
  void load()
}

function search(): void {
  page.value = 1
  void load()
}

function changePage(value: number): void {
  page.value = value
  void load()
}

function goEditor(): void {
  router.push('/community/editor')
}

function openArticle(article: CommunityArticleSummary): void {
  router.push(`/community/articles/${article.id}`)
}

function editArticle(article: CommunityArticleSummary): void {
  router.push(`/community/editor/${article.id}`)
}

async function removeArticle(article: CommunityArticleSummary): Promise<void> {
  try {
    await ElMessageBox.confirm(`确认删除《${article.title}》？删除后无法恢复。`, '删除文章', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  try {
    await communityApi.remove(article.id)
    ElMessage.success('文章已删除')
    void load()
  } catch {
    // 拦截器统一提示
  }
}

function emptyAction(): void {
  if (tab.value === 'favorites') {
    changeTab('discover')
  } else {
    goEditor()
  }
}

onMounted(load)
</script>

<template>
  <div class="community-page">
    <div class="community-inner">
      <header class="community-hero">
        <div class="hero-copy">
          <span class="eyebrow">TRAVEL COMMUNITY</span>
          <h1>旅途中的好发现，<br />值得被更多人看见。</h1>
          <p>写下你的路线、味道与落脚处。社区内容先审后发，AI 辅助整理的文章会明确标注。</p>
          <div class="hero-actions">
            <el-button type="primary" round class="hero-btn" @click="goEditor">
              <AppIcon name="edit" :size="16" />写游记
            </el-button>
            <el-button round class="hero-btn ghost" @click="router.push('/community/reports')">
              <AppIcon name="flag" :size="16" />举报与申诉
            </el-button>
            <el-button v-if="isReviewer" round class="hero-btn ghost" @click="router.push('/community/admin')">
              <AppIcon name="shield" :size="16" />审核台
            </el-button>
          </div>
          <span class="hero-note"><AppIcon name="shield" :size="14" />先审后发 · 评论仅对已发布文章开放</span>
        </div>
        <div class="hero-art" aria-hidden="true">
          <span class="art-orbit orbit-one" />
          <span class="art-orbit orbit-two" />
          <AppIcon name="compass" :size="78" />
          <span class="art-word art-word-one">WANDER</span>
          <span class="art-word art-word-two">WRITE · SHARE</span>
        </div>
      </header>

      <div class="community-toolbar">
        <div class="tabs" role="tablist" aria-label="社区内容">
          <button
            type="button"
            class="tab-btn"
            :class="{ active: tab === 'discover' }"
            @click="changeTab('discover')"
          >
            发现
          </button>
          <button
            type="button"
            class="tab-btn"
            :class="{ active: tab === 'mine' }"
            @click="changeTab('mine')"
          >
            我的文章
          </button>
          <button
            type="button"
            class="tab-btn"
            :class="{ active: tab === 'favorites' }"
            @click="changeTab('favorites')"
          >
            我的收藏
          </button>
        </div>
        <span class="toolbar-count">共 {{ total }} 篇</span>
      </div>

      <template v-if="tab === 'discover'">
        <div class="search-row">
          <el-input
            v-model="keyword"
            class="search-input"
            placeholder="搜索标题、摘要或标签，例如：成都、美食"
            clearable
            @keyup.enter="search"
            @clear="search"
          >
            <template #prefix><AppIcon name="search" :size="17" /></template>
          </el-input>
          <el-button class="search-btn" round @click="search">搜索</el-button>
          <div class="sort-pills">
            <button
              type="button"
              class="sort-btn"
              :class="{ active: sort === 'latest' }"
              @click="setSort('latest')"
            >
              最新
            </button>
            <button
              type="button"
              class="sort-btn"
              :class="{ active: sort === 'hot' }"
              @click="setSort('hot')"
            >
              最热
            </button>
          </div>
        </div>
        <div class="filter-row">
          <button
            type="button"
            class="filter-pill"
            :class="{ active: category === '' }"
            @click="setCategory('')"
          >
            全部
          </button>
          <button
            v-for="c in COMMUNITY_CATEGORIES"
            :key="c"
            type="button"
            class="filter-pill"
            :class="{ active: category === c }"
            @click="setCategory(c)"
          >
            {{ c }}
          </button>
        </div>
      </template>

      <div v-else-if="tab === 'mine'" class="filter-row mine-filters">
        <button
          v-for="s in MINE_STATUSES"
          :key="s.value"
          type="button"
          class="filter-pill"
          :class="{ active: mineStatus === s.value }"
          @click="setMineStatus(s.value)"
        >
          {{ s.label }}
        </button>
      </div>

      <div v-loading="loading" class="feed-wrap">
        <div v-if="!loading && articles.length === 0" class="empty-state">
          <span class="empty-icon"><AppIcon :name="emptyCopy.icon" :size="32" /></span>
          <h2>{{ emptyCopy.title }}</h2>
          <p>{{ emptyCopy.desc }}</p>
          <el-button type="primary" round @click="emptyAction">{{ emptyCopy.action }}</el-button>
        </div>

        <div v-else class="article-grid">
          <article
            v-for="a in articles"
            :key="a.id"
            class="article-card"
            @click="openArticle(a)"
          >
            <div class="article-cover">
              <div class="cover-top">
                <span class="cover-category">{{ a.category }}</span>
                <span v-if="a.status !== 'PUBLISHED'" class="cover-status" :class="communityStatusClass(a.status)">
                  {{ communityStatusText(a.status) }}
                </span>
              </div>
              <span class="cover-destination">{{ a.destination || a.title }}</span>
              <AppIcon name="compass" :size="48" class="cover-icon" />
              <span v-if="a.aiGenerated" class="ai-flag">AI 辅助整理</span>
            </div>
            <div class="article-body">
              <h3>{{ a.title }}</h3>
              <p class="summary">{{ a.summary }}</p>
              <div v-if="a.tags?.length" class="tag-row">
                <span v-for="tag in a.tags.slice(0, 3)" :key="tag" class="tag">#{{ tag }}</span>
              </div>
              <div v-if="a.status === 'REJECTED' && a.rejectReason" class="reject-note">
                未通过原因：{{ a.rejectReason }}
              </div>
              <footer class="article-foot">
                <div class="author">
                  <span class="author-avatar">{{ communityInitial(a.authorName) }}</span>
                  <span class="author-name">{{ a.authorName }}</span>
                </div>
                <div class="stats">
                  <span><AppIcon name="heart" :size="14" />{{ a.likeCount }}</span>
                  <span><AppIcon name="message-circle" :size="14" />{{ a.commentCount }}</span>
                  <span><AppIcon name="bookmark" :size="14" />{{ a.favoriteCount }}</span>
                </div>
              </footer>
              <div v-if="tab === 'mine'" class="mine-actions" @click.stop>
                <span class="updated">{{ formatCommunityTime(a.updatedAt) }}</span>
                <div class="ops">
                  <button
                    v-if="a.status === 'DRAFT' || a.status === 'REJECTED'"
                    type="button"
                    class="text-action"
                    @click="editArticle(a)"
                  >
                    编辑
                  </button>
                  <button type="button" class="text-action danger" @click="removeArticle(a)">删除</button>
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
    </div>
  </div>
</template>

<style scoped>
.community-page {
  height: 100%;
  overflow-y: auto;
  padding: 32px 32px 64px;
  background: var(--at-canvas);
}

.community-inner {
  max-width: 1180px;
  margin: 0 auto;
}

.community-hero {
  position: relative;
  display: flex;
  align-items: stretch;
  justify-content: space-between;
  gap: 24px;
  overflow: hidden;
  padding: 36px 40px;
  border-radius: 28px;
  background:
    radial-gradient(circle at 92% 10%, rgba(255, 255, 255, 0.95) 0, rgba(255, 255, 255, 0) 32%),
    linear-gradient(135deg, #fff4f3 0%, #ffe5e7 52%, #ffd9df 100%);
}

.hero-copy {
  position: relative;
  z-index: 2;
  max-width: 640px;
}

.eyebrow {
  display: block;
  margin-bottom: 12px;
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.16em;
}

.hero-copy h1 {
  margin: 0 0 14px;
  color: var(--at-text);
  font-size: clamp(28px, 3.4vw, 40px);
  font-weight: 700;
  line-height: 1.18;
  letter-spacing: -1px;
}

.hero-copy p {
  max-width: 500px;
  margin: 0;
  color: #5d4b4d;
  font-size: 14.5px;
  line-height: 1.75;
}

.hero-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 24px;
}

.hero-btn {
  height: 44px;
  padding: 0 20px;
  font-size: 14px;
}

.hero-btn :deep(.app-icon) {
  margin-right: 6px;
}

.hero-btn.ghost {
  border-color: rgba(34, 34, 34, 0.15);
  background: rgba(255, 255, 255, 0.72);
  color: var(--at-text);
}

.hero-note {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-top: 18px;
  color: rgba(34, 34, 34, 0.52);
  font-size: 11.5px;
}

.hero-art {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 230px;
  color: var(--at-primary);
}

.art-orbit {
  position: absolute;
  border-radius: 50%;
  border: 1px solid rgba(255, 56, 92, 0.22);
}

.orbit-one { width: 190px; height: 190px; }
.orbit-two { width: 138px; height: 138px; border-style: dashed; }

.art-word {
  position: absolute;
  color: rgba(34, 34, 34, 0.36);
  font-size: 9px;
  font-weight: 700;
  letter-spacing: 0.18em;
  white-space: nowrap;
}

.art-word-one { top: 16px; right: 4px; }
.art-word-two { bottom: 18px; left: 0; }

.community-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-top: 28px;
}

.tabs {
  display: inline-flex;
  gap: 4px;
  padding: 4px;
  border-radius: 999px;
  background: var(--at-surface-soft);
}

.tab-btn {
  padding: 9px 18px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: var(--at-text-secondary);
  font-size: 13.5px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.18s ease, color 0.18s ease, box-shadow 0.18s ease;
}

.tab-btn:hover { color: var(--at-text); }

.tab-btn.active {
  background: #ffffff;
  color: var(--at-text);
  font-weight: 600;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.09);
}

.toolbar-count {
  color: var(--at-text-muted);
  font-size: 12px;
}

.search-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 22px;
}

.search-input {
  flex: 1 1 320px;
  max-width: 560px;
}

.search-input :deep(.el-input__wrapper) {
  min-height: 46px;
  padding: 0 16px;
  border-radius: 999px;
  box-shadow: 0 0 0 1px var(--at-border) inset;
}

.search-input :deep(.el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 2px var(--at-text) inset;
}

.search-input :deep(.app-icon) { color: var(--at-text-muted); }

.search-btn {
  height: 46px;
  padding: 0 22px;
  border-color: var(--at-text);
  background: var(--at-text);
  color: #ffffff;
  font-weight: 500;
}

.sort-pills {
  display: inline-flex;
  gap: 4px;
  margin-left: auto;
  padding: 4px;
  border-radius: 999px;
  background: var(--at-surface-soft);
}

.sort-btn {
  padding: 7px 14px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: var(--at-text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
}

.sort-btn.active {
  background: #ffffff;
  color: var(--at-text);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
}

.filter-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 14px;
}

.mine-filters { margin-top: 20px; }

.filter-pill {
  padding: 7px 15px;
  border: 1px solid var(--at-border-soft);
  border-radius: 999px;
  background: #ffffff;
  color: var(--at-text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.16s ease;
}

.filter-pill:hover {
  border-color: var(--at-text);
  color: var(--at-text);
}

.filter-pill.active {
  border-color: var(--at-text);
  background: var(--at-text);
  color: #ffffff;
}

.feed-wrap {
  min-height: 260px;
  margin-top: 22px;
}

.article-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 24px;
}

.article-card {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid var(--at-border-soft);
  border-radius: 24px;
  background: #ffffff;
  cursor: pointer;
  transition: transform 0.2s ease, box-shadow 0.2s ease, border-color 0.2s ease;
}

.article-card:hover {
  transform: translateY(-4px);
  border-color: transparent;
  box-shadow: var(--at-shadow);
}

.article-cover {
  position: relative;
  display: flex;
  flex-direction: column;
  min-height: 154px;
  padding: 18px 20px 16px;
  overflow: hidden;
  background:
    radial-gradient(circle at 92% 10%, rgba(255, 255, 255, 0.76) 0, rgba(255, 255, 255, 0) 32%),
    linear-gradient(135deg, #ffe8ec 0%, #fff3ed 56%, #ffffff 100%);
}

.cover-top {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.cover-category {
  padding: 3px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.82);
  color: var(--at-text);
  font-size: 11px;
  font-weight: 600;
}

.cover-status {
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(34, 34, 34, 0.78);
  color: #ffffff;
  font-size: 10.5px;
  font-weight: 600;
}

.cover-status.published { background: #1f7a4d; }
.cover-status.rejected { background: var(--at-error); }

.cover-destination {
  position: relative;
  z-index: 1;
  margin-top: auto;
  color: var(--at-text);
  font-size: 25px;
  font-weight: 600;
  line-height: 1.2;
  letter-spacing: -0.5px;
  display: -webkit-box;
  overflow: hidden;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.cover-icon {
  position: absolute;
  right: 20px;
  bottom: 14px;
  color: rgba(255, 56, 92, 0.34);
}

.ai-flag {
  position: absolute;
  right: 18px;
  top: 52px;
  padding: 3px 9px;
  border: 1px solid rgba(255, 255, 255, 0.9);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.74);
  color: var(--at-primary-active);
  font-size: 10px;
  font-weight: 600;
}

.article-body {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 10px;
  padding: 18px 20px 14px;
}

.article-body h3 {
  margin: 0;
  color: var(--at-text);
  font-size: 16px;
  font-weight: 600;
  line-height: 1.45;
  display: -webkit-box;
  overflow: hidden;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.summary {
  margin: 0;
  color: var(--at-text-secondary);
  font-size: 12.5px;
  line-height: 1.65;
  display: -webkit-box;
  overflow: hidden;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.tag-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.tag {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--at-surface-soft);
  color: var(--at-text-secondary);
  font-size: 11px;
}

.reject-note {
  padding: 8px 10px;
  border-radius: 10px;
  background: var(--at-error-soft);
  color: var(--at-error);
  font-size: 11.5px;
  line-height: 1.55;
}

.article-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--at-border-soft);
}

.author {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}

.author-avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 26px;
  width: 26px;
  height: 26px;
  border-radius: 50%;
  background: var(--at-text);
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
}

.author-name {
  overflow: hidden;
  color: var(--at-text);
  font-size: 12px;
  font-weight: 500;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stats {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex: none;
  color: var(--at-text-muted);
  font-size: 11.5px;
}

.stats span {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}

.mine-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--at-border-soft);
}

.updated {
  color: var(--at-text-muted);
  font-size: 11px;
}

.ops {
  display: inline-flex;
  gap: 12px;
}

.text-action {
  padding: 0;
  border: none;
  background: transparent;
  color: var(--at-text);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}

.text-action:hover { color: var(--at-primary); }
.text-action.danger:hover { color: var(--at-error); }

.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 64px 24px;
  text-align: center;
}

.empty-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 72px;
  height: 72px;
  margin-bottom: 18px;
  border-radius: 50%;
  background: var(--at-primary-light);
  color: var(--at-primary);
}

.empty-state h2 {
  margin: 0 0 8px;
  color: var(--at-text);
  font-size: 21px;
  font-weight: 600;
}

.empty-state p {
  max-width: 420px;
  margin: 0 0 20px;
  color: var(--at-text-secondary);
  font-size: 13px;
  line-height: 1.7;
}

.pager {
  display: flex;
  justify-content: center;
  margin-top: 30px;
}

@media (max-width: 900px) {
  .hero-art { display: none; }
  .community-hero { padding: 28px 24px; }
  .sort-pills { margin-left: 0; }
}

@media (max-width: 700px) {
  .community-page { padding: 18px 14px 48px; }
  .community-hero { border-radius: 22px; padding: 24px 20px; }
  .community-toolbar { align-items: flex-start; flex-direction: column; gap: 10px; }
  .tabs { max-width: 100%; overflow-x: auto; }
  .tab-btn { padding: 8px 14px; white-space: nowrap; }
  .search-row { align-items: stretch; }
  .search-btn { display: none; }
  .article-grid { grid-template-columns: 1fr; gap: 16px; }
}
</style>

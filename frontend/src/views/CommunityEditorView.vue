<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { communityApi } from '@/api'
import type { CommunityArticlePayload, CommunityArticleStatus } from '@/api/types'
import AppIcon from '@/components/AppIcon.vue'
import {
  COMMUNITY_CATEGORIES,
  parseTags,
  renderCommunityMarkdown,
} from '@/utils/community'

interface EditorForm {
  title: string
  summary: string
  category: string
  destination: string
  days: number | undefined
  tags: string
  content: string
}

const route = useRoute()
const router = useRouter()

const articleId = ref<string | null>(null)
const articleStatus = ref<CommunityArticleStatus | null>(null)
const aiGenerated = ref(false)
const rejectReason = ref('')
const loading = ref(false)
const saving = ref(false)
const loadError = ref('')

const form = ref<EditorForm>(emptyForm())

function emptyForm(): EditorForm {
  return {
    title: '',
    summary: '',
    category: '游记攻略',
    destination: '',
    days: undefined,
    tags: '',
    content: '',
  }
}

function reset(): void {
  articleId.value = null
  articleStatus.value = null
  aiGenerated.value = false
  rejectReason.value = ''
  loadError.value = ''
  form.value = emptyForm()
}

const tagList = computed(() => parseTags(form.value.tags))
const livePreview = computed(() => renderCommunityMarkdown(form.value.content || ''))

async function loadArticle(id: string): Promise<void> {
  loading.value = true
  loadError.value = ''
  try {
    const article = await communityApi.detail(id)
    articleId.value = article.id
    articleStatus.value = article.status
    aiGenerated.value = article.aiGenerated
    rejectReason.value = article.rejectReason || ''
    if (!article.canEdit) {
      loadError.value = '当前文章状态不允许编辑（只有草稿或被驳回的文章可以编辑）。'
      return
    }
    form.value = {
      title: article.title,
      summary: article.summary || '',
      category: article.category,
      destination: article.destination || '',
      days: article.days ?? undefined,
      tags: (article.tags || []).join(', '),
      content: article.content || '',
    }
  } catch {
    loadError.value = '文章不存在或你无权编辑。'
  } finally {
    loading.value = false
  }
}

watch(
  () => route.params.id,
  (id) => {
    if (typeof id === 'string' && id.length > 0) {
      void loadArticle(id)
    } else {
      reset()
    }
  },
  { immediate: true },
)

function validate(): boolean {
  const title = form.value.title.trim()
  const content = form.value.content.trim()
  if (!title) {
    ElMessage.warning('请填写标题')
    return false
  }
  if (title.length > 100) {
    ElMessage.warning('标题最多 100 个字符')
    return false
  }
  if (!content) {
    ElMessage.warning('请填写正文')
    return false
  }
  if (form.value.summary.length > 300) {
    ElMessage.warning('摘要最多 300 个字符')
    return false
  }
  if (form.value.destination.trim().length > 64) {
    ElMessage.warning('目的地最多 64 个字符')
    return false
  }
  if (form.value.days !== undefined && (form.value.days < 1 || form.value.days > 60)) {
    ElMessage.warning('天数需在 1–60 之间')
    return false
  }
  if (tagList.value.length > 5) {
    ElMessage.warning('标签最多 5 个')
    return false
  }
  if (tagList.value.some((tag) => tag.length > 16)) {
    ElMessage.warning('每个标签最多 16 个字符')
    return false
  }
  return true
}

function payload(): CommunityArticlePayload {
  return {
    title: form.value.title.trim(),
    summary: form.value.summary.trim(),
    category: form.value.category,
    destination: form.value.destination.trim() || null,
    days: form.value.days ?? null,
    tags: tagList.value.join(','),
    content: form.value.content.trim(),
  }
}

async function saveDraft(): Promise<boolean> {
  if (saving.value || !validate()) return false
  saving.value = true
  try {
    let saved
    if (articleId.value) {
      saved = await communityApi.update(articleId.value, payload())
      ElMessage.success('草稿已保存')
    } else {
      saved = await communityApi.create(payload())
      ElMessage.success('草稿已创建')
      articleId.value = saved.id
      await router.replace(`/community/editor/${saved.id}`)
    }
    articleStatus.value = saved.status
    aiGenerated.value = saved.aiGenerated
    rejectReason.value = saved.rejectReason || ''
    return true
  } catch {
    // 拦截器统一提示
    return false
  } finally {
    saving.value = false
  }
}

async function saveAndSubmit(): Promise<void> {
  if (saving.value || !validate()) return
  saving.value = true
  try {
    let id = articleId.value
    if (id) {
      const saved = await communityApi.update(id, payload())
      id = saved.id
    } else {
      const saved = await communityApi.create(payload())
      id = saved.id
      articleId.value = saved.id
    }
    const submitted = await communityApi.submit(id)
    ElMessage.success('已提交审核，通过后会公开展示')
    await router.push(`/community/articles/${submitted.id}`)
  } catch {
    // 拦截器统一提示
  } finally {
    saving.value = false
  }
}

function goBack(): void {
  if (articleId.value) {
    void router.push(`/community/articles/${articleId.value}`)
  } else {
    void router.push('/community')
  }
}
</script>

<template>
  <div class="editor-page" v-loading="loading">
    <div class="editor-inner">
      <button type="button" class="back" @click="goBack">
        <AppIcon name="arrow-left" :size="15" />返回
      </button>

      <header class="editor-head">
        <span class="eyebrow">{{ articleId ? 'EDIT STORY' : 'NEW STORY' }}</span>
        <h1>{{ articleId ? '编辑游记' : '写一篇游记' }}</h1>
        <p>用 Markdown 记录路线、味道与实用经验。提交后进入审核，通过后才会公开；先审后发是社区的默认规则。</p>
      </header>

      <div v-if="loadError && !loading" class="error-panel">
        <span class="error-icon"><AppIcon name="alert-triangle" :size="24" /></span>
        <h2>{{ loadError }}</h2>
        <el-button type="primary" round @click="goBack">返回社区</el-button>
      </div>

      <template v-else-if="!loading">
        <div v-if="aiGenerated" class="ai-note">
          <AppIcon name="sparkles" :size="16" />
          <span>这篇草稿由已完成行程自动整理，已标记「AI 辅助整理」。请检查并补充你的真实体验后再提交审核，系统不会自动发布。</span>
        </div>
        <div v-if="rejectReason" class="reject-note">
          <AppIcon name="alert-triangle" :size="15" />
          <span>上次审核未通过：{{ rejectReason }}。修改后会回到草稿，可重新提交。</span>
        </div>

        <div class="editor-grid">
          <section class="form-card">
            <div class="field">
              <label>标题</label>
              <el-input
                v-model="form.title"
                maxlength="100"
                show-word-limit
                placeholder="例如：成都三天，吃到不想走"
              />
            </div>

            <div class="field-row">
              <div class="field">
                <label>分类</label>
                <el-select v-model="form.category" style="width: 100%">
                  <el-option v-for="c in COMMUNITY_CATEGORIES" :key="c" :label="c" :value="c" />
                </el-select>
              </div>
              <div class="field">
                <label>目的地</label>
                <el-input v-model="form.destination" maxlength="64" placeholder="城市或地区" />
              </div>
              <div class="field field-narrow">
                <label>天数</label>
                <el-input-number
                  v-model="form.days"
                  :min="1"
                  :max="60"
                  :controls="false"
                  placeholder="可选"
                  style="width: 100%"
                />
              </div>
            </div>

            <div class="field">
              <label>摘要 <span>可选，留空会自动从正文提取</span></label>
              <el-input
                v-model="form.summary"
                type="textarea"
                :rows="2"
                resize="none"
                maxlength="300"
                show-word-limit
                placeholder="一两句话告诉读者这篇游记讲了什么"
              />
            </div>

            <div class="field">
              <label>标签 <span>逗号分隔，最多 5 个，每个不超过 16 字</span></label>
              <el-input v-model="form.tags" placeholder="例如：成都, 美食, 三天两夜" />
            </div>

            <div class="field">
              <label>正文 <span>支持 Markdown 标题、列表、引用、表格</span></label>
              <el-input
                v-model="form.content"
                type="textarea"
                :rows="17"
                resize="vertical"
                maxlength="20000"
                show-word-limit
                placeholder="从一次难忘的经历开始写…&#10;&#10;例如：&#10;## 行前准备&#10;- 住在哪儿方便&#10;- 哪些地方需要提前预约"
              />
            </div>

            <div class="action-bar">
              <span>提交后进入审核，审核通过后公开；发布后可被管理员下架。</span>
              <div class="actions">
                <el-button round @click="goBack">取消</el-button>
                <el-button round :loading="saving" @click="saveDraft">保存草稿</el-button>
                <el-button type="primary" round :loading="saving" @click="saveAndSubmit">
                  保存并提交审核
                </el-button>
              </div>
            </div>
          </section>

          <aside class="preview-card">
            <div class="preview-head">
              <span>实时预览</span>
              <span class="preview-note">Markdown 已经过安全清洗</span>
            </div>
            <div class="preview-meta">
              <span class="category-pill">{{ form.category || '分类' }}</span>
              <span v-if="aiGenerated" class="ai-badge">AI 辅助整理</span>
            </div>
            <h2>{{ form.title || '标题会显示在这里' }}</h2>
            <p class="preview-summary">
              {{ form.summary || '摘要会显示在社区列表卡片上；留空时由系统从正文提取。' }}
            </p>
            <div v-if="form.content.trim()" class="preview-content markdown-body" v-html="livePreview" />
            <p v-else class="preview-empty">在左侧写下正文，这里会实时显示渲染后的样子。</p>
            <div v-if="tagList.length" class="preview-tags">
              <span v-for="tag in tagList" :key="tag">#{{ tag }}</span>
            </div>
          </aside>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.editor-page {
  height: 100%;
  overflow-y: auto;
  padding: 28px 32px 64px;
  background: var(--at-canvas);
}

.editor-inner {
  max-width: 1180px;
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

.editor-head {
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

.editor-head h1 {
  margin: 0 0 8px;
  color: var(--at-text);
  font-size: 32px;
  font-weight: 700;
  letter-spacing: -0.7px;
  line-height: 1.2;
}

.editor-head p {
  margin: 0;
  max-width: 680px;
  color: var(--at-text-secondary);
  font-size: 14px;
  line-height: 1.7;
}

.ai-note,
.reject-note {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-bottom: 14px;
  padding: 12px 16px;
  border-radius: 16px;
  font-size: 13px;
  line-height: 1.65;
}

.ai-note {
  border: 1px solid var(--at-border-soft);
  background: var(--at-surface-soft);
  color: var(--at-text-secondary);
}

.ai-note .app-icon { color: var(--at-primary); margin-top: 2px; flex: none; }

.reject-note {
  border: 1px solid #ffd6dd;
  background: var(--at-error-soft);
  color: var(--at-error);
}

.reject-note .app-icon { margin-top: 2px; flex: none; }

.editor-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.12fr) minmax(0, 0.88fr);
  gap: 24px;
  align-items: start;
}

.form-card,
.preview-card {
  border: 1px solid var(--at-border-soft);
  border-radius: 24px;
  background: #ffffff;
}

.form-card {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 24px 26px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 7px;
  min-width: 0;
}

.field label {
  color: var(--at-text);
  font-size: 13px;
  font-weight: 600;
}

.field label span {
  margin-left: 6px;
  color: var(--at-text-muted);
  font-size: 11.5px;
  font-weight: 400;
}

.field :deep(.el-input__wrapper),
.field :deep(.el-select__wrapper) {
  min-height: 42px;
  border-radius: 10px;
}

.field :deep(.el-textarea__inner) {
  border-radius: 12px;
  font-size: 13.5px;
  line-height: 1.7;
}

.field :deep(.el-input-number) {
  width: 100%;
}

.field :deep(.el-input-number .el-input__wrapper) {
  padding-left: 12px;
  padding-right: 12px;
}

.field-row {
  display: grid;
  grid-template-columns: 1fr 1.25fr 0.75fr;
  gap: 12px;
}

.action-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 6px;
  padding-top: 18px;
  border-top: 1px solid var(--at-border-soft);
}

.action-bar > span {
  max-width: 300px;
  color: var(--at-text-muted);
  font-size: 11.5px;
  line-height: 1.6;
}

.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.preview-card {
  position: sticky;
  top: 20px;
  padding: 22px 24px 24px;
  max-height: calc(100vh - 140px);
  overflow-y: auto;
}

.preview-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 16px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--at-border-soft);
  color: var(--at-text);
  font-size: 12px;
  font-weight: 600;
}

.preview-note {
  color: var(--at-text-muted);
  font-size: 10.5px;
  font-weight: 400;
}

.preview-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.category-pill {
  padding: 4px 11px;
  border-radius: 999px;
  background: var(--at-primary-light);
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 600;
}

.ai-badge {
  padding: 4px 10px;
  border-radius: 999px;
  background: var(--at-text);
  color: #ffffff;
  font-size: 11px;
  font-weight: 500;
}

.preview-card h2 {
  margin: 0 0 8px;
  color: var(--at-text);
  font-size: 24px;
  font-weight: 700;
  line-height: 1.3;
  letter-spacing: -0.4px;
  word-break: break-word;
}

.preview-summary {
  margin: 0 0 18px;
  color: var(--at-text-secondary);
  font-size: 13px;
  line-height: 1.7;
  white-space: pre-wrap;
}

.preview-content {
  padding-top: 16px;
  border-top: 1px solid var(--at-border-soft);
  font-size: 13.5px;
  line-height: 1.8;
  color: var(--at-body);
  word-break: break-word;
}

.preview-content :deep(h1) {
  margin: 0 0 12px;
  font-size: 22px;
  font-weight: 700;
  color: var(--at-text);
}

.preview-content :deep(h2) {
  margin: 20px 0 8px;
  font-size: 18px;
  font-weight: 600;
  color: var(--at-text);
}

.preview-empty {
  margin: 0;
  padding: 28px 2px;
  color: var(--at-text-muted);
  font-size: 12.5px;
  line-height: 1.7;
  text-align: center;
}

.preview-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px solid var(--at-border-soft);
}

.preview-tags span {
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--at-surface-soft);
  color: var(--at-text-secondary);
  font-size: 11px;
}

.error-panel {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 56px 20px;
  border: 1px solid var(--at-border-soft);
  border-radius: 24px;
  background: var(--at-surface-soft);
  text-align: center;
}

.error-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 62px;
  height: 62px;
  margin-bottom: 14px;
  border-radius: 50%;
  background: var(--at-primary-light);
  color: var(--at-primary);
}

.error-panel h2 {
  margin: 0 0 18px;
  color: var(--at-text);
  font-size: 19px;
  font-weight: 600;
}

@media (max-width: 960px) {
  .editor-grid { grid-template-columns: 1fr; }
  .preview-card { position: static; max-height: none; }
}

@media (max-width: 720px) {
  .editor-page { padding: 16px 14px 48px; }
  .editor-head h1 { font-size: 27px; }
  .form-card { padding: 20px 16px; border-radius: 20px; }
  .preview-card { padding: 18px 16px; border-radius: 20px; }
  .field-row { grid-template-columns: 1fr 1fr; }
  .field-narrow { grid-column: span 2; }
  .action-bar { align-items: flex-start; flex-direction: column; }
  .actions { width: 100%; justify-content: flex-end; }
}
</style>

import DOMPurify from 'dompurify'
import { marked } from 'marked'
import type { CommunityArticleStatus } from '@/api/types'

export const COMMUNITY_CATEGORIES = ['游记攻略', '美食', '住宿', '交通', '行程灵感', '其他'] as const

const STATUS_TEXT: Record<CommunityArticleStatus, string> = {
  DRAFT: '草稿',
  PENDING: '待审核',
  PUBLISHED: '已发布',
  REJECTED: '未通过',
  ARCHIVED: '已下架',
}

export function communityStatusText(status: string): string {
  return STATUS_TEXT[status as CommunityArticleStatus] ?? status
}

export function communityStatusClass(status: string): string {
  return status.toLowerCase()
}

/** 本地时间展示：社区列表只需要到分钟。 */
export function formatCommunityTime(value?: string | null): string {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function communityInitial(name?: string | null): string {
  const text = (name || '旅').trim()
  return text.slice(0, 1).toUpperCase()
}

/**
 * 社区 UGC 的 Markdown 渲染：先用 marked 解析，再用 DOMPurify 按白名单清洗。
 * 文章内容由用户填写，绝不能直接 v-html 原始 HTML。
 */
if (typeof window !== 'undefined') {
  DOMPurify.addHook('afterSanitizeAttributes', (node) => {
    if (node.tagName === 'A') {
      node.setAttribute('target', '_blank')
      node.setAttribute('rel', 'noopener noreferrer nofollow')
    }
  })
}

export function renderCommunityMarkdown(markdown: string): string {
  const html = marked.parse(markdown || '', { async: false, breaks: true, gfm: true }) as string
  return DOMPurify.sanitize(html, {
    ALLOWED_TAGS: [
      'p', 'br', 'h1', 'h2', 'h3', 'h4', 'ul', 'ol', 'li', 'strong', 'em', 'del',
      'blockquote', 'code', 'pre', 'hr', 'table', 'thead', 'tbody', 'tr', 'th', 'td', 'a',
    ],
    ALLOWED_ATTR: ['href', 'title', 'target', 'rel'],
    FORBID_TAGS: ['script', 'style', 'iframe', 'object', 'embed', 'form', 'input', 'button', 'svg', 'math'],
    ALLOW_DATA_ATTR: false,
  })
}

/** 把标签输入串规范化为数组（只用于展示与预览，最终校验仍在后端）。 */
export function parseTags(raw: string): string[] {
  return Array.from(
    new Set(
      String(raw || '')
        .split(/[,，]/)
        .map((s) => s.trim().replace(/^#+/, '').trim())
        .filter(Boolean),
    ),
  )
}

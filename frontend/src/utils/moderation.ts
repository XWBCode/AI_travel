/**
 * 举报/申诉展示规则的纯函数（可在 Node 下直接测试，不依赖浏览器）。
 * 文案与后端错误码/枚举保持一一对应；未知值回退为原始字符串，不显示 undefined。
 */
import type {
  CommunityAppealStatus,
  CommunityReportReasonCode,
  CommunityReportRisk,
  CommunityReportStatus,
} from '../api/types'

export interface ReportReasonOption {
  value: CommunityReportReasonCode
  label: string
  hint: string
  risk: CommunityReportRisk
}

export const REPORT_REASONS: ReportReasonOption[] = [
  { value: 'ILLEGAL', label: '违法或危险行为', hint: '违法违规、威胁人身安全等', risk: 'HIGH' },
  { value: 'PORNOGRAPHY', label: '色情低俗', hint: '色情、低俗或不当暗示', risk: 'HIGH' },
  { value: 'VIOLENCE', label: '暴力、自伤或恐怖内容', hint: '暴力、自伤、恐怖主义等', risk: 'HIGH' },
  { value: 'PRIVACY', label: '泄露个人隐私', hint: '身份证、手机号、住址、他人照片等', risk: 'HIGH' },
  { value: 'FRAUD_AD', label: '广告诈骗或站外导流', hint: '刷单、虚假宣传、诱导站外交易等', risk: 'MEDIUM' },
  { value: 'FALSE_INFO', label: '不实信息', hint: '可能误导旅行安全或消费的虚假信息', risk: 'MEDIUM' },
  { value: 'INFRINGEMENT', label: '侵权内容', hint: '抄袭、盗用他人图文等', risk: 'MEDIUM' },
  { value: 'AI_LABEL_MISSING', label: 'AI 辅助内容缺少标识', hint: 'AI 辅助整理但未明确标注', risk: 'LOW' },
  { value: 'OTHER', label: '其他', hint: '请补充说明具体问题', risk: 'LOW' },
]

const REASON_LABELS: Record<string, string> = Object.fromEntries(
  REPORT_REASONS.map((reason) => [reason.value, reason.label]),
)

const RISK_LABELS: Record<string, string> = {
  HIGH: '高风险',
  MEDIUM: '中风险',
  LOW: '低风险',
}

const REPORT_STATUS_LABELS: Record<string, string> = {
  PENDING: '待处理',
  RESOLVED: '已处理',
  DISMISSED: '不受理',
}

const DECISION_LABELS: Record<string, string> = {
  DISMISS: '不受理',
  REMOVE_COMMENT: '删除评论',
  TAKEDOWN_ARTICLE: '下架文章',
}

const APPEAL_STATUS_LABELS: Record<string, string> = {
  PENDING_REVIEW: '待复核',
  UPHELD: '维持原处置',
  OVERTURNED: '撤销并恢复',
}

const ACTION_LABELS: Record<string, string> = {
  ARTICLE_TAKEDOWN: '下架文章',
  COMMENT_REMOVE: '删除评论',
  ARTICLE_APPROVE: '通过文章',
  ARTICLE_REJECT: '驳回文章',
  ARTICLE_RESTORE: '恢复文章',
  COMMENT_APPROVE: '评论通过',
  COMMENT_RESTORE: '恢复评论',
  REPORT_DISMISS: '举报不受理',
  REPORT_RESOLVE: '举报处置',
  APPEAL_REVIEW: '申诉复核',
}

const TARGET_LABELS: Record<string, string> = {
  ARTICLE: '文章',
  COMMENT: '评论',
  REPORT: '举报',
  APPEAL: '申诉',
}

const COMMENT_STATUS_LABELS: Record<string, string> = {
  PENDING: '待复核',
  PUBLISHED: '已发布',
  REJECTED: '已驳回',
}

function labelOr(map: Record<string, string>, value?: string | null, fallback = '—'): string {
  if (!value) return fallback
  return map[value] ?? value
}

export function reportReasonLabel(code?: string | null): string {
  return labelOr(REASON_LABELS, code)
}

export function reportRiskLabel(risk?: string | null): string {
  return labelOr(RISK_LABELS, risk)
}

export function reportStatusLabel(status?: string | null): string {
  return labelOr(REPORT_STATUS_LABELS, status)
}

export function reportDecisionLabel(decision?: string | null): string {
  return labelOr(DECISION_LABELS, decision)
}

export function appealStatusLabel(status?: string | null): string {
  return labelOr(APPEAL_STATUS_LABELS, status)
}

export function moderationActionLabel(action?: string | null): string {
  return labelOr(ACTION_LABELS, action)
}

export function moderationTargetLabel(targetType?: string | null): string {
  return labelOr(TARGET_LABELS, targetType)
}

export function commentStatusLabel(status?: string | null): string {
  return labelOr(COMMENT_STATUS_LABELS, status)
}

export function commentStatusClass(status?: string | null): string {
  return (status || '').toLowerCase()
}

/** 一条规则命中的展示文案：规则名称（规则版本）：命中片段。 */
export function moderationHitText(hit: {
  code?: string | null
  name?: string | null
  ruleVersion?: string | null
  evidence?: string | null
}): string {
  const name = hit.name || hit.code || '未知规则'
  const version = hit.ruleVersion ? `（规则 ${hit.ruleVersion}）` : ''
  const evidence = hit.evidence ? `：${hit.evidence}` : ''
  return `${name}${version}${evidence}`
}

export function reportRiskClass(risk?: string | null): string {
  return (risk || '').toLowerCase()
}

export function reportStatusClass(status?: string | null): string {
  return (status || '').toLowerCase()
}

export function appealStatusClass(status?: string | null): string {
  return (status || '').toLowerCase()
}

/** 举报说明校验（与后端规则一致）：OTHER 必填，最长 500 字符。返回空串表示通过。 */
export function reportDetailError(reasonCode: CommunityReportReasonCode, detail: string): string {
  const text = String(detail || '').trim()
  if (reasonCode === 'OTHER' && !text) return '选择「其他」时请填写补充说明'
  if (text.length > 500) return '补充说明最多 500 个字符'
  return ''
}

/** 申诉期限提示：剩余天数向上取整；不足 1 小时按 1 小时显示；已过期明确提示。 */
export function appealDeadlineText(deadline?: string | null, now: Date = new Date()): string {
  if (!deadline) return ''
  const end = new Date(deadline)
  if (Number.isNaN(end.getTime())) return ''
  const remain = end.getTime() - now.getTime()
  if (remain <= 0) return '申诉期限已过'
  const days = Math.floor(remain / 86400000)
  if (days >= 1) return `剩余 ${days} 天`
  const hours = Math.ceil(remain / 3600000)
  return `剩余 ${Math.max(hours, 1)} 小时`
}

export function reportStatusTone(status?: string | null): string {
  switch (status) {
    case 'PENDING':
    case 'PENDING_REVIEW':
      return 'pending'
    case 'RESOLVED':
    case 'UPHELD':
      return 'done'
    case 'DISMISSED':
      return 'muted'
    case 'OVERTURNED':
      return 'restored'
    default:
      return 'muted'
  }
}

export type { CommunityAppealStatus, CommunityReportStatus }

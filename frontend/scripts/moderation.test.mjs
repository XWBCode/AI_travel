/**
 * 举报/申诉展示规则纯函数测试（Node 直接运行，不需要浏览器）。
 * 运行：npm run test:moderation
 */
import {
  REPORT_REASONS,
  appealDeadlineText,
  appealStatusLabel,
  commentStatusLabel,
  moderationActionLabel,
  moderationHitText,
  moderationTargetLabel,
  reportDecisionLabel,
  reportDetailError,
  reportReasonLabel,
  reportRiskLabel,
  reportStatusLabel,
} from '../src/utils/moderation.ts'

let failures = 0

function check(name, actual, expected) {
  const ok = JSON.stringify(actual) === JSON.stringify(expected)
  if (!ok) failures++
  console.log(
    `${ok ? 'PASS' : 'FAIL'} ${name}` +
      (ok ? '' : ` -> ${JSON.stringify(actual)} != ${JSON.stringify(expected)}`),
  )
}

// ---------- 原因/风险映射 ----------
check('举报类型共 9 类', REPORT_REASONS.length, 9)
check('举报类型代码唯一', new Set(REPORT_REASONS.map((r) => r.value)).size, 9)
check('高风险含违法', REPORT_REASONS.find((r) => r.value === 'ILLEGAL').risk, 'HIGH')
check('OTHER 为低风险', REPORT_REASONS.find((r) => r.value === 'OTHER').risk, 'LOW')
check('原因文案', reportReasonLabel('PRIVACY'), '泄露个人隐私')
check('未知原因回退原值', reportReasonLabel('SOMETHING_NEW'), 'SOMETHING_NEW')
check('空原因不显示 undefined', reportReasonLabel(null), '—')
check('风险文案', reportRiskLabel('HIGH'), '高风险')
check('未知风险回退原值', reportRiskLabel('CRITICAL'), 'CRITICAL')

// ---------- 状态/决策/动作 ----------
check('举报状态：待处理', reportStatusLabel('PENDING'), '待处理')
check('举报状态：已处理', reportStatusLabel('RESOLVED'), '已处理')
check('举报状态：不受理', reportStatusLabel('DISMISSED'), '不受理')
check('处置决策：不受理', reportDecisionLabel('DISMISS'), '不受理')
check('处置决策：删评论', reportDecisionLabel('REMOVE_COMMENT'), '删除评论')
check('处置决策：下架文章', reportDecisionLabel('TAKEDOWN_ARTICLE'), '下架文章')
check('申诉状态：待复核', appealStatusLabel('PENDING_REVIEW'), '待复核')
check('申诉状态：维持', appealStatusLabel('UPHELD'), '维持原处置')
check('申诉状态：撤销恢复', appealStatusLabel('OVERTURNED'), '撤销并恢复')
check('未知申诉状态回退原值', appealStatusLabel('NEW_STATE'), 'NEW_STATE')
check('审核动作：下架', moderationActionLabel('ARTICLE_TAKEDOWN'), '下架文章')
check('审核动作：评论删除', moderationActionLabel('COMMENT_REMOVE'), '删除评论')
check('审核动作：申诉复核', moderationActionLabel('APPEAL_REVIEW'), '申诉复核')
check('审核动作：评论通过', moderationActionLabel('COMMENT_APPROVE'), '评论通过')
check('对象类型：文章', moderationTargetLabel('ARTICLE'), '文章')
check('对象类型：举报', moderationTargetLabel('REPORT'), '举报')

// ---------- 评论状态与规则命中 ----------
check('评论状态：待复核', commentStatusLabel('PENDING'), '待复核')
check('评论状态：已发布', commentStatusLabel('PUBLISHED'), '已发布')
check('评论状态：已驳回', commentStatusLabel('REJECTED'), '已驳回')
check('未知评论状态回退原值', commentStatusLabel('ARCHIVED'), 'ARCHIVED')
check(
  '规则命中文案：名称+版本+证据',
  moderationHitText({ code: 'CONTACT_PHONE', name: '联系方式（手机号）', ruleVersion: 'v1', evidence: '138****00' }),
  '联系方式（手机号）（规则 v1）：138****00',
)
check(
  '规则命中文案：无证据不拖尾',
  moderationHitText({ code: 'FRAUD_SERVICE', name: '刷单、返现或非法代办', ruleVersion: 'v1', evidence: null }),
  '刷单、返现或非法代办（规则 v1）',
)
check('规则命中文案：无名称回退 code', moderationHitText({ code: 'TEST_RULE', name: null, ruleVersion: null, evidence: '' }), 'TEST_RULE')

// ---------- 举报说明校验 ----------
check('OTHER 无说明被拒', reportDetailError('OTHER', '   '), '选择「其他」时请填写补充说明')
check('OTHER 有说明通过', reportDetailError('OTHER', '具体问题'), '')
check('非 OTHER 可不填说明', reportDetailError('ILLEGAL', ''), '')
check('说明超长被拒', reportDetailError('ILLEGAL', 'x'.repeat(501)), '补充说明最多 500 个字符')
check('说明 500 字通过', reportDetailError('ILLEGAL', 'x'.repeat(500)), '')

// ---------- 申诉期限文案 ----------
const NOW = new Date(2026, 11, 30, 12, 0, 0)
check('剩余 2 天', appealDeadlineText('2026-12-32T12:00:00', NOW), '')
check('剩余 2 天（合法日期）', appealDeadlineText('2027-01-01T12:00:00', NOW), '剩余 2 天')
check('剩余 1 天', appealDeadlineText('2026-12-31T13:00:00', NOW), '剩余 1 天')
check('不足 1 天显示小时', appealDeadlineText('2026-12-30T13:00:00', NOW), '剩余 1 小时')
check('不足 1 小时按 1 小时', appealDeadlineText('2026-12-30T12:20:00', NOW), '剩余 1 小时')
check('已过期', appealDeadlineText('2026-12-30T11:59:59', NOW), '申诉期限已过')
check('截止此刻视为过期', appealDeadlineText('2026-12-30T12:00:00', NOW), '申诉期限已过')
check('空值不炸', appealDeadlineText(null, NOW), '')
check('非法字符串不炸', appealDeadlineText('not-a-date', NOW), '')

if (failures > 0) {
  console.log(`\n${failures} 项失败`)
  process.exit(1)
}
console.log('\n全部通过')

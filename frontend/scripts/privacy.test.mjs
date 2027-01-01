/** 账号隐私页期限文案纯函数测试；运行：npm run test:privacy */
import { deletionDeadlineText, remainingText } from '../src/utils/account.ts'

let failures = 0
function check(name, actual, expected) {
  const ok = JSON.stringify(actual) === JSON.stringify(expected)
  if (!ok) failures++
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}` + (ok ? '' : ` -> ${JSON.stringify(actual)} != ${JSON.stringify(expected)}`))
}
const NOW = new Date(2027, 0, 1, 12, 0, 0)
check('剩余 7 天（整 7 天）', remainingText('2027-01-08T12:00:00', NOW), '剩余 7 天')
check('剩余 7 天（6 天 23 小时向下取整为 6 天）', remainingText('2027-01-08T11:00:00', NOW), '剩余 6 天')
check('不足 1 天显示小时', remainingText('2027-01-01T13:30:00', NOW), '剩余 1 小时')
check('不足 1 小时显示分钟', remainingText('2027-01-01T12:20:00', NOW), '剩余 20 分钟')
check('不足 1 分钟按 1 分钟', remainingText('2027-01-01T12:00:10', NOW), '剩余 1 分钟')
check('已到期', remainingText('2027-01-01T11:59:59', NOW), '已到期')
check('空值不炸', remainingText(null, NOW), '')
check('非法值不炸', remainingText('not-a-date', NOW), '')
check('带 T 本地时间按本地解析', remainingText('2027-01-02T12:00:00', NOW), '剩余 1 天')
check('冷静期截止文案', deletionDeadlineText('2027-01-08T09:05:00'), '2027-01-08 09:05')
check('冷静期截止空值', deletionDeadlineText(null), '')
if (failures > 0) { console.log(`\n${failures} 项失败`); process.exit(1) }
console.log('\n全部通过')

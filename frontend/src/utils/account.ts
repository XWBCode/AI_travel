/** 账号隐私页的期限文案（纯函数，可在 Node 下测试）。 */

function parseLocal(iso: string): Date {
  const trimmed = iso.replace('T', ' ').replace(/(\.\d{3})\d+/, '$1')
  return new Date(trimmed)
}

/** 距离截止时间还剩多久：天/小时/分钟；已到期返回「已到期」，空值/非法返回空串。 */
export function remainingText(deadline?: string | null, now: Date = new Date()): string {
  if (!deadline) return ''
  const end = parseLocal(deadline)
  if (Number.isNaN(end.getTime())) return ''
  const remain = end.getTime() - now.getTime()
  if (remain <= 0) return '已到期'
  const days = Math.floor(remain / 86400000)
  if (days >= 1) return `剩余 ${days} 天`
  const hours = Math.floor(remain / 3600000)
  if (hours >= 1) return `剩余 ${hours} 小时`
  const minutes = Math.max(1, Math.ceil(remain / 60000))
  return `剩余 ${minutes} 分钟`
}

/** 注销冷静期截止说明：保留完整时间，便于用户截图/记录。 */
export function deletionDeadlineText(executeAt?: string | null): string {
  if (!executeAt) return ''
  const d = parseLocal(executeAt)
  if (Number.isNaN(d.getTime())) return executeAt
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

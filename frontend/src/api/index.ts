import http from './http'
import { newRequestId } from './stream'
import type {
  ApiResult,
  AdminAuditLogVO,
  AppealReviewPayload,
  AuditVerifyVO,
  BootstrapStatus,
  CommentReviewPayload,
  CommunityAppealAdminVO,
  CommunityAppealCreatePayload,
  CommunityAppealVO,
  CommunityArticleDetail,
  CommunityArticlePayload,
  CommunityArticleSummary,
  CommunityComment,
  CommunityModerationActionVO,
  CommunityReaction,
  CommunityReportAdminVO,
  CommunityReportPayload,
  CommunityReportVO,
  DeletionRequestVO,
  ExportTicketVO,
  ModerationAuditLogVO,
  PendingCommentVO,
  ResolveReportPayload,
  RoleChangePayload,
  RoleChangeVO,
  RoleReviewPayload,
  Id,
  LoginResponse,
  MessageVO,
  NotificationPageVO,
  PageResult,
  AdjustmentConfirmResult,
  PlanAdjustmentVO,
  PlanProgressVO,
  PlanRollbackResult,
  PlanSummaryVO,
  PlanTodayVO,
  PlanUpdatePayload,
  PlanVersionVO,
  PlanWeatherVO,
  SessionVO,
  TravelPlan,
  UserVO,
} from './types'

export const authApi = {
  login: (username: string, password: string) =>
    http.post<ApiResult<LoginResponse>>('/auth/login', { username, password }).then((r) => r.data.data),

  register: (username: string, password: string, nickname?: string) =>
    http.post<ApiResult<UserVO>>('/auth/register', { username, password, nickname }).then((r) => r.data.data),

  me: () => http.get<ApiResult<UserVO>>('/auth/me').then((r) => r.data.data),
}

/** 账号隐私（S4-1）：注销、撤回、数据导出。 */
export const accountApi = {
  requestDeletion: (password: string) =>
    http.post<ApiResult<DeletionRequestVO>>('/account/deletion', { password }).then((r) => r.data.data),

  cancelDeletion: (username: string, password: string) =>
    http
      .post<ApiResult<string>>('/account/deletion/cancel', { username, password })
      .then((r) => r.data.data),

  exportData: (password: string) =>
    http.post<ApiResult<ExportTicketVO>>('/account/export', { password }).then((r) => r.data.data),
}

export const chatApi = {
  listSessions: () => http.get<ApiResult<SessionVO[]>>('/chat/sessions').then((r) => r.data.data),

  // sessionId 是雪花 ID 字符串，直接拼进路径，不要转 Number
  listMessages: (sessionId: Id) =>
    http.get<ApiResult<MessageVO[]>>(`/chat/sessions/${sessionId}/messages`).then((r) => r.data.data),

  renameSession: (sessionId: Id, title: string) =>
    http.patch<ApiResult<void>>(`/chat/sessions/${sessionId}`, { title }).then((r) => r.data),

  deleteSession: (sessionId: Id) =>
    http.delete<ApiResult<void>>(`/chat/sessions/${sessionId}`).then((r) => r.data),
}

/**
 * 计划接口。所有 id 都是雪花 ID 字符串，直接拼路径，不要转 Number
 * （19 位超出 JS 安全整数，转了就查不到）。
 */
export const plansApi = {
  list: (params: { page?: number; size?: number; status?: string } = {}) =>
    http
      .get<ApiResult<PageResult<PlanSummaryVO>>>('/plans', { params })
      .then((r) => r.data.data),

  detail: (id: Id) => http.get<ApiResult<TravelPlan>>(`/plans/${id}`).then((r) => r.data.data),

  versions: (id: Id) =>
    http.get<ApiResult<PlanVersionVO[]>>(`/plans/${id}/versions`).then((r) => r.data.data),

  /**
   * 编辑草稿基础信息。只有 DRAFT 能改，且必须带 baseVersion——
   * 版本不一致会被后端拒绝（30104），这是「两个标签页同时改」时的保护。
   */
  update: (id: Id, payload: PlanUpdatePayload) =>
    http.patch<ApiResult<TravelPlan>>(`/plans/${id}`, payload).then((r) => r.data.data),

  // 状态流转：后端按状态机拒绝非法跃迁，前端不做二次判断，只展示报错
  confirm: (id: Id) => http.post<ApiResult<void>>(`/plans/${id}/confirm`).then((r) => r.data),
  /**
   * 开始行程。带 startDate 表示用户确认了出发日——计划没有出发日时，
   * 这是唯一能把「第几天」钉到真实日期的入口；不传则沿用计划原值或服务端当天。
   */
  start: (id: Id, startDate?: string) =>
    http.post<ApiResult<void>>(`/plans/${id}/start`, startDate ? { startDate } : undefined).then((r) => r.data),
  complete: (id: Id) => http.post<ApiResult<void>>(`/plans/${id}/complete`).then((r) => r.data),
  cancel: (id: Id) => http.post<ApiResult<void>>(`/plans/${id}/cancel`).then((r) => r.data),

  /** 执行进度。任何状态可读，草稿阶段返回全 0 */
  progress: (id: Id) =>
    http.get<ApiResult<PlanProgressVO>>(`/plans/${id}/progress`).then((r) => r.data.data),

  /**
   * 计划天气（M3-1）。
   *
   * 注意：**降级不抛异常**。后端用 `available=false + reason` 表达"暂时没有天气"，
   * 所以这里不做 catch 分支的文案——调用方拿到的永远是一个可判断的对象。
   * 只有鉴权失败/计划不属于当前用户才会 reject（那是真的错误，页面本来就该失败）。
   */
  weather: (id: Id) =>
    http.get<ApiResult<PlanWeatherVO>>(`/plans/${id}/weather`).then((r) => r.data.data),

  /**
   * 当日执行视图。date 传本机今天（YYYY-MM-DD）：服务端时区与用户所在时区可能差一天，
   * 用服务器时间算会让跨时区用户在深夜看到昨天的行程。
   */
  today: (id: Id, date?: string) =>
    http
      .get<ApiResult<PlanTodayVO>>(`/plans/${id}/today`, { params: date ? { date } : undefined })
      .then((r) => r.data.data),

  /**
   * 勾选 / 取消勾选行程项，返回最新进度。
   * 后端幂等（uk_plan_item + ON DUPLICATE KEY），重复点不会产生重复行；
   * 只有「进行中」能写，其他状态返回 30103。
   */
  markProgress: (id: Id, itemId: Id, completed: boolean) =>
    http
      .post<ApiResult<PlanProgressVO>>(`/plans/${id}/progress`, { itemId, completed })
      .then((r) => r.data.data),

  /**
   * 回滚到指定版本。返回回滚后的详情——前端不用「回滚成功再拉一次详情」，
   * 两次请求之间页面会短暂显示旧内容，看起来像回滚没生效。
   */
  rollback: (id: Id, versionNo: number) =>
    http
      .post<ApiResult<PlanRollbackResult>>(`/plans/${id}/versions/${versionNo}/rollback`)
      .then((r) => r.data.data),

  /**
   * 让 AI 基于当前计划生成调整建议（R-23）。
   *
   * 只产出建议，不改计划：真正的写入发生在确认之后。所以这里慢一点（模型思考）
   * 不会影响任何已有数据，用户可以放心等。
   *
   * `clientRequestId` 是幂等键：同一次用户意图的重试必须复用同一个 ID，
   * 否则后端会把它当成两次新请求，落下两条待确认建议。调用方不传时自动生成——
   * 那等于「不重试也幂等」，只挡住网络层的自动重发，挡不住用户手动再点一次。
   */
  proposeAdjustment: (id: Id, instruction: string, clientRequestId: string = newRequestId()) =>
    http
      .post<ApiResult<PlanAdjustmentVO>>(`/plans/${id}/adjustments`, { instruction, clientRequestId })
      .then((r) => r.data.data),

  /** 确认调整：由 Java 应用增量操作并生成新版本 */
  confirmAdjustment: (id: Id, adjustmentId: string) =>
    http
      .post<ApiResult<AdjustmentConfirmResult>>(`/plans/${id}/adjustments/${adjustmentId}/confirm`)
      .then((r) => r.data.data),

  /** 放弃建议：不改计划、不产生版本 */
  rejectAdjustment: (id: Id, adjustmentId: string, reason?: string) =>
    http
      .post<ApiResult<void>>(`/plans/${id}/adjustments/${adjustmentId}/reject`, { reason })
      .then((r) => r.data),

  /** 最近若干条建议（含已处理），用于回看 */
  adjustments: (id: Id) =>
    http.get<ApiResult<PlanAdjustmentVO[]>>(`/plans/${id}/adjustments`).then((r) => r.data.data),
}

/**
 * 站内通知（R-30）。所有请求都带 `skipErrorToast`：
 * 轮询失败时顶栏的健康灯已经说明问题了，再每 30 秒弹一次红条毫无意义。
 */
export const notificationsApi = {
  list: (params: { page?: number; size?: number; unreadOnly?: boolean } = {}) =>
    http
      .get<ApiResult<NotificationPageVO>>('/notifications', { params, skipErrorToast: true })
      .then((r) => r.data.data),

  /** 标记单条已读；返回操作后的未读数，前端直接拿去更新红点 */
  markRead: (id: Id) =>
    http
      .post<ApiResult<number>>(`/notifications/${id}/read`, undefined, { skipErrorToast: true })
      .then((r) => r.data.data),

  markAllRead: () =>
    http
      .post<ApiResult<number>>('/notifications/read-all', undefined, { skipErrorToast: true })
      .then((r) => r.data.data),
}

/**
 * 旅行社区（M4+ 社区 MVP）。
 * 所有 id 仍是雪花 ID 字符串，直接拼路径；作者/管理员权限由后端校验。
 */
export const communityApi = {
  list: (
    params: {
      page?: number
      size?: number
      category?: string
      keyword?: string
      sort?: 'latest' | 'hot'
    } = {},
  ) =>
    http
      .get<ApiResult<PageResult<CommunityArticleSummary>>>('/community/articles', { params })
      .then((r) => r.data.data),

  detail: (id: Id) =>
    http.get<ApiResult<CommunityArticleDetail>>(`/community/articles/${id}`).then((r) => r.data.data),

  create: (payload: CommunityArticlePayload) =>
    http.post<ApiResult<CommunityArticleDetail>>('/community/articles', payload).then((r) => r.data.data),

  update: (id: Id, payload: CommunityArticlePayload) =>
    http.put<ApiResult<CommunityArticleDetail>>(`/community/articles/${id}`, payload).then((r) => r.data.data),

  submit: (id: Id) =>
    http.post<ApiResult<CommunityArticleDetail>>(`/community/articles/${id}/submit`).then((r) => r.data.data),

  remove: (id: Id) => http.delete<ApiResult<void>>(`/community/articles/${id}`).then((r) => r.data),

  fromPlan: (planId: Id) =>
    http
      .post<ApiResult<CommunityArticleDetail>>(`/community/articles/from-plan/${planId}`)
      .then((r) => r.data.data),

  mine: (params: { page?: number; size?: number; status?: string } = {}) =>
    http
      .get<ApiResult<PageResult<CommunityArticleSummary>>>('/community/me/articles', { params })
      .then((r) => r.data.data),

  favorites: (params: { page?: number; size?: number } = {}) =>
    http
      .get<ApiResult<PageResult<CommunityArticleSummary>>>('/community/me/favorites', { params })
      .then((r) => r.data.data),

  like: (id: Id) =>
    http.post<ApiResult<CommunityReaction>>(`/community/articles/${id}/like`).then((r) => r.data.data),

  unlike: (id: Id) =>
    http.delete<ApiResult<CommunityReaction>>(`/community/articles/${id}/like`).then((r) => r.data.data),

  favorite: (id: Id) =>
    http.post<ApiResult<CommunityReaction>>(`/community/articles/${id}/favorite`).then((r) => r.data.data),

  unfavorite: (id: Id) =>
    http.delete<ApiResult<CommunityReaction>>(`/community/articles/${id}/favorite`).then((r) => r.data.data),

  comments: (id: Id, params: { page?: number; size?: number } = {}) =>
    http
      .get<ApiResult<PageResult<CommunityComment>>>(`/community/articles/${id}/comments`, { params })
      .then((r) => r.data.data),

  addComment: (id: Id, content: string) =>
    http
      .post<ApiResult<CommunityComment>>(`/community/articles/${id}/comments`, { content })
      .then((r) => r.data.data),

  removeComment: (commentId: Id) =>
    http.delete<ApiResult<void>>(`/community/comments/${commentId}`).then((r) => r.data),

  adminList: (params: { page?: number; size?: number; status?: string } = {}) =>
    http
      .get<ApiResult<PageResult<CommunityArticleSummary>>>('/community/admin/articles', { params })
      .then((r) => r.data.data),

  approve: (id: Id) => http.post<ApiResult<void>>(`/community/admin/articles/${id}/approve`).then((r) => r.data),

  reject: (id: Id, reason: string) =>
    http
      .post<ApiResult<void>>(`/community/admin/articles/${id}/reject`, { reason })
      .then((r) => r.data),

  takedown: (id: Id, reason?: string) =>
    http
      .post<ApiResult<void>>(`/community/admin/articles/${id}/takedown`, { reason: reason ?? '' })
      .then((r) => r.data),

  // ---------- 管理员治理（M4-1 S2-2） ----------
  bootstrapStatus: () =>
    http.get<ApiResult<BootstrapStatus>>('/community/admin/bootstrap-status').then((r) => r.data.data),

  bootstrapPrimary: (password: string, token: string) =>
    http
      .post<ApiResult<BootstrapStatus>>(
        '/community/admin/bootstrap/primary',
        { password },
        { headers: { 'X-Bootstrap-Token': token } },
      )
      .then((r) => r.data.data),

  bootstrapSecondary: (password: string, token: string) =>
    http
      .post<ApiResult<BootstrapStatus>>(
        '/community/admin/bootstrap/secondary',
        { password },
        { headers: { 'X-Bootstrap-Token': token } },
      )
      .then((r) => r.data.data),

  roleRequests: (params: { page?: number; size?: number; status?: string } = {}) =>
    http
      .get<ApiResult<PageResult<RoleChangeVO>>>('/community/admin/role-requests', { params })
      .then((r) => r.data.data),

  createRoleRequest: (payload: RoleChangePayload) =>
    http
      .post<ApiResult<RoleChangeVO>>('/community/admin/role-requests', payload)
      .then((r) => r.data.data),

  reviewRoleRequest: (id: Id, payload: RoleReviewPayload) =>
    http
      .post<ApiResult<RoleChangeVO>>(`/community/admin/role-requests/${id}/review`, payload)
      .then((r) => r.data.data),

  acceptInvite: (code: string, password: string) =>
    http
      .post<ApiResult<RoleChangeVO>>('/community/admin/role-requests/accept', { code, password })
      .then((r) => r.data.data),

  audit: (params: { page?: number; size?: number } = {}) =>
    http
      .get<ApiResult<PageResult<AdminAuditLogVO>>>('/community/admin/audit', { params })
      .then((r) => r.data.data),

  verifyAudit: (expectedHeadHash?: string) =>
    http
      .get<ApiResult<AuditVerifyVO>>('/community/admin/audit/verify', {
        params: expectedHeadHash ? { expectedHeadHash } : {},
      })
      .then((r) => r.data.data),

  // ---------- 举报与申诉（M4-1 S2-3） ----------
  report: (payload: CommunityReportPayload) =>
    http.post<ApiResult<CommunityReportVO>>('/community/reports', payload).then((r) => r.data.data),

  myReports: (params: { page?: number; size?: number; status?: string } = {}) =>
    http
      .get<ApiResult<PageResult<CommunityReportVO>>>('/community/me/reports', { params })
      .then((r) => r.data.data),

  eligibleAppeals: () =>
    http
      .get<ApiResult<CommunityModerationActionVO[]>>('/community/me/appeals/eligible')
      .then((r) => r.data.data),

  myAppeals: (params: { page?: number; size?: number } = {}) =>
    http
      .get<ApiResult<PageResult<CommunityAppealVO>>>('/community/me/appeals', { params })
      .then((r) => r.data.data),

  createAppeal: (payload: CommunityAppealCreatePayload) =>
    http.post<ApiResult<CommunityAppealVO>>('/community/appeals', payload).then((r) => r.data.data),

  adminReports: (params: { page?: number; size?: number; status?: string; targetType?: string } = {}) =>
    http
      .get<ApiResult<PageResult<CommunityReportAdminVO>>>('/community/admin/reports', { params })
      .then((r) => r.data.data),

  resolveReport: (id: Id, payload: ResolveReportPayload) =>
    http
      .post<ApiResult<CommunityReportAdminVO>>(`/community/admin/reports/${id}/resolve`, payload)
      .then((r) => r.data.data),

  adminAppeals: (params: { page?: number; size?: number; status?: string } = {}) =>
    http
      .get<ApiResult<PageResult<CommunityAppealAdminVO>>>('/community/admin/appeals', { params })
      .then((r) => r.data.data),

  reviewAppeal: (id: Id, payload: AppealReviewPayload) =>
    http
      .post<ApiResult<CommunityAppealAdminVO>>(`/community/admin/appeals/${id}/review`, payload)
      .then((r) => r.data.data),

  // ---------- 待审评论人工复核（M4-1 S2-4） ----------
  pendingComments: (params: { page?: number; size?: number } = {}) =>
    http
      .get<ApiResult<PageResult<PendingCommentVO>>>('/community/admin/comments/pending', { params })
      .then((r) => r.data.data),

  reviewComment: (id: Id, payload: CommentReviewPayload) =>
    http
      .post<ApiResult<PendingCommentVO>>(`/community/admin/comments/${id}/review`, payload)
      .then((r) => r.data.data),

  moderationAudit: (params: { page?: number; size?: number; action?: string; targetType?: string } = {}) =>
    http
      .get<ApiResult<PageResult<ModerationAuditLogVO>>>('/community/admin/moderation-audit', { params })
      .then((r) => r.data.data),
}

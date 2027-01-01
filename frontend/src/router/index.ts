import { createRouter, createWebHashHistory } from 'vue-router'
import { getToken } from '@/api/http'

const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/views/LoginView.vue'),
      meta: { public: true },
    },
    {
      path: '/account/cancel-deletion',
      name: 'account-cancel-deletion',
      component: () => import('@/views/CancelDeletionView.vue'),
      meta: { title: '撤回注销申请', public: true },
    },
    {
      path: '/',
      component: () => import('@/components/AppLayout.vue'),
      children: [
        { path: '', redirect: '/chat' },
        {
          path: 'chat',
          name: 'chat',
          component: () => import('@/views/ChatView.vue'),
          meta: { title: 'AI 助手' },
        },
        {
          path: 'plans',
          name: 'plans',
          component: () => import('@/views/PlansView.vue'),
          meta: { title: '我的旅行' },
        },
        {
          path: 'plans/:id',
          name: 'plan-detail',
          component: () => import('@/views/PlanDetailView.vue'),
          meta: { title: '计划详情' },
        },
        {
          path: 'account/privacy',
          name: 'account-privacy',
          component: () => import('@/views/AccountPrivacyView.vue'),
          meta: { title: '账号与隐私' },
        },
        {
          path: 'community',
          name: 'community',
          component: () => import('@/views/CommunityView.vue'),
          meta: { title: '旅行社区' },
        },
        {
          path: 'community/articles/:id',
          name: 'community-article',
          component: () => import('@/views/CommunityArticleView.vue'),
          meta: { title: '游记详情' },
        },
        {
          path: 'community/editor/:id?',
          name: 'community-editor',
          component: () => import('@/views/CommunityEditorView.vue'),
          meta: { title: '写游记' },
        },
        {
          path: 'community/admin',
          name: 'community-admin',
          component: () => import('@/views/CommunityAdminView.vue'),
          meta: { title: '社区审核台' },
        },
        {
          path: 'community/admin/bootstrap',
          name: 'community-admin-bootstrap',
          component: () => import('@/views/CommunityBootstrapView.vue'),
          meta: { title: '管理员初始化' },
        },
        {
          path: 'community/reports',
          name: 'community-my-moderation',
          component: () => import('@/views/CommunityMyModerationView.vue'),
          meta: { title: '举报与申诉' },
        },
        {
          path: 'community/admin/moderation',
          name: 'community-admin-moderation',
          component: () => import('@/views/CommunityModerationView.vue'),
          meta: { title: '举报与申诉处理台' },
        },
        {
          path: 'community/admin/governance',
          name: 'community-admin-governance',
          component: () => import('@/views/CommunityGovernanceView.vue'),
          meta: { title: '管理员治理与审计' },
        },
        {
          path: 'community/admin/accept-invite',
          name: 'community-admin-accept-invite',
          component: () => import('@/views/CommunityAcceptInviteView.vue'),
          meta: { title: '接受管理角色邀请' },
        },
        { path: 'placeholder/community', redirect: '/community' },
        {
          path: 'placeholder/:module',
          name: 'placeholder',
          component: () => import('@/views/PlaceholderView.vue'),
        },
      ],
    },
  ],
})

router.beforeEach((to) => {
  if (to.meta.public) return true
  if (!getToken()) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  return true
})

export default router

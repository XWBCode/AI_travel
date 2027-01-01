<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { accountApi } from '@/api'
import AppIcon from '@/components/AppIcon.vue'

const router = useRouter()
const username = ref('')
const password = ref('')
const submitting = ref(false)
const done = ref(false)
const resultMessage = ref('')

async function submit(): Promise<void> {
  const name = username.value.trim()
  if (!name || !password.value) {
    ElMessage.warning('请填写用户名和密码')
    return
  }
  submitting.value = true
  try {
    resultMessage.value = await accountApi.cancelDeletion(name, password.value)
    done.value = true
    password.value = ''
  } catch {
    // 拦截器统一提示（身份验证失败/无待撤回申请/冷静期已结束）
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="cancel-page">
    <div class="cancel-card">
      <div class="brand-row">
        <span class="brand-mark"><AppIcon name="compass" :size="22" /></span>
        <span class="brand-name">AI 旅行助手</span>
      </div>

      <template v-if="done">
        <span class="eyebrow">WELCOME BACK</span>
        <h1>注销申请已撤回</h1>
        <p class="lead">{{ resultMessage }}</p>
        <el-button type="primary" size="large" round class="submit" @click="router.push('/login')">去登录</el-button>
      </template>
      <template v-else>
        <span class="eyebrow">CANCEL ACCOUNT DELETION</span>
        <h1>撤回注销申请</h1>
        <p class="lead">账号处于注销冷静期时无法登录。请在 7 天冷静期结束前，输入原用户名与当前密码撤回申请；撤回后账号与公开内容将恢复。</p>
        <div class="form">
          <label for="cancel-username">用户名</label>
          <el-input id="cancel-username" v-model="username" size="large" placeholder="原用户名" autocomplete="username" />
          <label for="cancel-password">当前密码</label>
          <el-input id="cancel-password" v-model="password" type="password" show-password size="large" placeholder="当前密码" autocomplete="current-password" @keyup.enter="submit" />
          <el-button type="primary" size="large" round class="submit" :loading="submitting" @click="submit">验证并撤回注销</el-button>
        </div>
        <div class="links">
          <button type="button" class="link-btn" @click="router.push('/login')">返回登录</button>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.cancel-page { min-height: 100%; overflow-y: auto; display: flex; align-items: center; justify-content: center; padding: 32px 16px; background: var(--at-canvas); }
.cancel-card { width: min(440px, 100%); padding: 30px 30px 26px; border: 1px solid var(--at-border-soft); border-radius: 28px; background: #fff; box-shadow: 0 20px 60px rgba(34, 34, 34, 0.06); }
.brand-row { display: flex; align-items: center; gap: 9px; margin-bottom: 24px; }
.brand-mark { display: inline-flex; align-items: center; justify-content: center; width: 36px; height: 36px; border-radius: 50%; background: var(--at-primary); color: #fff; }
.brand-name { color: var(--at-text); font-size: 15px; font-weight: 700; }
.eyebrow { display: block; margin-bottom: 8px; color: var(--at-primary); font-size: 11px; font-weight: 700; letter-spacing: 0.16em; }
h1 { margin: 0 0 10px; color: var(--at-text); font-size: 27px; font-weight: 700; letter-spacing: -0.5px; }
.lead { margin: 0 0 22px; color: var(--at-text-secondary); font-size: 13px; line-height: 1.75; }
.form { display: flex; flex-direction: column; gap: 8px; }
.form label { margin-top: 4px; color: var(--at-text); font-size: 12.5px; font-weight: 600; }
.submit { width: 100%; margin-top: 14px; }
.links { margin-top: 16px; text-align: center; }
.link-btn { padding: 0; border: none; background: transparent; color: var(--at-text-secondary); font-size: 12.5px; cursor: pointer; }
.link-btn:hover { color: var(--at-primary); }
</style>

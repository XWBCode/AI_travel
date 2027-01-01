<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { communityApi } from '@/api'
import type { CommunityReportReasonCode, ModerationTargetType } from '@/api/types'
import { REPORT_REASONS, reportDetailError } from '@/utils/moderation'
import AppIcon from '@/components/AppIcon.vue'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    targetType: ModerationTargetType
    targetId: string
    targetLabel?: string
  }>(),
  { targetLabel: '' },
)
const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'submitted'): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})
const reasonCode = ref<CommunityReportReasonCode>('ILLEGAL')
const detail = ref('')
const submitting = ref(false)
const detailError = computed(() => reportDetailError(reasonCode.value, detail.value))
const title = computed(() => (props.targetType === 'ARTICLE' ? '举报这篇文章' : '举报这条评论'))

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    reasonCode.value = 'ILLEGAL'
    detail.value = ''
    submitting.value = false
  },
)

async function submit(): Promise<void> {
  if (detailError.value) {
    ElMessage.warning(detailError.value)
    return
  }
  if (submitting.value) return
  submitting.value = true
  try {
    await communityApi.report({
      targetType: props.targetType,
      targetId: props.targetId,
      reasonCode: reasonCode.value,
      detail: detail.value.trim() || undefined,
    })
    ElMessage.success('举报已提交，审核员会尽快处理')
    visible.value = false
    emit('submitted')
  } catch {
    // 拦截器统一提示（重复举报、目标已不可见等）
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog v-model="visible" class="report-dialog" width="580px" align-center append-to-body destroy-on-close>
    <template #header>
      <div class="dialog-title">
        <span class="title-icon"><AppIcon name="flag" :size="17" /></span>
        <div class="title-copy">
          <strong>{{ title }}</strong>
          <span v-if="targetLabel">{{ targetLabel }}</span>
        </div>
      </div>
    </template>

    <p class="dialog-lead">请选择最符合的举报类型。审核员会结合原内容与说明人工判断，举报人身份不会向被举报作者公开。</p>

    <div class="reason-grid" role="radiogroup" aria-label="举报类型">
      <button
        v-for="reason in REPORT_REASONS"
        :key="reason.value"
        type="button"
        class="reason-option"
        :class="{ active: reasonCode === reason.value }"
        role="radio"
        :aria-checked="reasonCode === reason.value"
        @click="reasonCode = reason.value"
      >
        <span class="reason-label">{{ reason.label }}</span>
        <span class="reason-hint">{{ reason.hint }}</span>
      </button>
    </div>

    <div class="detail-box">
      <label for="report-detail">补充说明 <span v-if="reasonCode === 'OTHER'">（必填）</span></label>
      <el-input
        id="report-detail"
        v-model="detail"
        type="textarea"
        :rows="3"
        resize="none"
        maxlength="500"
        show-word-limit
        :placeholder="reasonCode === 'OTHER' ? '请描述具体问题，便于审核员判断' : '可选：补充位置、上下文或具体问题'"
      />
      <span v-if="reasonCode === 'OTHER' && !detail.trim()" class="field-hint warn">选择「其他」时请填写补充说明</span>
      <span v-else class="field-hint">请勿在说明中填写他人的手机号、住址等隐私信息。</span>
    </div>

    <template #footer>
      <div class="dialog-footer">
        <el-button round @click="visible = false">取消</el-button>
        <el-button type="primary" round :loading="submitting" @click="submit">提交举报</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.dialog-title {
  display: flex;
  align-items: center;
  gap: 12px;
}
.title-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  border-radius: 50%;
  background: var(--at-primary-light);
  color: var(--at-primary);
}
.title-copy {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}
.title-copy strong {
  color: var(--at-text);
  font-size: 17px;
  font-weight: 700;
}
.title-copy span {
  max-width: 420px;
  overflow: hidden;
  color: var(--at-text-muted);
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dialog-lead {
  margin: 0 0 14px;
  color: var(--at-text-secondary);
  font-size: 13px;
  line-height: 1.7;
}
.reason-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  max-height: 310px;
  overflow-y: auto;
  padding: 2px;
}
.reason-option {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 10px 12px;
  border: 1px solid var(--at-border-soft);
  border-radius: 14px;
  background: #ffffff;
  color: var(--at-text);
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}
.reason-option:hover {
  border-color: var(--at-border);
  background: var(--at-surface-soft);
}
.reason-option.active {
  border-color: var(--at-primary);
  background: var(--at-primary-light);
}
.reason-label {
  font-size: 13px;
  font-weight: 600;
}
.reason-hint {
  color: var(--at-text-muted);
  font-size: 11px;
  line-height: 1.45;
}
.detail-box {
  display: flex;
  flex-direction: column;
  gap: 7px;
  margin-top: 16px;
}
.detail-box label {
  color: var(--at-text);
  font-size: 12.5px;
  font-weight: 600;
}
.field-hint {
  color: var(--at-text-muted);
  font-size: 11px;
}
.field-hint.warn { color: var(--at-error); }
.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
@media (max-width: 640px) {
  .reason-grid { grid-template-columns: 1fr; }
}
</style>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import type { PlanDay, TravelPlan } from '@/api/types'
import { groupUnverified, unverifiedCategoryText } from '@/utils/planFacts'
import AppIcon from '@/components/AppIcon.vue'

const props = defineProps<{ plan: TravelPlan }>()

const router = useRouter()

/**
 * 卡片只存在于当前这条流里，刷新就没了；计划本身已落库。
 * 给一个明确入口，用户想细看时不必重新生成一遍。
 */
function openDetail(): void {
  if (!props.plan.planId) return
  // planId 是雪花 ID 字符串，直接拼；转 Number 会丢精度
  router.push(`/plans/${props.plan.planId}`)
}

/** 默认只展开两天，避免一条回复把整屏占满；用户可自行展开 */
const PREVIEW_DAYS = 2

const expanded = ref(false)

const allDays = computed<PlanDay[]>(() => props.plan.days ?? [])
const visibleDays = computed(() =>
  expanded.value ? allDays.value : allDays.value.slice(0, PREVIEW_DAYS),
)
const hasMore = computed(() => allDays.value.length > PREVIEW_DAYS)

const STATUS_TEXT: Record<string, string> = {
  DRAFT: '草稿',
  CONFIRMED: '已确认',
  IN_PROGRESS: '进行中',
  COMPLETED: '已完成',
  CANCELLED: '已取消',
}
const statusText = computed(() => STATUS_TEXT[props.plan.status] ?? props.plan.status)

/** 每日只给前三个标题，细节留给展开后的详情，卡片不是计划书 */
function itemTitles(day: PlanDay): string {
  return (day.items ?? [])
    .map((item) => item.title)
    .filter(Boolean)
    .slice(0, 3)
    .join(' · ')
}

const metaParts = computed(() => {
  const parts: string[] = []
  const basic = props.plan.basic
  if (basic.destination) parts.push(basic.destination)
  if (basic.days) parts.push(`${basic.days} 天`)
  if (basic.travelers) parts.push(`${basic.travelers} 人`)
  if (basic.startDate) parts.push(`${basic.startDate} 出发`)
  return parts
})

/**
 * 卡片上不报「74 个字段待核实」这种内部数（BUG-004）。
 * 用户需要知道的是「哪几类信息我不敢打包票」，数字留给详情页去解释。
 */
const unverifiedCategories = computed(() => unverifiedCategoryText(groupUnverified(props.plan)))
</script>

<template>
  <section class="plan-card">
    <div class="plan-cover">
      <div class="cover-copy">
        <span class="cover-kicker">TRIP PLAN</span>
        <span class="cover-destination">{{ plan.basic?.destination || '我的旅行' }}</span>
      </div>
      <span class="cover-icon"><AppIcon name="compass" :size="26" /></span>
    </div>

    <div class="plan-body">
      <header class="head">
        <div class="title-row">
          <span class="title">{{ plan.title }}</span>
          <span class="status" :class="plan.status.toLowerCase()">{{ statusText }}</span>
        </div>
        <div v-if="metaParts.length" class="meta">
          <span v-for="(part, i) in metaParts" :key="part" class="meta-item">
            <span v-if="i > 0" class="sep">·</span>{{ part }}
          </span>
        </div>
      </header>

      <div v-if="plan.unverifiedFieldCount > 0" class="unverified">
        <span class="dot" />
        <span class="unverified-text">
          <strong class="unverified-title">部分信息待核实</strong><template v-if="unverifiedCategories">（{{ unverifiedCategories }}）</template>：天气、票价与路况尚未接入实时数据，请以实际为准
        </span>
      </div>

      <ol class="days">
        <li v-for="day in visibleDays" :key="day.dayIndex" class="day">
          <div class="day-head">
            <span class="day-index">Day {{ day.dayIndex }}</span>
            <span v-if="day.city" class="day-city">{{ day.city }}</span>
            <span v-if="day.date" class="day-date">{{ day.date }}</span>
          </div>
          <div v-if="day.theme" class="day-theme">{{ day.theme }}</div>
          <div v-if="itemTitles(day)" class="day-items">{{ itemTitles(day) }}</div>
        </li>
      </ol>

      <footer class="foot">
        <button v-if="hasMore" type="button" class="link" @click="expanded = !expanded">
          {{ expanded ? '收起' : `展开全部 ${allDays.length} 天` }}
        </button>
        <span v-else class="filler" />
        <button type="button" class="link detail" @click="openDetail">查看详情 →</button>
      </footer>
    </div>
  </section>
</template>

<style scoped>
.plan-card {
  margin-top: 12px;
  border: 1px solid var(--at-border);
  border-radius: var(--at-radius);
  background: var(--at-surface);
  overflow: hidden;
  box-shadow: var(--at-shadow);
}

.head {
  padding: 14px 16px 10px;
  border-bottom: 1px solid var(--at-border);
  background: linear-gradient(0deg, #fbfcfd, #ffffff);
}

.title-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.title {
  font-size: 15px;
  font-weight: 600;
  color: var(--at-text);
}

.status {
  flex: none;
  padding: 1px 8px;
  border-radius: 10px;
  font-size: 11px;
  line-height: 18px;
  background: var(--at-primary-light);
  color: var(--at-primary);
}

.status.completed,
.status.cancelled {
  background: #eef1f5;
  color: var(--at-text-secondary);
}

.meta {
  margin-top: 6px;
  font-size: 12px;
  color: var(--at-text-secondary);
}

.sep {
  margin: 0 6px;
  color: #c8cdd4;
}

.unverified {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 8px 16px;
  font-size: 12px;
  line-height: 1.6;
  color: #a8701a;
  background: #fdf8ec;
  border-bottom: 1px solid #f4e8cc;
}

.dot {
  flex: none;
  width: 6px;
  height: 6px;
  margin-top: 7px;
  border-radius: 50%;
  background: #d9a441;
}

.unverified-title {
  margin-right: 2px;
  font-weight: 600;
}

.days {
  margin: 0;
  padding: 4px 0;
  list-style: none;
}

.day {
  padding: 10px 16px;
  border-top: 1px dashed #eef1f5;
}

.day:first-child {
  border-top: none;
}

.day-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.day-index {
  font-size: 12px;
  font-weight: 600;
  color: var(--at-primary);
}

.day-city {
  font-size: 13px;
  color: var(--at-text);
}

.day-date {
  font-size: 11px;
  color: #a8b1bd;
}

.day-theme {
  margin-top: 2px;
  font-size: 12px;
  color: var(--at-text-secondary);
}

.day-items {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.7;
  color: #4a5766;
}

.foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 16px 10px;
  border-top: 1px solid var(--at-border);
}

.link {
  padding: 0;
  border: none;
  background: none;
  font-size: 12px;
  color: var(--at-primary);
  cursor: pointer;
}

.link:hover {
  text-decoration: underline;
}

.filler {
  flex: 1;
}

/* 右侧入口比左侧的展开按钮更强调：展开是辅助，去详情才是下一步 */
.detail {
  margin-left: auto;
  font-weight: 500;
}
</style>

<style scoped>
/* ── Airbnb 风格计划卡（2026-12-30） ─────────────────────────── */
.plan-card {
  width: 100%;
  margin-top: 0;
  border: 1px solid var(--at-border-soft);
  border-radius: 20px;
  background: var(--at-canvas);
  box-shadow: none;
  overflow: hidden;
}

.plan-cover {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 18px 22px;
  overflow: hidden;
  background: linear-gradient(135deg, #ff385c 0%, #ff5b78 55%, #ff99ab 100%);
  color: #ffffff;
}

.plan-cover::after {
  content: '';
  position: absolute;
  right: 54px;
  top: -66px;
  width: 168px;
  height: 168px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.13);
  pointer-events: none;
}

.cover-copy {
  position: relative;
  z-index: 1;
  min-width: 0;
}

.cover-kicker {
  display: block;
  color: rgba(255, 255, 255, 0.82);
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.16em;
}

.cover-destination {
  display: block;
  margin-top: 4px;
  overflow: hidden;
  color: #ffffff;
  font-size: 24px;
  font-weight: 600;
  line-height: 1.25;
  letter-spacing: -0.3px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cover-icon {
  position: relative;
  z-index: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
  width: 48px;
  height: 48px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.2);
  color: #ffffff;
}

.plan-body {
  padding: 16px 18px 14px;
}

.head {
  padding: 0 0 12px;
  border-bottom: 1px solid var(--at-border-soft);
  background: none;
}

.title-row {
  flex-wrap: wrap;
  gap: 8px 10px;
}

.title {
  color: var(--at-text);
  font-size: 18px;
  font-weight: 600;
  line-height: 1.35;
  letter-spacing: -0.2px;
}

.status {
  flex: none;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--at-primary-light);
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 600;
  line-height: 1.4;
}

.status.completed,
.status.cancelled {
  background: var(--at-surface-strong);
  color: var(--at-text-secondary);
}

.meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px 0;
  margin-top: 8px;
  color: var(--at-text-secondary);
  font-size: 13px;
  line-height: 1.5;
}

.sep {
  margin: 0 6px;
  color: var(--at-border);
}

.unverified {
  margin-top: 12px;
  padding: 10px 12px;
  border: 1px solid var(--at-warn-border);
  border-radius: 12px;
  background: var(--at-warn-bg);
  color: var(--at-warn-text);
  font-size: 12px;
  line-height: 1.6;
}

.dot {
  width: 6px;
  height: 6px;
  margin-top: 7px;
  background: #d9a441;
}

.unverified-title {
  font-weight: 600;
}

.days {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 12px 0 0;
  padding: 0;
}

.day {
  padding: 12px 14px;
  border: none;
  border-radius: 14px;
  background: var(--at-surface-soft);
}

.day:first-child {
  border-top: none;
}

.day-head {
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.day-index {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 999px;
  background: #ffffff;
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 700;
  line-height: 1.5;
}

.day-city {
  color: var(--at-text);
  font-size: 14px;
  font-weight: 600;
}

.day-date {
  margin-left: auto;
  color: var(--at-text-muted);
  font-size: 12px;
}

.day-theme {
  margin-top: 6px;
  color: var(--at-text);
  font-size: 13px;
  font-weight: 500;
}

.day-items {
  margin-top: 3px;
  color: var(--at-text-secondary);
  font-size: 12.5px;
  line-height: 1.65;
}

.foot {
  margin-top: 12px;
  padding: 14px 0 0;
  border-top: 1px solid var(--at-border-soft);
}

.link {
  padding: 4px 0;
  border: none;
  background: transparent;
  color: var(--at-text);
  font-size: 13px;
  font-weight: 500;
}

.link:hover {
  color: var(--at-primary);
  text-decoration: none;
}

.link.detail {
  margin-left: auto;
  padding: 8px 16px;
  border-radius: 999px;
  background: var(--at-text);
  color: #ffffff;
  line-height: 1.3;
  transition: background 0.18s ease;
}

.link.detail:hover {
  background: var(--at-primary);
  color: #ffffff;
}

@media (max-width: 560px) {
  .plan-cover {
    padding: 16px 18px;
  }

  .cover-destination {
    font-size: 21px;
  }

  .plan-body {
    padding: 14px 14px 12px;
  }
}
</style>

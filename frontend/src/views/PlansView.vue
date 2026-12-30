<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { plansApi } from '@/api'
import { PLAN_STATUS_TEXT, type PlanSummaryVO } from '@/api/types'
import AppIcon from '@/components/AppIcon.vue'

/**
 * 我的旅行列表。
 *
 * 卡片只给「够不够判断下一步」的信息：标题、状态、目的地与天数、是否还有待核实的项。
 * 真正的行程放在详情页——列表页把人留在原地比什么都看不到更糟。
 * 「多少处待核实」属于内部计量，列表里不报数（BUG-004），只给一个可继续追问的入口。
 */
const router = useRouter()

const plans = ref<PlanSummaryVO[]>([])
const total = ref(0)
const page = ref(1)
const size = 12
const status = ref('')
const loading = ref(false)

const FILTERS = [
  { label: '全部', value: '' },
  { label: '草稿', value: 'DRAFT' },
  { label: '已确认', value: 'CONFIRMED' },
  { label: '进行中', value: 'IN_PROGRESS' },
  { label: '已完成', value: 'COMPLETED' },
  { label: '已取消', value: 'CANCELLED' },
]

const isEmpty = computed(() => !loading.value && plans.value.length === 0)

async function load(): Promise<void> {
  loading.value = true
  try {
    const data = await plansApi.list({ page: page.value, size, status: status.value })
    plans.value = data.records
    total.value = data.total
  } catch {
    // http 拦截器已弹出具体原因，这里只需要保证页面不卡在加载态
    plans.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function changeFilter(value: string): void {
  status.value = value
  page.value = 1
  void load()
}

function changePage(value: number): void {
  page.value = value
  void load()
}

function open(plan: PlanSummaryVO): void {
  // id 是字符串，直接拼；转 Number 会丢精度
  router.push(`/plans/${plan.id}`)
}

async function confirmPlan(plan: PlanSummaryVO): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确认后行程会从「草稿」变为「已确认」，并保存一个版本快照。确认「${plan.title}」吗？`,
      '确认行程',
      { confirmButtonText: '确认', cancelButtonText: '再想想' },
    )
  } catch {
    return
  }
  try {
    await plansApi.confirm(plan.id)
    ElMessage.success('已确认，出发前记得核实待定项')
    void load()
  } catch {
    // 状态机拒绝的原因由拦截器提示（例如已被其他操作改过状态）
  }
}

/** 后端给的是 ISO 本地时间，列表里只需要「日期 + 时分」 */
function formatTime(value?: string): string {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

/** 列表里的次级信息，缺项就不显示，避免出现「· 人」这种空值 */
function metaOf(plan: PlanSummaryVO): string[] {
  const parts: string[] = []
  if (plan.travelers) parts.push(`${plan.travelers} 人`)
  if (plan.startDate) parts.push(`${plan.startDate} 出发`)
  if (!parts.length) parts.push('行程信息待补充')
  return parts
}

onMounted(load)
</script>

<template>
  <div class="plans-page">
    <div class="plans-inner">
      <header class="page-head">
        <div>
          <span class="eyebrow">MY TRIPS</span>
          <h1>我的旅行</h1>
          <p class="sub">这里保存了所有生成过的行程。草稿确认后才会进入「已确认」，出发前请核实待定项。</p>
        </div>
        <el-button type="primary" round class="new-trip" @click="router.push('/chat')">
          <AppIcon name="plus" :size="16" />
          去聊一个行程
        </el-button>
      </header>

      <div class="filters">
        <button
          v-for="f in FILTERS"
          :key="f.value"
          type="button"
          class="filter"
          :class="{ active: status === f.value }"
          @click="changeFilter(f.value)"
        >
          {{ f.label }}
        </button>
        <span class="total">共 {{ total }} 个行程</span>
      </div>

      <div v-loading="loading" class="list-wrap">
        <el-empty v-if="isEmpty" description="还没有行程">
          <p class="empty-tip">在 AI 助手里说一句「帮我规划成都三天」，就会出现在这里。</p>
          <el-button type="primary" round @click="router.push('/chat')">去 AI 助手</el-button>
        </el-empty>

        <div v-else class="grid">
          <article
            v-for="plan in plans"
            :key="plan.id"
            class="card"
            :class="plan.status.toLowerCase()"
            @click="open(plan)"
          >
            <div class="card-cover">
              <div class="cover-top">
                <span class="cover-label">TRIP PLAN</span>
                <span class="status" :class="plan.status.toLowerCase()">
                  {{ PLAN_STATUS_TEXT[plan.status] ?? plan.status }}
                </span>
              </div>
              <div class="cover-destination">
                <AppIcon name="map-pin" :size="20" />
                <span>{{ plan.destination || '目的地待定' }}</span>
              </div>
              <span v-if="plan.days" class="cover-days">{{ plan.days }} 天行程</span>
            </div>

            <div class="card-body">
              <h3>{{ plan.title }}</h3>

              <div class="meta">
                <span v-for="(part, i) in metaOf(plan)" :key="part">
                  <span v-if="i > 0" class="sep">·</span>{{ part }}
                </span>
              </div>

              <div
                v-if="plan.unverifiedFieldCount > 0"
                class="unverified"
                title="天气、票价与路况尚未接入实时数据；打开详情可以看具体是哪几类"
              >
                部分信息待核实
              </div>
              <div v-else class="verified">
                <AppIcon name="check" :size="13" />全部字段已核实
              </div>

              <footer class="card-foot">
                <span class="time">{{ formatTime(plan.updateTime) }}</span>
                <div class="ops" @click.stop>
                  <el-button link type="primary" size="small" @click="open(plan)">查看</el-button>
                  <el-button
                    v-if="plan.status === 'DRAFT'"
                    link
                    type="primary"
                    size="small"
                    @click="confirmPlan(plan)"
                  >
                    确认
                  </el-button>
                </div>
              </footer>
            </div>
          </article>
        </div>
      </div>

      <div v-if="total > size" class="pager">
        <el-pagination
          layout="prev, pager, next"
          :current-page="page"
          :page-size="size"
          :total="Number(total)"
          @current-change="changePage"
        />
      </div>
    </div>
  </div>
</template>

<style scoped>
.plans-page {
  height: 100%;
  overflow-y: auto;
  padding: 26px 32px 40px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  max-width: 1080px;
  margin: 0 auto 18px;
}

.page-head h1 {
  margin: 0 0 6px;
  font-size: 20px;
  font-weight: 600;
  color: var(--at-text);
}

.sub {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--at-text-secondary);
}

.filters {
  display: flex;
  align-items: center;
  gap: 6px;
  max-width: 1080px;
  margin: 0 auto 14px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--at-border);
}

.filter {
  padding: 5px 12px;
  border: 1px solid transparent;
  border-radius: 14px;
  background: transparent;
  font-size: 13px;
  color: var(--at-text-secondary);
  cursor: pointer;
}

.filter:hover {
  color: var(--at-primary);
}

.filter.active {
  background: var(--at-primary-light);
  border-color: #cfe4de;
  color: var(--at-primary);
}

.total {
  margin-left: auto;
  font-size: 12px;
  color: #a8b1bd;
}

.list-wrap {
  max-width: 1080px;
  margin: 0 auto;
  min-height: 220px;
}

.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 14px;
}

.card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 16px 18px 12px;
  border: 1px solid var(--at-border);
  border-radius: var(--at-radius);
  background: var(--at-surface);
  cursor: pointer;
  transition: border-color 0.15s, box-shadow 0.15s, transform 0.15s;
}

.card:hover {
  border-color: #cfe4de;
  box-shadow: var(--at-shadow);
  transform: translateY(-1px);
}

/* 已取消的行程整体降权，避免和进行中的混在一起看 */
.card.cancelled {
  opacity: 0.65;
}

.card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.card-head h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--at-text);
}

.status {
  flex-shrink: 0;
  padding: 2px 8px;
  border-radius: 10px;
  font-size: 11px;
  line-height: 1.6;
  background: #f2f4f7;
  color: var(--at-text-secondary);
}

.status.confirmed,
.status.in_progress {
  background: var(--at-primary-light);
  color: var(--at-primary);
}

.status.completed {
  background: #eef6ee;
  color: #3f7a48;
}

.meta {
  font-size: 12px;
  color: var(--at-text-secondary);
}

.sep {
  margin: 0 5px;
  color: #c6ccd4;
}

.unverified {
  align-self: flex-start;
  padding: 3px 8px;
  border-radius: 6px;
  background: #fdf3e0;
  border: 1px solid #f3ddb4;
  font-size: 11px;
  color: #a9761b;
}

.verified {
  font-size: 11px;
  color: #3f7a48;
}

.card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 4px;
  padding-top: 10px;
  border-top: 1px dashed var(--at-border);
}

.time {
  font-size: 11px;
  color: #a8b1bd;
}

.ops {
  display: flex;
  align-items: center;
  gap: 2px;
}

.empty-tip {
  margin: 0 0 12px;
  font-size: 13px;
  color: var(--at-text-secondary);
}

.pager {
  display: flex;
  justify-content: center;
  max-width: 1080px;
  margin: 20px auto 0;
}
</style>

<style scoped>
/* ── Airbnb 风格「我的旅行」（2026-12-30） ───────────────────── */
.plans-page {
  height: 100%;
  overflow-y: auto;
  padding: 36px 32px 64px;
  background: var(--at-canvas);
}

.plans-inner {
  max-width: 1160px;
  margin: 0 auto;
}

.page-head {
  align-items: flex-end;
  flex-wrap: wrap;
  gap: 18px;
  max-width: none;
  margin: 0 0 22px;
}

.eyebrow {
  display: block;
  margin-bottom: 8px;
  color: var(--at-primary);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.16em;
}

.page-head h1 {
  margin: 0 0 8px;
  color: var(--at-text);
  font-size: 32px;
  font-weight: 700;
  line-height: 1.2;
  letter-spacing: -0.8px;
}

.sub {
  max-width: 620px;
  margin: 0;
  color: var(--at-text-secondary);
  font-size: 14px;
  line-height: 1.7;
}

.new-trip {
  height: 46px;
  padding: 0 22px;
  font-size: 14px;
}

.new-trip .app-icon {
  margin-right: 6px;
}

.filters {
  flex-wrap: wrap;
  gap: 8px;
  max-width: none;
  margin: 0 0 24px;
  padding: 0;
  border-bottom: none;
}

.filter {
  padding: 8px 16px;
  border: 1px solid var(--at-border-soft);
  border-radius: 999px;
  background: #ffffff;
  color: var(--at-text-secondary);
  font-size: 13px;
  font-weight: 500;
  line-height: 1.4;
  transition: background 0.18s ease, border-color 0.18s ease, color 0.18s ease;
}

.filter:hover {
  border-color: var(--at-text);
  color: var(--at-text);
}

.filter.active {
  border-color: var(--at-text);
  background: var(--at-text);
  color: #ffffff;
}

.total {
  margin-left: auto;
  color: var(--at-text-muted);
  font-size: 12px;
}

.list-wrap {
  max-width: none;
  min-height: 240px;
}

.grid {
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 24px;
}

.card {
  display: flex;
  flex-direction: column;
  gap: 0;
  padding: 0;
  overflow: hidden;
  border: 1px solid var(--at-border-soft);
  border-radius: 24px;
  background: var(--at-canvas);
  cursor: pointer;
  transition: transform 0.22s ease, box-shadow 0.22s ease, border-color 0.22s ease;
}

.card:hover {
  transform: translateY(-4px);
  border-color: transparent;
  box-shadow: var(--at-shadow);
}

.card.cancelled {
  opacity: 0.62;
}

.card-cover {
  position: relative;
  display: flex;
  flex-direction: column;
  min-height: 154px;
  padding: 18px 20px 18px;
  overflow: hidden;
  background:
    radial-gradient(circle at 95% 8%, rgba(255, 255, 255, 0.8) 0, rgba(255, 255, 255, 0) 34%),
    linear-gradient(135deg, #ffe8ec 0%, #fff3ed 56%, #ffffff 100%);
}

.card-cover::after {
  content: '';
  position: absolute;
  right: -44px;
  bottom: -66px;
  width: 176px;
  height: 176px;
  border-radius: 50%;
  background: rgba(255, 56, 92, 0.09);
  pointer-events: none;
}

.cover-top {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.cover-label {
  color: rgba(34, 34, 34, 0.48);
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.16em;
}

.card-cover .status {
  flex: none;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.86);
  color: var(--at-text);
  font-size: 11px;
  font-weight: 600;
  line-height: 1.5;
}

.card-cover .status.confirmed,
.card-cover .status.in_progress {
  background: var(--at-text);
  color: #ffffff;
}

.card-cover .status.completed {
  background: #e9f6ee;
  color: var(--at-success);
}

.cover-destination {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 7px;
  margin-top: auto;
  color: var(--at-text);
  font-size: 25px;
  font-weight: 600;
  line-height: 1.2;
  letter-spacing: -0.5px;
}

.cover-destination .app-icon {
  color: var(--at-primary);
}

.cover-days {
  position: relative;
  z-index: 1;
  align-self: flex-start;
  margin-top: 8px;
  padding: 3px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.74);
  color: var(--at-text-secondary);
  font-size: 11px;
  font-weight: 500;
}

.card-body {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 10px;
  padding: 18px 20px 16px;
}

.card-body h3 {
  margin: 0;
  color: var(--at-text);
  font-size: 16px;
  font-weight: 600;
  line-height: 1.45;
  display: -webkit-box;
  overflow: hidden;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.meta {
  color: var(--at-text-secondary);
  font-size: 12.5px;
  line-height: 1.55;
}

.sep {
  margin: 0 5px;
  color: var(--at-border);
}

.unverified {
  align-self: flex-start;
  padding: 4px 10px;
  border: 1px solid var(--at-warn-border);
  border-radius: 999px;
  background: var(--at-warn-bg);
  color: var(--at-warn-text);
  font-size: 11px;
  font-weight: 500;
  line-height: 1.5;
}

.verified {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--at-success);
  font-size: 11px;
  font-weight: 500;
}

.card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--at-border-soft);
}

.time {
  color: var(--at-text-muted);
  font-size: 11px;
}

.ops {
  gap: 4px;
}

.empty-tip {
  margin: 0 0 12px;
  color: var(--at-text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.pager {
  max-width: none;
  margin: 28px auto 0;
}

@media (max-width: 760px) {
  .plans-page {
    padding: 24px 16px 48px;
  }

  .page-head h1 {
    font-size: 27px;
  }

  .grid {
    gap: 16px;
  }
}
</style>

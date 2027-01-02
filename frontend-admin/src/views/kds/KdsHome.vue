<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useKdsStore } from '@/stores/kds'
import KdsOrderCard from '@/components/KdsOrderCard.vue'
import { KDS_FILTERS, type KdsFilter } from '@/constants/kds'
import { KITCHEN_AUTO_QUERY } from '@/constants/kitchen'
import type { KdsOrder } from '@/api/kds'

/**
 * 后厨看板（I-09，任务书 3.2 K-01~K-06）。
 *
 * 布局口径（7.3 后厨适配）：
 *   - 内容区 grid 自适应列，桌面 1440 宽通常 4 列；卡片最小宽 320px，页面禁止横向滚动
 *   - 主字号 27px（CSS 用 px 时 20pt ≈ 26.67px），桌号 42px，操作按钮高 64px
 *   - 已出餐 5 分钟后由 store 的分区逻辑移入下方历史区（历史区常驻可见、可折叠）
 */
const router = useRouter()
const userStore = useUserStore()
const kds = useKdsStore()

/** 打印制作单：进入 80mm 制作单页并自动调起一次浏览器打印（失败可手动重打）。 */
function openTicket(order: KdsOrder): void {
  void router.push({ path: `/kds/ticket/${order.id}`, query: { auto: KITCHEN_AUTO_QUERY } })
}

const historyOpen = ref<string[]>(['history'])

const connectionLabel = computed(() => {
  if (kds.connection === 'connected') {
    return '已连接'
  }
  if (kds.connection === 'connecting') {
    return '重连中'
  }
  return '已断开'
})

const filterValue = computed<KdsFilter>({
  get: () => kds.filter,
  set: (value: KdsFilter) => {
    kds.filter = value
  }
})

onMounted(async () => {
  await userStore.ensureLoaded()
  await kds.start()
  // 浏览器要求音频在用户手势后才能播放：首次点击/按键解锁一次即可
  window.addEventListener('pointerdown', kds.unlockAudio, { once: true })
  window.addEventListener('keydown', kds.unlockAudio, { once: true })
})

onUnmounted(() => {
  kds.stop()
  window.removeEventListener('pointerdown', kds.unlockAudio)
  window.removeEventListener('keydown', kds.unlockAudio)
})
</script>

<template>
  <section class="kds-page" data-testid="kds-page">
    <header class="kds-top">
      <div class="conn" :class="`conn-${kds.connection}`" data-testid="conn-state">
        <span class="dot" />
        <span class="conn-label">{{ connectionLabel }}</span>
      </div>
      <h1 class="title">后厨看板</h1>
      <div class="top-right">
        <span class="store">{{ userStore.storeLabel }}</span>
        <div class="sound">
          <el-switch
            :model-value="!kds.muted"
            size="large"
            active-text="提示音"
            inactive-text="静音"
            data-testid="mute-switch"
            @change="kds.toggleMuted"
          />
        </div>
        <el-button size="large" :loading="kds.loading" data-testid="refresh-btn" @click="kds.loadAll()">
          刷新
        </el-button>
      </div>
    </header>

    <p v-if="kds.authError" class="banner banner-error" data-testid="auth-error">
      推送连接被拒绝：{{ kds.authError }}。请重新登录或改用门店账号。
    </p>
    <p v-if="kds.opError" class="banner banner-error" data-testid="op-error">
      {{ kds.opError }}
    </p>
    <p v-if="kds.recoveredCount !== null" class="banner banner-ok" data-testid="recovered">
      已恢复连接，已补齐 {{ kds.recoveredCount }} 单
    </p>
    <p
      v-if="kds.incrementalOverflow && kds.recoveredCount === null"
      class="banner"
      data-testid="recovered-overflow"
    >
      增量超过 200 单上限，已整表刷新
    </p>
    <p v-if="!kds.authError && kds.connection !== 'connected'" class="banner" data-testid="conn-banner">
      推送{{ connectionLabel }}，正在按 1/2/4/8/16/30 秒退避重连；恢复后会自动增量补齐，也可点「刷新」整表拉取。
    </p>

    <div class="kds-filters">
      <el-radio-group v-model="filterValue" size="large" data-testid="filter-group">
        <el-radio-button v-for="item in KDS_FILTERS" :key="item.value" :value="item.value">
          {{ item.label }}
        </el-radio-button>
      </el-radio-group>
      <el-input
        v-model="kds.keyword"
        class="search"
        size="large"
        placeholder="搜桌号"
        clearable
        data-testid="table-search"
      />
      <span class="counts" data-testid="counts">
        待接单 {{ kds.pendingCount }} 张 · 列表 {{ kds.orders.length }} 张
        <template v-if="kds.newOrderBurst > 0"> · {{ kds.newOrderBurst }} 张新单</template>
      </span>
    </div>

    <main class="kds-main" data-testid="kds-active">
      <KdsOrderCard
        v-for="order in kds.activeOrders"
        :key="order.id"
        :order="order"
        :loading="kds.loadingId === order.id"
        @accept="kds.accept(order.id)"
        @ready="kds.ready(order.id)"
        @print="openTicket(order)"
      />
      <el-empty
        v-if="kds.activeOrders.length === 0"
        :description="kds.loading ? '加载中…' : '当前没有待处理订单'"
        :image-size="90"
      />
    </main>

    <section class="kds-history">
      <el-collapse v-model="historyOpen">
        <el-collapse-item name="history" :title="`已出餐归档（${kds.archivedOrders.length} 张，出餐 5 分钟后移入）`">
          <div class="history-grid" data-testid="kds-archive">
            <KdsOrderCard v-for="order in kds.archivedOrders" :key="order.id" :order="order" :loading="false" />
            <p v-if="kds.archivedOrders.length === 0" class="history-empty">暂无归档订单</p>
          </div>
        </el-collapse-item>
      </el-collapse>
    </section>
  </section>
</template>

<style scoped>
.kds-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
  font-size: 27px;
  overflow-x: hidden;
}

.kds-top {
  display: flex;
  align-items: center;
  gap: 18px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--el-border-color-light);
}

.title {
  margin: 0;
  font-size: 34px;
  font-weight: 700;
}

.conn {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 6px 14px;
  border-radius: 4px;
  font-size: 24px;
  background: var(--status-info-bg);
  color: var(--el-text-color-regular);
}

.conn .dot {
  width: 14px;
  height: 14px;
  border-radius: 50%;
  background: var(--el-text-color-secondary);
}

.conn-connected {
  background: var(--status-success-bg);
  color: var(--status-success-fg);
}

.conn-connected .dot {
  background: var(--status-success-fg);
}

.conn-connecting {
  background: var(--status-warning-bg);
  color: var(--status-warning-fg);
}

.conn-connecting .dot {
  background: var(--status-warning-fg);
}

.conn-disconnected {
  background: var(--status-danger-bg);
  color: var(--status-danger-fg);
}

.conn-disconnected .dot {
  background: var(--status-danger-fg);
}

.top-right {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 16px;
}

.store {
  font-size: 24px;
  color: var(--el-text-color-regular);
}

.banner {
  margin: 0;
  padding: 10px 16px;
  border-radius: 4px;
  background: var(--status-warning-bg);
  color: var(--status-warning-fg);
  font-size: 24px;
}

.banner-error {
  background: var(--status-danger-bg);
  color: var(--status-danger-fg);
}

.banner-ok {
  background: var(--status-success-bg);
  color: var(--status-success-fg);
}

.kds-filters {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}

/* I-26：筛选按钮组随根因修复恢复按钮外观，放大字号/高度适配后厨远距离点击 */
.kds-filters :deep(.el-radio-button__inner) {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 52px;
  padding: 0 22px;
  font-size: 22px;
}

.search {
  width: 240px;
}

.counts {
  font-size: 24px;
  color: var(--el-text-color-regular);
}

.kds-main {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
  gap: 18px;
  align-items: start;
}

.kds-history {
  margin-top: 6px;
}

.history-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 16px;
}

.history-empty {
  margin: 0;
  font-size: 24px;
  color: var(--el-text-color-secondary);
}
</style>
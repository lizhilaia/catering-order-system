<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { usePosOrderStore } from '@/stores/posOrder'
import type { PosMenuDish, PosMenuSku } from '@/api/posOrder'
import { ORDER_ITEM_STATUS, ORDER_STATUS } from '@/constants/orderStatus'

/**
 * POS 开单 / 改单页（I-12，任务书 P-04、7.3）。
 *
 * 布局：左侧点菜网格 + 右侧常用操作区（购物车/已点明细、备注、提交），按钮高度 ≥48px；
 * 1024×768 只纵向滚动，不横向滚动。扫码枪可直接输入菜名/桌号过滤。
 *
 * 状态只读：订单状态、明细状态全部渲染后端给的 statusLabel；
 * 金额以服务端返回为准，购物车合计只作交互预览。
 */
const route = useRoute()
const router = useRouter()
const store = usePosOrderStore()

const isNew = computed(() => route.path.endsWith('/new'))
const tableId = computed(() => Number(route.query.tableId ?? 0))
const orderId = computed(() => Number(route.params.orderId ?? 0))

const categoryId = ref(0)
const keyword = ref('')
const remark = ref('')

const shownDishes = computed(() => {
  const key = keyword.value.trim().toLowerCase()
  return store.dishes.filter((dish) => {
    if (categoryId.value !== 0 && dish.categoryId !== categoryId.value) {
      return false
    }
    return key === '' || dish.dishName.toLowerCase().includes(key)
  })
})

const title = computed(() => (isNew.value ? '收银台 · 前台开单' : '收银台 · 改单'))
const canEdit = computed(() =>
  store.order === null
    ? isNew.value
    : store.order.status === ORDER_STATUS.PENDING || store.order.status === ORDER_STATUS.COOKING
)

function money(value: number | null | undefined): string {
  return Number(value ?? 0).toFixed(2)
}

function addDish(dish: PosMenuDish, sku?: PosMenuSku): void {
  if (dish.soldOut && !sku) {
    return
  }
  if (sku?.soldOut) {
    return
  }
  store.addLine(dish, sku)
}

async function submit(): Promise<void> {
  if (isNew.value) {
    const created = await store.openOrder(tableId.value, remark.value)
    if (created) {
      await router.replace(`/pos/order/${created.id}`)
    }
    return
  }
  if (store.order) {
    await store.addCartToOrder(store.order.id)
  }
}

async function saveRemark(): Promise<void> {
  if (store.order) {
    await store.saveRemark(store.order.id, remark.value)
  }
}

function changeQty(itemId: number, quantity: number): void {
  if (store.order) {
    void store.changeQuantity(store.order.id, itemId, quantity)
  }
}

function returnDish(itemId: number): void {
  if (store.order) {
    void store.returnItem(store.order.id, itemId)
  }
}

function back(): void {
  store.stopPolling()
  void router.push('/pos')
}

onMounted(async () => {
  store.reset()
  await store.loadMenu()
  if (isNew.value) {
    await store.loadTable(tableId.value)
  } else {
    const loaded = await store.loadOrder(orderId.value)
    remark.value = loaded?.remark ?? ''
  }
})
</script>

<template>
  <section class="pos-order-page" data-testid="pos-order-page">
    <header class="bar">
      <el-button size="large" class="back" data-testid="pos-order-back" @click="back">返回桌台</el-button>
      <h1 class="title">{{ title }}</h1>
      <span v-if="store.table" class="table-no" data-testid="pos-order-table">
        {{ store.table.tableNo }} · {{ store.table.tableStatusLabel }}
      </span>
      <span v-if="store.order" class="order-no" data-testid="pos-order-no">
        {{ store.order.orderNo }} · {{ store.order.statusLabel }}
      </span>
    </header>

    <p v-if="store.opError" class="banner banner-error" data-testid="pos-order-error">
      {{ store.opError }}
    </p>
    <p v-if="!canEdit" class="banner" data-testid="pos-order-locked">
      订单当前为「{{ store.order?.statusLabel }}」，只能结算，不允许改单（服务端条件更新为唯一裁决）。
    </p>

    <div class="body">
      <main class="menu">
        <div class="menu-toolbar">
          <el-radio-group v-model="categoryId" size="large">
            <el-radio-button :value="0">全部</el-radio-button>
            <el-radio-button v-for="category in store.menu?.categories ?? []" :key="category.id"
                             :value="category.id">
              {{ category.categoryName }}
            </el-radio-button>
          </el-radio-group>
          <el-input v-model="keyword" class="search" size="large" clearable
                    placeholder="扫码枪/键盘输入菜名过滤" data-testid="pos-menu-search" />
          <span class="counts">共 {{ shownDishes.length }} 道</span>
        </div>

        <div class="dish-grid" data-testid="pos-menu-grid">
          <div v-for="dish in shownDishes" :key="dish.id" class="dish-card"
               :data-testid="`pos-dish-${dish.id}`" :data-dish-name="dish.dishName">
            <span class="dish-name">{{ dish.dishName }}</span>
            <span class="dish-price">
              ¥{{ money(dish.minPrice) }}<template v-if="dish.priceFrom"> 起</template>
            </span>
            <span class="dish-specs" v-if="dish.skus.length > 1">
              <el-button v-for="sku in dish.skus" :key="sku.id" class="sku-btn" size="large"
                         :disabled="sku.soldOut" :data-testid="`pos-sku-${sku.id}`"
                         @click="addDish(dish, sku)">
                {{ sku.specName }} ¥{{ money(sku.price) }}
              </el-button>
            </span>
            <el-button v-else class="add-btn" type="primary" size="large"
                       :disabled="dish.soldOut || dish.skus.some((sku) => sku.soldOut)"
                       :data-testid="`pos-add-${dish.id}`"
                       @click="addDish(dish, dish.skus[0])">
              {{ dish.soldOut ? '售罄' : '加入' }}
            </el-button>
          </div>
          <el-empty v-if="shownDishes.length === 0" class="grid-empty" description="没有匹配的菜品"
                    :image-size="70" />
        </div>
      </main>

      <aside class="side">
        <template v-if="isNew || store.order">
          <div class="side-head">
            <span>购物车</span>
            <span class="cart-meta" data-testid="pos-cart-meta">
              {{ store.cartCount }} 件 · ¥{{ money(store.cartTotal) }}
            </span>
          </div>
          <ul class="cart" data-testid="pos-cart">
            <li v-for="(line, index) in store.cart" :key="line.key" class="cart-line">
              <span class="line-name">{{ line.dishName }}<template v-if="line.skuName">/{{ line.skuName }}</template></span>
              <span class="line-amount">¥{{ money(line.price * line.quantity) }}</span>
              <span class="line-ops">
                <el-button size="large" class="step" :data-testid="`pos-cart-minus-${index}`"
                           @click="store.changeLine(index, -1)">−</el-button>
                <b>{{ line.quantity }}</b>
                <el-button size="large" class="step" :data-testid="`pos-cart-plus-${index}`"
                           @click="store.changeLine(index, 1)">+</el-button>
              </span>
            </li>
            <li v-if="store.cart.length === 0" class="cart-empty">尚未选菜</li>
          </ul>

          <el-input v-model="remark" type="textarea" :rows="2" maxlength="255" show-word-limit
                    placeholder="整单备注（如：少放辣）" data-testid="pos-order-remark" />
          <el-button v-if="isNew" class="submit" type="primary" size="large" :loading="store.busy"
                     data-testid="pos-order-submit" @click="submit">
            开单（{{ store.cartCount }} 件）
          </el-button>
          <el-button v-else class="submit" type="primary" size="large" :loading="store.busy"
                     data-testid="pos-add-submit" @click="submit">
            加菜到本单
          </el-button>
          <el-button v-if="!isNew" class="submit remark-save" size="large" :loading="store.busy"
                     data-testid="pos-remark-save" @click="saveRemark">
            保存整单备注
          </el-button>

          <template v-if="store.order">
            <div class="order-head">
              <span>已点明细</span>
              <span class="order-total" data-testid="pos-order-total">
                合计 ¥{{ money(store.order.totalAmount) }}
              </span>
            </div>
            <ul class="items" data-testid="pos-order-items">
              <li v-for="item in store.order.items" :key="item.id" class="item"
                  :data-testid="`pos-item-${item.id}`" :data-item-status="item.status">
                <span class="item-name">
                  {{ item.dishName }}<template v-if="item.skuName">/{{ item.skuName }}</template>
                  <em class="item-status">{{ item.statusLabel }}</em>
                </span>
                <span class="item-amount">¥{{ money(item.amount) }}</span>
                <span class="line-ops">
                  <el-button size="large" class="step" :data-testid="`pos-item-minus-${item.id}`"
                             :disabled="item.status === ORDER_ITEM_STATUS.REFUNDED"
                             @click="changeQty(item.id, item.quantity - 1)">
                    −
                  </el-button>
                  <b>{{ item.quantity }}</b>
                  <el-button size="large" class="step" :data-testid="`pos-item-plus-${item.id}`"
                             :disabled="item.status === ORDER_ITEM_STATUS.REFUNDED"
                             @click="changeQty(item.id, item.quantity + 1)">
                    +
                  </el-button>
                  <el-button size="large" class="return" :data-testid="`pos-item-return-${item.id}`"
                             :disabled="item.status === ORDER_ITEM_STATUS.REFUNDED"
                             @click="returnDish(item.id)">
                    退菜
                  </el-button>
                </span>
              </li>
            </ul>
          </template>
        </template>
        <el-empty v-else description="正在加载订单…" :image-size="70" />
      </aside>
    </div>
  </section>
</template>

<style scoped>
.pos-order-page {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  overflow-x: hidden;
}

.bar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--el-border-color-light);
}

.title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
}

.table-no,
.order-no {
  color: var(--el-text-color-regular);
  font-size: 14px;
}

.back {
  min-height: 48px;
}

.banner {
  margin: 0;
  padding: 10px 16px;
  border-radius: 10px;
  background: var(--status-warning-bg);
  color: var(--status-warning-fg);
  font-size: 14px;
}

.banner-error {
  background: var(--status-danger-bg);
  color: var(--status-danger-fg);
}

.body {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  min-width: 0;
  height: calc(100vh - 190px);
  min-height: 420px;
}

.menu {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
  height: 100%;
}

.menu-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.search {
  width: 220px;
  max-width: 100%;
}

.counts {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.dish-grid {
  flex: 1;
  overflow-y: auto;
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 10px;
  align-content: start;
  padding: 2px;
}

.dish-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px 12px;
  background: #fff;
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
  min-height: 130px;
}

.dish-name {
  font-size: 17px;
  font-weight: 600;
}

.dish-price {
  color: var(--status-danger-fg);
  font-weight: 600;
}

.dish-specs {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: auto;
}

.sku-btn,
.add-btn {
  height: 48px;
  margin-left: 0;
}

.add-btn {
  margin-top: auto;
  width: 100%;
}

.grid-empty {
  grid-column: 1 / -1;
}

.side {
  flex: 0 0 340px;
  width: 340px;
  max-height: 100%;
  overflow-y: auto;
  padding: 14px;
  background: #fff;
  border: 1px solid var(--el-border-color-light);
  border-radius: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.side-head,
.order-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-weight: 700;
}

.cart-meta,
.order-total {
  color: var(--status-danger-fg);
}

.cart,
.items {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.cart-line,
.item {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 4px 8px;
  padding: 8px 10px;
  background: var(--bg-subtle);
  border-radius: 8px;
}

.line-name,
.item-name {
  font-size: 14px;
}

.item-status {
  margin-left: 6px;
  font-style: normal;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.line-amount,
.item-amount {
  color: var(--status-danger-fg);
  font-weight: 600;
}

.line-ops {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  gap: 8px;
}

.step {
  width: 48px;
  height: 48px;
  padding: 0;
  font-size: 20px;
}

.return {
  height: 48px;
  margin-left: auto;
}

.cart-empty {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  padding: 6px 2px;
}

.submit {
  width: 100%;
  height: 48px;
  margin-left: 0;
  font-size: 17px;
}

.remark-save {
  margin-top: 0;
}

@media (max-width: 900px) {
  .body {
    flex-direction: column;
    height: auto;
  }

  .side {
    width: 100%;
    flex-basis: auto;
  }
}
</style>
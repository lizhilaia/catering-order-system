import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { menuCatalog, menusFor } from './menus'

declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    public?: boolean
  }
}

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/LoginView.vue'),
    meta: { title: '登录', public: true }
  },
  {
    path: '/',
    redirect: '/admin'
  },
  {
    path: '/admin',
    name: 'AdminHome',
    component: () => import('@/views/admin/AdminHome.vue'),
    meta: { title: '管理后台' }
  },
  {
    path: '/admin/reports',
    name: 'ReportHome',
    component: () => import('@/views/admin/ReportHome.vue'),
    meta: { title: '统计报表' }
  },
  {
    path: '/admin/reviews',
    name: 'ReviewList',
    component: () => import('@/views/admin/ReviewList.vue'),
    meta: { title: '评价管理' }
  },
  {
    path: '/admin/stores',
    name: 'StoreList',
    component: () => import('@/views/admin/StoreList.vue'),
    meta: { title: '门店管理' }
  },
  {
    path: '/admin/tables',
    name: 'TableList',
    component: () => import('@/views/admin/TableList.vue'),
    meta: { title: '桌台管理' }
  },
  {
    path: '/admin/dish-categories',
    name: 'DishCategoryList',
    component: () => import('@/views/admin/DishCategoryList.vue'),
    meta: { title: '分类管理' }
  },
  {
    path: '/admin/dishes',
    name: 'DishList',
    component: () => import('@/views/admin/DishList.vue'),
    meta: { title: '菜品管理' }
  },
  {
    path: '/admin/orders',
    name: 'OrderList',
    component: () => import('@/views/admin/OrderList.vue'),
    meta: { title: '订单管理' }
  },
  {
    path: '/admin/accounts',
    name: 'AccountList',
    component: () => import('@/views/admin/AccountList.vue'),
    meta: { title: '员工账号' }
  },
  {
    path: '/admin/members',
    name: 'MemberList',
    component: () => import('@/views/admin/MemberList.vue'),
    meta: { title: '会员管理' }
  },
  {
    path: '/pos',
    name: 'PosHome',
    component: () => import('@/views/pos/PosHome.vue'),
    meta: { title: '收银台' }
  },
  {
    // 必须声明在 /pos/order/:orderId 之前，且参数限定数字：/pos/order/new 不会被参数路由吃掉
    path: '/pos/order/new',
    name: 'PosOrderNew',
    component: () => import('@/views/pos/PosOrderEdit.vue'),
    meta: { title: '收银台 · 开单' }
  },
  {
    path: '/pos/order/:orderId(\\d+)',
    name: 'PosOrderEdit',
    component: () => import('@/views/pos/PosOrderEdit.vue'),
    meta: { title: '收银台 · 改单' }
  },
  {
    path: '/pos/settle',
    name: 'PosSettle',
    component: () => import('@/views/pos/PosSettle.vue'),
    meta: { title: '收银台 · 结账' }
  },
  {
    // 小票预览与重打；auto=1 时进入后自动触发一次打印（每次会话每单只自动一次）
    path: '/pos/receipt/:orderId(\\d+)',
    name: 'PosReceipt',
    component: () => import('@/views/pos/PosReceipt.vue'),
    meta: { title: '收银台 · 小票' }
  },
  {
    path: '/pos/refund',
    name: 'PosRefund',
    component: () => import('@/views/pos/RefundPanel.vue'),
    meta: { title: '收银台 · 退款与取消' }
  },
  {
    path: '/pos/shift',
    name: 'PosShift',
    component: () => import('@/views/pos/ShiftPanel.vue'),
    meta: { title: '收银台 · 交班对账' }
  },
  {
    path: '/kds',
    name: 'KdsHome',
    component: () => import('@/views/kds/KdsHome.vue'),
    meta: { title: '后厨看板' }
  },
  {
    // 后厨制作单打印页：路径仍在 /kds 前缀下，沿用看板菜单高亮与路由守卫
    path: '/kds/ticket/:orderId(\\d+)',
    name: 'KdsTicketPrint',
    component: () => import('@/views/kds/KdsTicketPrint.vue'),
    meta: { title: '后厨看板 · 制作单' }
  },
  {
    path: '/403',
    name: 'Forbidden',
    component: () => import('@/views/ForbiddenView.vue'),
    meta: { title: '无权访问', public: true }
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/admin'
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

/**
 * 路由守卫：公开页放行；未登录跳登录页（带 redirect）；已登录但无该页权限跳 403。
 * 权限只作展示与导航控制，服务端仍会独立判定。
 */
router.beforeEach(async (to) => {
  const userStore = useUserStore()

  if (to.meta.public) {
    return true
  }

  if (!userStore.isLoggedIn) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }

  try {
    await userStore.ensureLoaded()
  } catch {
    return { path: '/login', query: { redirect: to.fullPath } }
  }

  // 取最长匹配的菜单项再判断可见性：否则 /admin/tables、/admin/reviews 这类隐藏项
  // 会被前缀 /admin 误判为可访问（hiddenForRoles 只从 menusFor 移除，不会删路由）。
  const accessible = menusFor(userStore.user)
  const matchedMenuPath = menuCatalog
    .map((menu) => menu.path)
    .filter((path) => to.path === path || to.path.startsWith(`${path}/`))
    .sort((a, b) => b.length - a.length)[0]
  const allowed = matchedMenuPath !== undefined && accessible.some((menu) => menu.path === matchedMenuPath)
  if (!allowed) {
    return { path: '/403' }
  }
  return true
})

router.afterEach((to) => {
  const title = to.meta.title as string | undefined
  document.title = title ? `${title} · 连锁餐饮` : '连锁餐饮'
})

export default router
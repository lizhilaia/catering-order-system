<script setup lang="ts">
import TableOverview from './TableOverview.vue'

/**
 * 收银台入口（I-11）。
 *
 * 交付物按提示词包落在 views/pos/ 下：总览组件是 TableOverview.vue，
 * 本文件只做入口渲染。未新增 /pos/table 路由，/pos 仍由路由表直接指向这里
 * （偏离说明见 README 7.19 与交接卡）。
 */
</script>

<template>
  <TableOverview />
</template>
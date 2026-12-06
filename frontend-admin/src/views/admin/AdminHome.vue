<script setup lang="ts">
const columns = [
  { prop: 'name', label: '名称' },
  { prop: 'status', label: '状态' },
  { prop: 'updatedAt', label: '更新时间' }
]
</script>

<template>
  <el-card shadow="never">
    <template #header>
      <div class="page-header">
        <span>管理后台</span>
        <el-tag type="info" size="small">占位页 · I-01</el-tag>
      </div>
    </template>
    <p class="hint">门店、桌台、菜品与账号页面已按迭代落地；统计报表见侧栏「统计报表」（I-15）。</p>
    <el-table :data="[]" empty-text="暂无数据">
      <el-table-column v-for="col in columns" :key="col.prop" :prop="col.prop" :label="col.label" />
    </el-table>
  </el-card>
</template>

<style scoped>
.page-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-weight: 600;
}

.hint {
  margin: 0 0 16px;
  color: var(--el-text-color-secondary);
  font-size: 14px;
}
</style>
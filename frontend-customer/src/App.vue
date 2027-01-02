<script setup lang="ts">
import { onLaunch } from '@dcloudio/uni-app'

onLaunch(() => {
  // I-01 骨架：仅占位，后续迭代在此解析桌码参数并建立桌台上下文
})
</script>

<style>
page {
  /* I-26：集中顾客端色值（page 级 CSS 变量，H5 与小程序均支持） */
  --h5-brand: #ff6b35;
  --h5-brand-deep: #d4380d;
  --h5-text: #1a1a1a;
  --h5-muted: #888888;
  --h5-bg: #f7f7f7;
  --h5-border: #f0f0f0;
  background-color: #f7f7f7;
  color: #1a1a1a;
}
</style>
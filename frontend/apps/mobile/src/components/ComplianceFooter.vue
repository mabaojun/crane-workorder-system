<script setup lang="ts">
// 备案信息页脚：按管局要求在各端首页底部展示主办单位名称与 ICP 备案号，
// H5 端备案号可点击跳转工信部备案查询系统核验；小程序端展示文本。
import { onMounted, ref } from 'vue'
import { ICP_URL, icpCode, icpOwner, loadBranding } from '@crane/shared/api/branding'

const owner = ref(icpOwner())
const code = ref(icpCode())

onMounted(async () => {
  await loadBranding()
  owner.value = icpOwner()
  code.value = icpCode()
})
</script>

<template>
  <view class="icp-footer">
    <text class="icp-owner">{{ owner }}</text>
    <!-- #ifdef H5 -->
    <a class="icp-code" :href="ICP_URL" target="_blank" rel="noopener noreferrer">{{ code }}</a>
    <!-- #endif -->
    <!-- #ifndef H5 -->
    <text class="icp-code">{{ code }}</text>
    <!-- #endif -->
  </view>
</template>

<style scoped>
.icp-footer {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--sub);
}
.icp-owner {
  font-size: 12px;
  color: var(--sub);
}
.icp-code {
  font-size: 12px;
  color: var(--sub);
  text-decoration: none;
}
</style>

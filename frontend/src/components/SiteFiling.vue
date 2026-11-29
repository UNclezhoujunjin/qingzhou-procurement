<script setup lang="ts">
const filing = import.meta.env.VITE_SITE_ICP_NUMBER?.trim()
</script>
<template>
 <div class="site-filing">
  <span>个人编程实践 · 采购与库存模拟项目</span>
  <a v-if="filing" href="https://beian.miit.gov.cn/" target="_blank" rel="noopener noreferrer">{{filing}}</a>
 </div>
</template>

<style scoped>
.site-filing{display:flex;justify-content:center;align-items:center;flex-wrap:wrap;gap:8px 16px;font-size:11px;line-height:1.8;color:#718096;text-align:center;padding:12px 0}
.site-filing a{color:inherit;text-decoration:none}
.site-filing a:hover{text-decoration:underline;color:#46648e}
.site-filing a:focus-visible{outline:2px solid #46648e;outline-offset:3px}
</style>

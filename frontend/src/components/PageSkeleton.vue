<script setup lang="ts">
withDefaults(defineProps<{variant?:'dashboard'|'table'}>(),{variant:'table'})
</script>
<template>
 <section class="page-skeleton" role="status" aria-label="正在加载页面内容">
  <span class="sr-only">正在读取业务数据，请稍候。</span>
  <div v-if="variant==='dashboard'" class="skeleton-metrics" aria-hidden="true">
   <article v-for="i in 4" :key="i" class="panel skeleton-card"><div class="skeleton-line skeleton-short"/><div class="skeleton-line skeleton-number"/><div class="skeleton-line skeleton-medium"/></article>
  </div>
  <div class="panel skeleton-table" aria-hidden="true">
   <div class="skeleton-table-head"><div class="skeleton-line skeleton-medium"/><div class="skeleton-line skeleton-short"/></div>
   <div v-for="i in 5" :key="i" class="skeleton-row"><div class="skeleton-line"/><div class="skeleton-line"/><div class="skeleton-line"/><div class="skeleton-line"/></div>
  </div>
 </section>
</template>

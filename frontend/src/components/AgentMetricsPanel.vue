<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api } from '../api'
type Metrics={startedAt:string;windowLimit:number;requests:number;modelRequests:number;directRequests:number;modelSuccesses:number;fallbackQueries:number;avgMs:number;p95Ms:number;modelAvgMs:number;modelStatuses:Record<string,number>;executionErrors:number}
const data=ref<Metrics|null>(null),loading=ref(false),error=ref('')
async function load(){loading.value=true;error.value='';try{data.value=await api<Metrics>('/inventory/agent/metrics')}catch(e){error.value=(e as Error).message}finally{loading.value=false}}
const rate=(a:number,b:number)=>b?(100*a/b).toFixed(1)+'%':'—'
const duration=(v:number,n:number)=>n?Math.round(v)+' ms':'—'
const labels:Record<string,string>={ready:'有效模型响应',unconfigured:'模型未配置',busy:'限流或繁忙',timeout:'超时',invalid_reply:'无效计划',authorization:'授权失败',billing:'计费失败',provider_rejected:'上游拒绝',unavailable:'不可用',connection:'连接失败'}
onMounted(load)
</script>
<template>
 <section class="panel ai-metrics">
  <div class="ai-metrics-heading"><div><h2>智能体运行监控</h2><p>统计本进程最近 {{data?.windowLimit??500}} 次智能体请求，重启后清零。</p></div><button class="btn" :disabled="loading" @click="load">{{loading?'刷新中…':'刷新指标'}}</button></div>
  <p v-if="error" class="form-error">{{error}}</p>
  <template v-if="data">
   <div class="ai-metrics-grid">
    <div><span>模型请求成功率</span><strong>{{rate(data.modelSuccesses,data.modelRequests)}}</strong><small>{{data.modelSuccesses}} / {{data.modelRequests}} 次模型请求</small></div>
    <div><span>降级查询比例</span><strong>{{rate(data.fallbackQueries,data.modelRequests)}}</strong><small>{{data.fallbackQueries}} 次降级 / {{data.modelRequests}} 次模型请求</small></div>
    <div><span>平均响应耗时</span><strong>{{duration(data.avgMs,data.requests)}}</strong><small>全部智能体请求</small></div>
    <div><span>P95 响应耗时</span><strong>{{duration(data.p95Ms,data.requests)}}</strong><small>95% 请求不超过此值</small></div>
   </div>
   <p>共 {{data.requests}} 次请求 · 直接查询 {{data.directRequests}} 次 · 工具执行失败 {{data.executionErrors}} 次 · 模型阶段平均 {{duration(data.modelAvgMs,data.modelRequests)}}</p>
   <div class="ai-statuses"><span v-for="(count,status) in data.modelStatuses" :key="status">{{labels[status]||status}}：{{count}}</span></div>
   <p class="small-copy muted">直接查询独立统计；模型成功率包含有效计划解析，分母含未配置与本地限流。工具选择正确率和业务结果准确率通过有标准答案的离线评测获得。</p>
  </template>
 </section>
</template>
<style scoped>
.ai-metrics{padding:22px;margin-bottom:20px}.ai-metrics-heading{display:flex;justify-content:space-between;align-items:center;gap:12px;margin-bottom:18px}.ai-metrics h2{font-size:19px}.ai-metrics p{font-size:12px;color:#6b809c;margin:8px 0}.ai-metrics-grid{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}.ai-metrics-grid>div{padding:16px;background:#f2f6fc;border-radius:9px}.ai-metrics-grid span,.ai-metrics-grid small{display:block;font-size:11px;color:#60758e}.ai-metrics-grid strong{display:block;font-size:24px;color:#2852a5;margin:9px 0}.ai-statuses{display:flex;gap:8px;flex-wrap:wrap}.ai-statuses span{background:#edf2fa;border-radius:5px;padding:6px 9px;font-size:12px}@media(max-width:850px){.ai-metrics-grid{grid-template-columns:repeat(2,minmax(0,1fr))}}
.ai-metrics p,.ai-statuses span{font-size:13px;color:#435974}.ai-metrics-grid span,.ai-metrics-grid small{font-size:13px;color:#52647b}
</style>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { api } from '../api'
const props=defineProps<{requestId:string;version:number}>()
type Analysis={title:string;summary:string;warnings:string[];note:string}
const data=ref<Analysis|null>(null),error=ref(''),loading=ref(false)
let sequence=0
async function load(){
 const seq=++sequence;data.value=null;error.value='';loading.value=true
 try{const response=await api<Analysis>('/inventory/agent/approval/'+encodeURIComponent(props.requestId));if(seq===sequence)data.value=response}
 catch(e){if(seq===sequence)error.value=(e as Error).message}
 finally{if(seq===sequence)loading.value=false}
}
watch(()=>[props.requestId,props.version],load,{immediate:true})
</script>
<template>
 <section class="approval-insights">
  <h3>AI 审批辅助</h3><p v-if="loading">正在核对价格、预算和潜在重复申请…</p>
  <p v-else-if="error" class="form-error">{{error}}</p>
  <template v-else-if="data"><p>{{data.summary}}</p><ul v-if="data.warnings.length"><li v-for="warning in data.warnings" :key="warning">{{warning}}</li></ul><p v-else>未发现规则内的风险提示。</p><p class="small-copy muted">{{data.note}}</p></template>
  <button type="button" class="btn" :disabled="loading" @click="load">重新分析</button>
 </section>
</template>
<style scoped>
.approval-insights{background:#f1f5ff;border:1px solid #dbe7ff;padding:15px;border-radius:9px;margin:14px 0}.approval-insights h3{font-size:15px;margin-bottom:8px;color:#2a4f90}.approval-insights p,.approval-insights li{font-size:12px;line-height:1.65}.approval-insights ul{margin:8px 0;padding-left:18px;color:#a05a1b}.approval-insights .btn{margin-top:10px}
.approval-insights p,.approval-insights li{font-size:14px;line-height:1.75;color:#435974}.approval-insights ul li{color:#8b4b18}
</style>

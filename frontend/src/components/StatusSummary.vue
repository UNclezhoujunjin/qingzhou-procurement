<script setup lang="ts">
import {computed} from 'vue'
const props=defineProps<{kind:'requests'|'orders';counts:{status:string;total:number}[];selected:string;disabled?:boolean;teachingStatus?:string}>()
const emit=defineEmits<{select:[status:string]}>()
const names:Record<string,string>={PENDING:'待审批',APPROVED:'待下单',ORDERED:'收货中',RECEIVED:'已收齐',REJECTED:'已驳回',WITHDRAWN:'已撤回',CLOSED:'已结束',OPEN:'待收货',PARTIAL:'部分收货',RETURNED:'已退货',CANCELLED:'已取消',TERMINATED:'已终止'}
const order=computed(()=>props.kind==='requests'?['PENDING','APPROVED','ORDERED','RECEIVED','REJECTED','WITHDRAWN','CLOSED']:['OPEN','PARTIAL','RECEIVED','RETURNED','CANCELLED','TERMINATED','CLOSED'])
const rows=computed(()=>order.value.map(status=>({status,name:names[status],total:Number(props.counts.find(c=>c.status===status)?.total||0)})))
const total=computed(()=>rows.value.reduce((s,r)=>s+r.total,0))
const proportion=(count:number)=>total.value>0?count/total.value*100:0
</script>
<template>
 <section class="panel status-summary" aria-label="业务状态分布">
  <div class="status-summary-head"><div><h2>{{kind==='requests'?'采购申请状态分布':'采购订单交付分布'}}</h2><p>当前可见范围及申请类型 · 不随关键词筛选变化</p></div><button type="button" class="btn compact" :class="{active:selected==='ALL'}" :disabled="disabled" @click="emit('select','ALL')">全部 {{total}} 笔</button></div>
  <div v-if="total>0" class="status-summary-track" aria-hidden="true"><span v-for="row in rows.filter(r=>r.total)" :key="row.status" :class="'segment-'+row.status" :style="{width:proportion(row.total)+'%'}"/></div>
  <div class="status-summary-items"><button v-for="row in rows" :key="row.status" type="button" class="status-summary-item" :class="{active:selected===row.status}" :data-training-highlight="teachingStatus===row.status&&selected!==row.status&&row.total>0||undefined" :aria-pressed="selected===row.status" :disabled="disabled" @click="emit('select',row.status)"><span><i :class="'segment-'+row.status"/>{{row.name}}</span><strong>{{row.total}}</strong></button></div>
 </section>
</template>

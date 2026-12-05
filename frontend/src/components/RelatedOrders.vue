<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ArrowRight, PackageCheck, ClipboardList, Truck } from 'lucide-vue-next'
import { api } from '../api'

const props = defineProps<{requestId:string; canOpen:boolean; canReceive?:boolean; statuses:Record<string,string>}>()
const emit = defineEmits<{open:[id:string]; receive:[id:string]}>()
interface RelatedOrder {
  id:string
  number:string
  supplier_name:string
  fulfillment_status:string
  lifecycle_state:string
  lines:{product_name:string;unit:string;quantity:number;net_received:number;remaining:number}[]
}
const orders = ref<RelatedOrder[]>([])
const loading = ref(true)
const error = ref('')
function receivable(order:RelatedOrder){return order.lifecycle_state==='ACTIVE'&&order.lines.some(line=>line.remaining>0)}
function canRegister(order:RelatedOrder){return !!props.canOpen&&!!props.canReceive&&receivable(order)}
const pendingOrders=computed(()=>orders.value.filter(receivable).length)
const ordered=computed(()=>[...orders.value].sort((a,b)=>Number(receivable(b))-Number(receivable(a))))
function percent(line:RelatedOrder['lines'][number]){return Math.min(100,Math.max(0,line.quantity>0?Math.round(line.net_received/line.quantity*100):0))}

async function load() {
  loading.value=true
  error.value=''
  try {
    orders.value=await api<RelatedOrder[]>(`/requests/${props.requestId}/orders`)
  } catch (e) {
    error.value=(e as Error).message
  } finally {
    loading.value=false
  }
}
onMounted(load)
</script>

<template>
  <section class="related-orders-panel" aria-label="关联采购订单及收货进度">
    <header class="related-orders-header"><div><span class="related-kicker"><Truck :size="17"/> 交付与收货</span><h3>关联采购订单</h3></div><span v-if="!loading&&!error&&orders.length" class="related-count">{{orders.length}} 笔订单 · {{pendingOrders}} 笔待收货</span></header>
    <p v-if="loading" role="status">正在读取订单进度…</p>
    <p v-else-if="error" class="form-error" role="alert">{{error}} <button class="btn" @click="load">重试</button></p>
    <p v-else-if="!orders.length" class="muted">这笔申请尚未生成订单。</p>
    <p v-if="!loading&&!error&&pendingOrders" class="related-next">{{canReceive?'下一步：选择待收货订单，核对实际到货数量后登记收货。':'下一步由仓库管理员或系统管理员登记实际收货，你可在此跟进进度。'}}</p>
    <article v-for="order in ordered" :key="order.id" class="related-order" :class="{'awaiting-receipt':receivable(order)}">
      <div class="related-order-head"><div><strong>{{order.supplier_name}}</strong><small class="document-number">{{order.number}}</small></div><span class="status" :class="order.fulfillment_status">{{statuses[order.fulfillment_status]||order.fulfillment_status}}</span></div>
      <div v-if="canOpen" class="related-order-actions">
        <button v-if="canRegister(order)" type="button" class="btn primary" @click="emit('receive',order.id)"><PackageCheck :size="17"/>登记收货<ArrowRight :size="15"/></button>
        <button type="button" class="btn" @click="emit('open',order.id)"><ClipboardList :size="16"/>查看订单和收退货记录</button>
      </div>
      <div v-for="(line,index) in order.lines" :key="index" class="related-line">
        <div class="related-line-head"><strong>{{line.product_name}}</strong><span>{{percent(line)}}%</span></div>
        <progress :value="percent(line)" max="100" :aria-label="line.product_name+'净收货进度'"/>
        <div class="related-line-stats"><span>订购 {{line.quantity}} {{line.unit}}</span><span>净收 {{line.net_received}} {{line.unit}}</span><strong>{{order.lifecycle_state==='ACTIVE'?'待收':'未交付'}} {{line.remaining}} {{line.unit}}</strong></div>
      </div>
    </article>
  </section>
</template>

<style scoped>
.related-orders-panel{border:1px solid #dce7f5;border-radius:12px;padding:16px;background:#f7faff;margin:14px 0 18px;display:grid;gap:12px;min-width:0}.related-orders-header,.related-order-head,.related-line-head{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap}.related-orders-header h3{font-size:17px;color:#264465;margin:5px 0 0}.related-kicker{display:flex;align-items:center;gap:6px;font-size:12px;font-weight:600;color:#315bb3}.related-count{background:#eaf1ff;color:#315bb3;border-radius:8px;padding:7px 10px;font-size:13px}.related-next{margin:0;color:#395e91;font-size:14px;line-height:1.6}.related-order{padding:15px;border:1px solid #dbe5f2;border-radius:10px;background:white;display:grid;gap:10px}.related-order.awaiting-receipt{border-left:3px solid #dca44d}.related-order-head strong{font-size:15px;color:#244467}.related-order-head small{display:block;overflow-wrap:anywhere;margin-top:4px}.related-order-actions{display:flex;gap:8px;flex-wrap:wrap}.related-order-actions .btn{min-height:39px}.related-line{border-top:1px solid #e6edf5;padding-top:10px;display:grid;gap:6px}.related-line-head strong{font-size:14px;color:#314b69}.related-line-head span{font-size:13px;color:#5775a2}.related-line progress{width:100%;height:8px;accent-color:#397ccb;border:0;border-radius:10px}.related-line-stats{display:flex;gap:12px;flex-wrap:wrap;font-size:13px;color:#627892}.related-line-stats strong{color:#885e20;font-weight:600}@media(max-width:600px){.related-orders-panel{padding:12px}.related-order{padding:12px}.related-order-actions .btn{flex:1 1 auto;justify-content:center}.related-line-stats{gap:8px}}
</style>

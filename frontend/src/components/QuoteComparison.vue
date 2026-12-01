<script setup lang="ts">
import type {QuoteComparison} from '../api'
defineProps<{result:QuoteComparison}>()
const money=(n:number)=>new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'}).format(n)
</script>
<template>
 <div class="quote-comparison">
  <h3>{{result.product.name}} · {{result.product.sku}}</h3>
  <p>{{result.summary}}</p>
  <div class="quote-stats"><div><small>本次询价数量</small><strong>{{result.quantity}} {{result.product.unit}}</strong></div><div><small>有效报价供应商</small><strong>{{result.quotes.length}} 家</strong></div><div><small>历史加权成交均价</small><strong>{{result.historicalAverage===null?'暂无数据':money(result.historicalAverage)}}</strong></div></div>
  <p v-if="!result.quotes.length" class="form-hint">暂无符合数量和有效期条件的真实报价。</p>
  <div v-else class="table-scroll"><table><thead><tr><th>供应商</th><th>报价单价</th><th>预估总额</th><th>起订量</th><th>交期</th><th>有效期至</th></tr></thead><tbody><tr v-for="(q,i) in result.quotes" :key="q.id"><td>{{q.supplier_name}} <span v-if="i===0" class="category-tag">最低报价</span></td><td>{{money(q.unit_price)}}</td><td>{{money(q.total??0)}}</td><td>{{q.min_quantity}}</td><td>{{q.lead_days}} 天</td><td>{{q.valid_until}}</td></tr></tbody></table></div>
  <h3>历史成交价格 · 最近 {{result.days}} 天</h3>
  <p v-if="!result.history.length" class="muted">没有已净收货的历史采购记录，暂无法判断价格趋势。</p>
  <template v-else>
   <p v-if="result.trendChangePercent!==undefined">首末有数据月份的加权均价变化：<b>{{result.trendChangePercent>0?'+':''}}{{result.trendChangePercent}}%</b>。</p>
   <div v-if="result.trend.length" class="quote-trend"><div v-for="m in result.trend" :key="m.month"><span>{{m.month}}</span><div class="quote-bar"><div :style="{width:(m.averagePrice/Math.max(1,...result.trend.map(r=>r.averagePrice))*100)+'%'}"></div></div><b>{{money(m.averagePrice)}}</b></div></div>
   <div class="table-scroll"><table><thead><tr><th>订单</th><th>供应商</th><th>下单日期</th><th>成交单价</th><th>净收货量</th></tr></thead><tbody><tr v-for="h in result.history" :key="h.order_number"><td>{{h.order_number}}</td><td>{{h.supplier_name}}</td><td>{{h.order_date}}</td><td>{{money(h.unit_price)}}</td><td>{{h.net_quantity}}</td></tr></tbody></table></div>
   <p class="small-copy muted">展示最近 {{result.history.length}} / {{result.historyCount}} 笔明细；均价按全部匹配记录的净收货数量加权。</p>
  </template>
  <p class="small-copy muted">数据来源：{{result.source}}。报价仅供采购决策，不会自动替换商品参考价或已审批订单价格。</p>
 </div>
</template>
<style scoped>
.quote-comparison{display:grid;gap:12px;min-width:0}.quote-comparison h3{font-size:16px}.quote-stats{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:8px}.quote-stats>div{background:#edf3ff;padding:12px;border-radius:8px}.quote-stats strong{display:block;font-size:18px;margin-top:6px;color:#2c4c85}.quote-comparison table{min-width:560px}.quote-trend{display:grid;gap:9px}.quote-trend>div{display:grid;grid-template-columns:70px 1fr 90px;gap:8px;align-items:center;font-size:13px}.quote-bar{height:13px;background:#e6edf8;border-radius:8px;overflow:hidden}.quote-bar>div{background:#315fe9;height:100%;border-radius:8px}
</style>

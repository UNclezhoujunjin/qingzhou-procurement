<script setup lang="ts">
import {computed,onMounted,ref} from 'vue'
import {api,post} from '../api'
import PageSkeleton from './PageSkeleton.vue'
import {BarChart3,CalendarDays,ChartLine,Package,ShoppingCart,Wallet,Sparkles,RefreshCw} from 'lucide-vue-next'
type Row=Record<string,any>
type Dashboard={from:string;to:string;department:string;departments:string[];warehouses?:{id:number;name:string}[];warehouseId?:number;purchase?:{metrics:Row;statuses:Row[];trend:Row[];categories:Row[];approvalSample:number;approvalHours:number};inventory?:{value:number;lowStock:number;alerts:Row[];idle:Row[];warehouses:Row[];issueValue:number;consumptionRatio:number};suppliers?:{ranking:Row[];priceTrend:Row[]};budgets?:Row[];recommendations:{id:string;text:string}[]}
const data=ref<Dashboard>(),busy=ref(false),error=ref(''),analysis=ref<{status:string;recommendations:string[]}>(),analyzing=ref(false),analysisError=ref('')
const filter=ref({from:'',to:'',department:'',warehouseId:0})
const money=(n:number)=>new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'}).format(Number(n||0))
const percent=(n:number)=>new Intl.NumberFormat('zh-CN',{style:'percent',maximumFractionDigits:1}).format(Number(n||0))
const period=(r:Row)=>r.period_year+'-'+String(r.period_month).padStart(2,'0')
const names:Record<string,string>={PENDING:'待审批',APPROVED:'待下单',ORDERED:'已下单',RECEIVED:'已收货',REJECTED:'已驳回'}
const trend=computed(()=>data.value?.purchase?.trend||[])
const maximum=(rows:Row[],field:string)=>Math.max(1,...rows.map(r=>Number(r[field]||0)))
const width=(n:number,max:number)=>Math.max(0,Math.min(100,Number(n||0)/max*100))+'%'
const applied=ref({from:'',to:'',department:'',warehouseId:0})
async function load(){
 if(busy.value||analyzing.value)return
 busy.value=true;error.value='';analysis.value=undefined;analysisError.value=''
 try{
  const qs=new URLSearchParams();for(const [key,value] of Object.entries(filter.value))if(value)qs.set(key,String(value))
  const response=await api<Dashboard>('/analytics?'+qs)
  data.value=response;filter.value={from:response.from,to:response.to,department:response.department,warehouseId:response.warehouseId||0};applied.value={...filter.value}
 }catch(e){error.value=(e as Error).message}finally{busy.value=false}
}
async function analyze(){
 if(!data.value||busy.value||analyzing.value)return
 analyzing.value=true;analysisError.value=''
 try{analysis.value=await post('/analytics/analysis',{...applied.value,warehouseId:applied.value.warehouseId||null})}catch(e){analysisError.value=(e as Error).message}finally{analyzing.value=false}
}
onMounted(load)
</script>

<template>
  <div class="analytics">
   <form class="analytics-filter panel" @submit.prevent="load">
    <div class="analytics-filter-title"><CalendarDays :size="20"/><div><strong>分析范围</strong><small>日期用于业务发生期间；库存为当前快照。</small></div></div>
    <label>开始日期<input v-model="filter.from" type="date" :max="filter.to||undefined" :disabled="busy||analyzing"/></label>
    <label>结束日期<input v-model="filter.to" type="date" :min="filter.from||undefined" :disabled="busy||analyzing"/></label>
    <label v-if="data?.departments.length">采购 / 预算部门<select v-model="filter.department" :disabled="busy||analyzing"><option value="">全部可见部门</option><option v-for="d in data.departments" :key="d">{{d}}</option></select></label>
    <label v-if="data?.warehouses">库存仓库<select v-model.number="filter.warehouseId" :disabled="busy||analyzing"><option :value="0">全部仓库</option><option v-for="w in data.warehouses" :key="w.id" :value="w.id">{{w.name}}</option></select></label>
    <button class="btn primary" :disabled="busy||analyzing"><RefreshCw :size="16" :class="{spin:busy}"/>应用筛选</button>
   </form>
   <p v-if="error" class="form-error" role="alert">{{error}} <button class="btn compact" @click="load">重试</button></p>
   <PageSkeleton v-if="busy&&!data" variant="dashboard"/>
   <p v-else-if="busy" class="page-loading" role="status"><RefreshCw :size="16" class="spin"/> 正在更新经营数据…</p>
   <template v-if="data">
    <div class="analytics-caption">统计范围：{{data.from}} 至 {{data.to}} · {{data.department||'全部可见部门'}}。不同业务模块按各自口径统计，不跨维度混算。</div>
    <div class="analytics-kpis">
     <article v-if="data.purchase" class="metric"><div><span>有效申请金额</span><ShoppingCart :size="20"/></div><strong>{{money(data.purchase.metrics.amount)}}</strong><p>非驳回、有效申请 · 非实付</p></article>
     <article v-if="data.purchase" class="metric"><div><span>采购申请</span><BarChart3 :size="20"/></div><strong>{{data.purchase.metrics.requests}}<small>笔</small></strong><p>{{data.purchase.metrics.lines}} 项商品明细</p></article>
     <article v-if="data.inventory" class="metric"><div><span>当前库存参考价值</span><Package :size="20"/></div><strong>{{money(data.inventory.value)}}</strong><p>所选仓库 · 当前参考单价</p></article>
     <article v-if="data.inventory" class="metric"><div><span>全局低库存预警</span><ChartLine :size="20"/></div><strong>{{data.inventory.lowStock}}<small>项</small></strong><p>安全库存为商品全局阈值</p></article>
     <article v-if="data.purchase" class="metric"><div><span>审批平均历时</span><Wallet :size="20"/></div><strong>{{data.purchase.approvalSample?data.purchase.approvalHours.toFixed(1)+' 小时':'暂无样本'}}</strong><p>从创建到本轮最终决定 · {{data.purchase.approvalSample}} 笔</p></article>
    </div>
    <section v-if="data.purchase" class="analytics-section">
      <h2>采购分析</h2><div class="analytics-charts">
       <article class="panel analytics-card"><h3>月度采购申请金额</h3><p class="muted">有效申请明细金额，按创建月份统计</p><div v-if="trend.length" class="analytics-bars"><div v-for="row in trend" :key="period(row)" class="analytics-bar"><span>{{period(row)}}</span><i><b :style="{width:width(row.amount,maximum(trend,'amount'))}"/></i><strong>{{money(row.amount)}}</strong></div></div><p v-else class="analytics-empty">当前范围暂无采购申请</p></article>
       <article class="panel analytics-card"><h3>采购分类支出</h3><p class="muted">按商品当前分类汇总</p><div v-if="data.purchase.categories.length" class="analytics-bars"><div v-for="row in data.purchase.categories" :key="row.category" class="analytics-bar"><span>{{row.category}}</span><i><b :style="{width:width(row.amount,maximum(data.purchase.categories,'amount'))}"/></i><strong>{{money(row.amount)}}</strong></div></div><p v-else class="analytics-empty">暂无分类支出</p></article>
       <article class="panel analytics-card"><h3>采购流程状态</h3><div class="analytics-status"><div v-for="row in data.purchase.statuses" :key="row.status"><span>{{names[row.status]||row.status}}</span><strong>{{row.total}} 笔</strong></div></div><p v-if="!data.purchase.statuses.length" class="analytics-empty">暂无申请状态</p></article>
      </div>
    </section>
    <section v-if="data.inventory" class="analytics-section"><h2>库存分析</h2><div class="analytics-charts">
      <article class="panel analytics-card"><h3>分仓库存价值</h3><p class="muted">所有仓库当前账面数量 × 参考价格</p><div class="analytics-bars"><div v-for="row in data.inventory.warehouses" :key="row.id" class="analytics-bar"><span>{{row.name}}</span><i><b :style="{width:width(row.stock_value,maximum(data.inventory.warehouses,'stock_value'))}"/></i><strong>{{money(row.stock_value)}}</strong></div></div></article>
      <article class="panel analytics-card"><h3>期间库存消耗参考</h3><p class="muted">净领用按当前参考价估值 / 当前库存价值；非财务库存周转率。</p><strong class="analytics-emphasis">{{data.inventory.value>0?percent(data.inventory.consumptionRatio):'暂无可比库存'}}</strong><p>净领用参考金额 {{money(data.inventory.issueValue)}}</p></article>
      <article class="panel analytics-card"><h3>全局缺货预警</h3><p class="muted">最多展示20项，安全线不按仓库拆分</p><div class="analytics-table"><table><thead><tr><th>商品</th><th>库存</th><th>安全线</th></tr></thead><tbody><tr v-for="row in data.inventory.alerts" :key="row.sku"><td>{{row.name}}</td><td>{{row.stock}} {{row.unit}}</td><td>{{row.minimum}}</td></tr></tbody></table><p v-if="!data.inventory.alerts.length" class="analytics-empty">暂无低库存商品</p></div></article>
      <article class="panel analytics-card"><h3>有结存但无领用记录</h3><p class="muted">所选期间及仓库；最多20项，供滞销排查</p><div class="analytics-table"><table><thead><tr><th>商品</th><th>结存</th><th>价值</th></tr></thead><tbody><tr v-for="row in data.inventory.idle" :key="row.sku"><td>{{row.name}}</td><td>{{row.quantity}} {{row.unit}}</td><td>{{money(row.value)}}</td></tr></tbody></table><p v-if="!data.inventory.idle.length" class="analytics-empty">暂无需排查的商品</p></div></article>
    </div></section>
    <section v-if="data.suppliers" class="analytics-section"><h2>供应商与历史价格</h2><div class="analytics-charts">
      <article class="panel analytics-card"><h3>供应商采购金额排名</h3><p class="muted">按下单日期；已收货笔数不代表准时交付率。</p><div class="analytics-table"><table><thead><tr><th>供应商</th><th>采购金额</th><th>已收货/订单</th><th>登记交期</th></tr></thead><tbody><tr v-for="row in data.suppliers.ranking" :key="row.name"><td>{{row.name}}</td><td>{{money(row.amount)}}</td><td>{{row.received}} / {{row.orders}}</td><td>{{row.lead_time_days==null?'未登记':row.lead_time_days+' 天'}}</td></tr></tbody></table><p v-if="!data.suppliers.ranking.length" class="analytics-empty">暂无有效订单</p></div></article>
      <article class="panel analytics-card"><h3>商品月度采购均价</h3><p class="muted">按同一商品净收货数量加权，最多100条</p><div class="analytics-table"><table><thead><tr><th>商品 / 月份</th><th>均价</th><th>净收货量</th></tr></thead><tbody><tr v-for="row in data.suppliers.priceTrend" :key="row.sku+period(row)"><td>{{row.product_name}}<br/><small>{{period(row)}}</small></td><td>{{money(row.average_price)}}</td><td>{{row.net_quantity}}</td></tr></tbody></table><p v-if="!data.suppliers.priceTrend.length" class="analytics-empty">暂无已净收货的价格历史</p></div></article>
    </div></section>
    <section v-if="data.budgets" class="analytics-section"><h2>部门预算执行</h2><article class="panel analytics-card"><p class="muted">与筛选区间相交的完整预算周期；月度与年度预算不叠加。</p><div class="analytics-table"><table><thead><tr><th>部门 / 周期</th><th>预算</th><th>占用</th><th>已执行</th><th>剩余</th><th>使用率</th></tr></thead><tbody><tr v-for="row in data.budgets" :key="row.department+row.period_start+row.period_kind"><td>{{row.department}}<br/><small>{{row.period_start}} · {{row.period_kind==='MONTH'?'月度':'年度'}}</small></td><td>{{money(row.amount)}}</td><td>{{money(row.reserved)}}</td><td>{{money(row.executed)}}</td><td>{{money(row.remaining)}}</td><td>{{row.amount>0?percent((Number(row.reserved)+Number(row.executed))/row.amount):'—'}}</td></tr></tbody></table><p v-if="!data.budgets.length" class="analytics-empty">当前范围暂无已配置部门预算</p></div></article></section>
    <article class="panel analytics-advice"><div class="analytics-advice-head"><div><h2><Sparkles :size="21"/> AI 经营分析</h2><p class="muted">根据本期指标识别待处理事项，由模型选择优先级；不会执行采购或审批。</p></div><button class="btn primary" :disabled="analyzing||busy" @click="analyze">{{analyzing?'分析中…':'生成经营建议'}}</button></div><p v-if="analysisError" class="form-error">{{analysisError}}</p><p v-if="analysis" class="analytics-caption">{{analysis.status==='model'?'模型已完成建议优先级排序':'模型不可用或回复未通过校验，展示系统规则建议'}}</p><ol><li v-for="(item,i) in (analysis?.recommendations||data.recommendations.map(r=>r.text))" :key="i">{{item}}</li></ol></article>
   </template>
  </div>
</template>
<style scoped>
.analytics{display:grid;gap:18px;min-width:0}.analytics-filter{display:flex;gap:12px;align-items:flex-end;flex-wrap:wrap;padding:16px}.analytics-filter-title{display:flex;align-items:center;gap:9px;color:#315a9d;flex:1 1 190px}.analytics-filter-title strong,.analytics-filter-title small{display:block}.analytics-filter-title small{font-size:12px;color:#61748d;margin-top:4px}.analytics-filter label{flex:1 1 140px;font-size:13px;min-width:0}.analytics-filter input,.analytics-filter select{width:100%;margin-top:5px}.analytics-caption{font-size:13px;color:#59708b}.analytics-kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,210px),1fr));gap:12px}.analytics-kpis .metric{min-width:0}.analytics-kpis .metric strong{font-size:clamp(20px,2vw,28px);overflow-wrap:anywhere}.analytics-section{display:grid;gap:12px}.analytics-section h2,.analytics-advice h2{font-size:19px;margin:0;color:#183557}.analytics-charts{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,420px),1fr));gap:14px}.analytics-card{padding:18px;min-width:0}.analytics-card h3{font-size:16px;margin:0 0 7px;color:#203b5d}.analytics-card p{font-size:13px;line-height:1.6}.analytics-bars{display:grid;gap:12px;margin-top:16px}.analytics-bar{display:grid;grid-template-columns:minmax(82px,1fr) minmax(55px,2fr) auto;align-items:center;gap:9px;font-size:13px}.analytics-bar span{overflow-wrap:anywhere}.analytics-bar i{background:#edf1f8;height:12px;border-radius:20px;overflow:hidden}.analytics-bar b{display:block;height:100%;background:linear-gradient(90deg,#2d5bdb,#6e95f7);border-radius:20px}.analytics-bar strong{font-size:13px;white-space:nowrap}.analytics-status{display:grid;grid-template-columns:repeat(auto-fit,minmax(100px,1fr));gap:9px}.analytics-status div{padding:12px;background:#f2f6fd;border-radius:9px;display:grid;gap:6px;color:#4d6585}.analytics-status strong,.analytics-emphasis{color:#2857c1;font-size:22px}.analytics-table{overflow:auto;max-height:340px}.analytics-table table{width:100%;min-width:360px;font-size:13px}.analytics-table th,.analytics-table td{padding:9px;white-space:nowrap;text-align:left}.analytics-empty{padding:20px;text-align:center;color:#6f8196}.analytics-advice{padding:18px;background:#f7faff}.analytics-advice-head{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:10px}.analytics-advice h2{display:flex;align-items:center;gap:7px}.analytics-advice ol{margin:12px 0 0;padding-left:22px;color:#3e526b;line-height:1.8}.analytics-advice li{padding:5px 0}.analytics-advice p{font-size:13px}@media(max-width:600px){.analytics-filter,.analytics-card{padding:12px}.analytics-filter label{flex-basis:130px}.analytics-filter button{width:100%}.analytics-bar{grid-template-columns:75px minmax(30px,1fr) auto}}
</style>

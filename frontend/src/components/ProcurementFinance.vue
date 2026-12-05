<script setup lang="ts">
import {computed,nextTick,onMounted,ref} from 'vue'
import {X,RefreshCw} from 'lucide-vue-next'
import {api,post,ApiError} from '../api'
type Summary={id:string;number:string;supplier_name:string;fulfillment_status:string;status?:string;net_amount?:number;invoiced?:number;paid?:number;remaining?:number;due_date?:string|null}
type AdjustmentKind='REFUND'|'INVOICE_CREDIT'|'PAYMENT_REVERSAL'
type PaymentRequest={id:string;order_id:string;amount:number;state:string;version:number;reason:string;applicant_id:number;reviewer_id:number;applicant_name:string;reviewer_name:string;review_note?:string;reviewed_at?:string;confirmed_by_name?:string;payment_reference?:string;cancel_note?:string;number?:string;supplier_name?:string}
type Detail=Summary&{version:number;status:string;order_amount:number;net_amount:number;invoiced:number;paid:number;remaining:number;reconciled:boolean;reconciliation?:{note:string;updated_at:string;due_date?:string};lines:{sku:string;product_name:string;quantity:number;received_quantity:number;returned_quantity:number;unit_price:number;net_amount:number}[];invoices:{id:string;invoice_number:string;amount:number;invoice_date:string;available:number}[];payments:{id:string;reference:string;amount:number;payment_date:string;available:number}[];adjustments:{id:string;kind:AdjustmentKind;original_reference:string;reference:string;amount:number;adjustment_date:string;reason:string;actor_name:string}[];payment_requests?:PaymentRequest[];reserved_payment?:number}
type Metrics={total:number;net_amount:number;invoiced:number;paid:number;outstanding:number;overpaid:number;unreconciled:number;awaiting_invoice:number;awaiting_payment:number;exceptions:number;settled:number;overdue:number;unscheduled:number}
type Page={items:Summary[];total:number;page:number;size:number;metrics:Metrics;suppliers:{id:number;name:string}[]}
const props=defineProps<{canPay:boolean;initialOrder?:string;accountId?:number;isAdmin?:boolean}>()
const emit=defineEmits<{order:[id:string]}>()
const today=()=>new Intl.DateTimeFormat('en-CA',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit'}).format(new Date())
const q=ref(''),rows=ref<Summary[]>([]),detail=ref<Detail>(),busy=ref(false),error=ref(''),notice=ref(''),note=ref(''),reference=ref(''),amount=ref<number|null>(null),date=ref(today()),entryType=ref<'invoice'|'payment'>('invoice'),key=ref(crypto.randomUUID())
const dialog=ref<HTMLDialogElement|null>(null),activeOrder=ref(''),uncertain=ref(false)
const statusFilter=ref('ALL'),supplierId=ref<number|null>(null),from=ref(''),to=ref(''),page=ref(1),size=20,total=ref(0),metrics=ref<Metrics>(),suppliers=ref<{id:number;name:string}[]>([])
const pageCount=computed(()=>Math.max(1,Math.ceil(total.value/size)))
const dueDate=ref(''),editReconciliation=ref(false),adjustmentOpen=ref(false),adjustmentKey=ref(crypto.randomUUID())
const adjustment=ref<{kind:AdjustmentKind;sourceId:string;reference:string;amount:number|null;date:string;reason:string}>({kind:'INVOICE_CREDIT',sourceId:'',reference:'',amount:null,date:today(),reason:''})
const reviewers=ref<{id:number;display_name:string;role:string}[]>([]),paymentQueue=ref<PaymentRequest[]>([]),paymentKey=ref(crypto.randomUUID())
const paymentDraft=ref<{amount:number|null;reviewerId:number|null;reason:string}>({amount:null,reviewerId:null,reason:''})
const paymentAction=ref<{request:PaymentRequest;kind:'APPROVED'|'REJECTED'|'confirm'|'cancel';note:string;reference:string;date:string}>()
const paymentLabels:Record<string,string>={PENDING:'待审核',APPROVED:'待确认付款',REJECTED:'已驳回',CONFIRMED:'已确认付款',CANCELLED:'已取消'}
const maxPayment=computed(()=>Math.max(0,Math.round((detail.value?Math.min(detail.value.net_amount,detail.value.invoiced)-detail.value.paid-(detail.value.reserved_payment||0):0)*100)/100))
const dirty=computed(()=>!!note.value.trim()||!!reference.value.trim()||amount.value!==null||dueDate.value!==(detail.value?.due_date||'')||!!adjustment.value.reference.trim()||adjustment.value.amount!==null||!!adjustment.value.reason.trim()||paymentDraft.value.amount!==null||!!paymentDraft.value.reason.trim()||!!paymentAction.value?.note.trim()||!!paymentAction.value?.reference.trim())
const labels:Record<string,string>={NO_RECEIPT:'未收货',UNRECONCILED:'待对账',AWAITING_INVOICE:'待开票',UNPAID:'待付款',PARTIAL:'部分付款',PAYMENT_PENDING:'待付 / 部分付款',PAID:'当前净收货已结清',EXCEPTION:'财务差异',OPEN:'待收货',RECEIVED:'已收齐',RETURNED:'已退货',CLOSED:'已结束'}
const adjustmentLabels:Record<AdjustmentKind,string>={INVOICE_CREDIT:'发票红冲',REFUND:'退货退款',PAYMENT_REVERSAL:'付款冲销'}
const statuses=['NO_RECEIPT','UNRECONCILED','AWAITING_INVOICE','UNPAID','PARTIAL','PAYMENT_PENDING','PAID','EXCEPTION']
const deliveryLabels:Record<string,string>={OPEN:'待收货',PARTIAL:'部分收货',RECEIVED:'已收齐',RETURNED:'退货待补货',TERMINATED:'已终止',CANCELLED:'已取消',CLOSED:'已结束'}
const maxAmount=computed(()=>Math.max(0,Math.round((detail.value?detail.value.net_amount-detail.value.invoiced:0)*100)/100))
const adjustmentSources=computed(()=>adjustment.value.kind==='INVOICE_CREDIT'?(detail.value?.invoices||[]).filter(x=>x.available>0).map(x=>({id:x.id,label:x.invoice_number,available:x.available})):
 (detail.value?.payments||[]).filter(x=>x.available>0).map(x=>({id:x.id,label:x.reference,available:x.available})))
const adjustmentLimit=computed(()=>{const source=adjustmentSources.value.find(x=>x.id===adjustment.value.sourceId);let max=source?.available||0;if(adjustment.value.kind==='REFUND'&&detail.value)max=Math.min(max,Math.max(0,detail.value.paid-detail.value.net_amount));return Math.round(max*100)/100})
const money=(n:number)=>Number(n).toLocaleString('zh-CN',{style:'currency',currency:'CNY'})
const reportMode=ref<'statement'|'aging'|''>(''),statementMonth=ref(today().slice(0,7)),statementSupplier=ref<number|null>(null)
const statement=ref<{month:string;scope:string;items:Record<string,number|string>[]} | null>(null),aging=ref<{asOf:string;scope:string;buckets:Record<string,number>;orderCount:number}|null>(null)
const statementColumns=[['supplier_name','供应商'],['opening_payable','期初应付'],['purchase_amount','下单金额'],['receipt_amount','收货'],['return_amount','退货'],['invoice_amount','发票'],['credit_amount','红冲'],['payment_amount','付款'],['refund_amount','退款'],['reversal_amount','付款冲销'],['closing_payable','期末应付'],['undated_legacy','无日期历史净收货']]
function filterParams(){const params=new URLSearchParams({q:q.value,status:statusFilter.value});if(supplierId.value)params.set('supplierId',String(supplierId.value));if(from.value)params.set('from',from.value);if(to.value)params.set('to',to.value);return params}
function statementParams(){const params=new URLSearchParams({month:statementMonth.value});if(statementSupplier.value)params.set('supplierId',String(statementSupplier.value));return params}
async function loadStatement(){await run(async()=>{statement.value=await api('/finance/reports/supplier-statement?'+statementParams());reportMode.value='statement'})}
async function loadAging(){await run(async()=>{aging.value=await api('/finance/reports/aging?'+filterParams());reportMode.value='aging'})}
async function downloadReport(kind:'statement'|'settlement'){
 await run(async()=>{const name=kind==='statement'?'supplier-statement-'+statementMonth.value+'.xlsx':'finance-settlement.xlsx';const path=kind==='statement'?'supplier-statement.xlsx?'+statementParams():'settlement.xlsx?'+filterParams()
  const response=await fetch('/api/finance/reports/'+path,{credentials:'same-origin',signal:AbortSignal.timeout(30000)})
  if(!response.ok){let message='报表下载失败';try{message=(await response.json()).message||message}catch{}throw new Error(message)}
  if(!response.headers.get('Content-Type')?.includes('spreadsheetml'))throw new Error('未收到 Excel 报表，请重新登录后重试')
  const url=URL.createObjectURL(await response.blob());const link=document.createElement('a');link.href=url;link.download=name;document.body.appendChild(link);link.click();link.remove();setTimeout(()=>URL.revokeObjectURL(url),1000)
 })
}
async function run(fn:()=>Promise<void>){if(busy.value)return;busy.value=true;error.value='';notice.value='';try{await fn()}catch(e){error.value=(e as Error).message;if(e instanceof ApiError&&e.uncertain)uncertain.value=true}finally{busy.value=false}}
async function list(){const params=filterParams();params.set('page',String(page.value));params.set('size',String(size))
 const result=await api<Page>('/finance?'+params);rows.value=result.items;total.value=result.total;metrics.value=result.metrics;suppliers.value=result.suppliers
 if(props.canPay){const queue=await api<PaymentRequest[]>('/finance/payment-requests');paymentQueue.value=Array.isArray(queue)?queue:[]}
 if(page.value>pageCount.value){page.value=pageCount.value;await list()}}
function search(){page.value=1;if(reportMode.value==='aging'){reportMode.value='';aging.value=null}return run(list)}
function selectStatus(value:string){if(busy.value)return;statusFilter.value=value;void search()}
function resetFilters(){q.value='';statusFilter.value='ALL';supplierId.value=null;from.value='';to.value='';void search()}
function changePage(value:number){if(busy.value||value<1||value>pageCount.value)return;page.value=value;void run(list)}
function resetAdjustment(){adjustment.value={kind:'INVOICE_CREDIT',sourceId:'',reference:'',amount:null,date:today(),reason:''};adjustmentKey.value=crypto.randomUUID()}
function resetPayment(){paymentDraft.value={amount:null,reviewerId:null,reason:''};paymentAction.value=undefined;paymentKey.value=crypto.randomUUID()}
async function load(id:string){detail.value=await api<Detail>('/finance/'+encodeURIComponent(id));note.value='';reference.value='';amount.value=null;date.value=today();dueDate.value=detail.value.due_date||'';editReconciliation.value=false;adjustmentOpen.value=false;resetAdjustment();resetPayment();entryType.value='invoice';key.value=crypto.randomUUID();uncertain.value=false
 if(props.canPay){const options=await api<typeof reviewers.value>('/finance/payment-reviewers');reviewers.value=Array.isArray(options)?options:[]}}
async function openOrder(id:string){
 if(busy.value||activeOrder.value)return
 activeOrder.value=id;detail.value=undefined
 await nextTick()
 if(dialog.value&&!dialog.value.open)dialog.value.showModal()
 await run(()=>load(id))
}
function canLeave(){
 if(busy.value)return false
 if(uncertain.value)return window.confirm('上次登记结果尚未确认，请先刷新明细核对记录。确定要离开当前窗口吗？')
 return !dirty.value||window.confirm('当前表单尚未保存，确定放弃填写内容吗？')
}
function close(){
 if(!canLeave())return false
 dialog.value?.close();activeOrder.value='';detail.value=undefined;note.value='';reference.value='';amount.value=null;dueDate.value='';resetAdjustment();resetPayment();uncertain.value=false;error.value='';notice.value='';return true
}
function refreshDetail(){
 if(busy.value||!activeOrder.value)return
 if(dirty.value&&!uncertain.value&&!window.confirm('刷新将清空尚未保存的表单，确定继续吗？'))return
 void run(async()=>{await load(activeOrder.value);await list()})
}
function openOriginal(){const id=detail.value?.id;if(id&&close())emit('order',id)}
async function reconcile(){await run(async()=>{if(!detail.value||uncertain.value)return;detail.value=await post<Detail>('/finance/'+detail.value.id+'/reconcile',{version:detail.value.version,note:note.value,dueDate:dueDate.value||null},key.value);note.value='';dueDate.value=detail.value.due_date||'';editReconciliation.value=false;key.value=crypto.randomUUID();notice.value='对账已保存';await list()})}
async function entry(){await run(async()=>{if(!props.canPay||!detail.value||!amount.value||uncertain.value)return;detail.value=await post<Detail>('/finance/'+detail.value.id+'/invoice',{version:detail.value.version,reference:reference.value,amount:amount.value,date:date.value},key.value);reference.value='';amount.value=null;key.value=crypto.randomUUID();notice.value='发票已保存';await list()})}
async function requestPayment(){await run(async()=>{if(!props.canPay||!detail.value||uncertain.value||!paymentDraft.value.amount||paymentDraft.value.amount>maxPayment.value||!paymentDraft.value.reviewerId||!paymentDraft.value.reason.trim())return
 detail.value=await post<Detail>('/finance/'+detail.value.id+'/payment-requests',{orderVersion:detail.value.version,...paymentDraft.value},paymentKey.value);resetPayment();notice.value='付款申请已提交，等待指定审核人';await list()})}
function choosePayment(r:PaymentRequest,kind:'APPROVED'|'REJECTED'|'confirm'|'cancel'){if(busy.value||uncertain.value)return;if(paymentAction.value&&(paymentAction.value.note.trim()||paymentAction.value.reference.trim())&&!window.confirm('放弃当前付款操作内容？'))return;paymentAction.value={request:r,kind,note:'',reference:'',date:today()};paymentKey.value=crypto.randomUUID()}
async function executePayment(){await run(async()=>{const action=paymentAction.value;if(!props.canPay||!detail.value||!action||uncertain.value)return
 const confirming=action.kind==='confirm',reviewing=action.kind==='APPROVED'||action.kind==='REJECTED'
 const endpoint=reviewing?'review':action.kind;const payload=confirming?{version:action.request.version,reference:action.reference,date:action.date}:reviewing?{version:action.request.version,decision:action.kind,note:action.note}:{version:action.request.version,note:action.note}
 detail.value=await post<Detail>('/finance/'+detail.value.id+'/payment-requests/'+action.request.id+'/'+endpoint,payload,paymentKey.value);resetPayment();notice.value=confirming?'已确认付款并记录凭证':'付款申请状态已更新';await list()})}
async function adjust(){await run(async()=>{if(!props.canPay||!detail.value||uncertain.value||!adjustment.value.amount||adjustment.value.amount>adjustmentLimit.value)return
 detail.value=await post<Detail>('/finance/'+detail.value.id+'/adjustment',{version:detail.value.version,...adjustment.value},adjustmentKey.value);resetAdjustment();adjustmentOpen.value=false;notice.value='差异凭证已登记，原始记录已保留';await list()})}
onMounted(async()=>{await run(list);if(props.initialOrder)await openOrder(props.initialOrder)})
</script>
<template>
 <section class="panel finance-panel"><header><div><h2>采购财务结算</h2><p>采购订单 → 净收货对账 → 发票登记 → 付款申请 → 独立审核 → 确认已付款。仅登记业务凭证，不发起真实资金转账。</p></div><button class="btn" :disabled="busy" @click="run(list)">刷新订单</button></header>
  <div v-if="canPay&&paymentQueue.length" class="finance-payment-queue"><div class="finance-detail-head"><h3>付款待办 · {{paymentQueue.length}} 项</h3><small>最多显示100项；完整记录见订单详情</small></div>
   <div v-for="task in paymentQueue" :key="task.id" class="payment-queue-row"><span><b>{{task.number}} · {{money(task.amount)}}</b><small>{{task.supplier_name}} · {{task.reviewer_id===accountId&&task.state==='PENDING'?'待你审核':paymentLabels[task.state]}} · 申请人 {{task.applicant_name}}</small></span><button class="btn compact" :disabled="busy" @click="openOrder(task.order_id)">处理 / 查看</button></div>
  </div>
  <div v-if="metrics" class="finance-dashboard">
   <div class="finance-dashboard-money"><small>净应付总额</small><strong>{{money(metrics.net_amount)}}</strong><span>共 {{metrics.total}} 笔订单</span></div>
   <div class="finance-dashboard-money"><small>净已付款</small><strong>{{money(metrics.paid)}}</strong><span>扣除退款及冲销</span></div>
   <div class="finance-dashboard-money"><small>待付金额</small><strong>{{money(metrics.outstanding)}}</strong><span>多付 {{money(metrics.overpaid)}}</span></div>
   <div class="finance-dashboard-money"><small>净开票</small><strong>{{money(metrics.invoiced)}}</strong><span>扣除发票红冲</span></div>
   <button class="finance-dashboard-stat" @click="selectStatus('UNRECONCILED')" :disabled="busy"><small>待对账</small><strong>{{metrics.unreconciled}} 笔</strong></button>
   <button class="finance-dashboard-stat" @click="selectStatus('AWAITING_INVOICE')" :disabled="busy"><small>待开票</small><strong>{{metrics.awaiting_invoice}} 笔</strong></button>
   <button class="finance-dashboard-stat" @click="selectStatus('PAYMENT_PENDING')" :disabled="busy"><small>待付 / 部分付款</small><strong>{{metrics.awaiting_payment}} 笔</strong></button>
   <button class="finance-dashboard-stat attention" @click="selectStatus('EXCEPTION')" :disabled="busy"><small>财务异常</small><strong>{{metrics.exceptions}} 笔</strong></button>
   <div class="finance-dashboard-money"><small>已知账期逾期</small><strong>{{metrics.overdue}} 笔</strong><span>未设置账期 {{metrics.unscheduled}} 笔</span></div>
  </div>
  <p class="small-copy muted">统计为当前筛选范围内的全量订单，而非当前页；时间按采购订单创建日筛选，金额为截至当前的账面净额。</p>
  <form class="finance-search" @submit.prevent="search">
   <label>关键词<input v-model="q" placeholder="订单编号 / 供应商" maxlength="100"/></label>
   <label>供应商<select v-model.number="supplierId"><option :value="null">全部供应商</option><option v-for="s in suppliers" :key="s.id" :value="s.id">{{s.name}}</option></select></label>
   <label>结算状态<select v-model="statusFilter"><option value="ALL">全部状态</option><option v-for="s in statuses" :key="s" :value="s">{{labels[s]}}</option></select></label>
   <label>订单开始日期<input v-model="from" type="date" :max="to||undefined"/></label><label>订单结束日期<input v-model="to" type="date" :min="from||undefined"/></label>
   <div class="finance-filter-actions"><button class="btn primary" :disabled="busy">查询</button><button type="button" class="btn" :disabled="busy" @click="resetFilters">重置</button></div>
  </form>
  <div class="finance-report-actions"><button class="btn" :disabled="busy" @click="downloadReport('settlement')">导出财务报表（Excel）</button><button class="btn" :disabled="busy" @click="loadAging">应付账龄分析</button><button class="btn" :disabled="busy" @click="reportMode=reportMode==='statement'?'':'statement'">供应商月度对账单</button><button v-if="reportMode" class="btn compact" @click="reportMode=''">收起报表</button></div>
  <section v-if="reportMode==='aging'&&aging" class="finance-report-panel"><h3>应付账龄 · {{aging.asOf}}</h3><p>{{aging.scope}}（共 {{aging.orderCount}} 笔）</p><div class="finance-dashboard"><div v-for="(value,name) in aging.buckets" :key="name"><small>{{name}}</small><strong>{{money(value)}}</strong></div></div></section>
  <section v-if="reportMode==='statement'" class="finance-report-panel"><h3>供应商月度对账单</h3><form class="finance-search" @submit.prevent="loadStatement"><label>账单月份<input v-model="statementMonth" type="month" required/></label><label>供应商<select v-model.number="statementSupplier"><option :value="null">全部供应商</option><option v-for="s in suppliers" :key="s.id" :value="s.id">{{s.name}}</option></select></label><div class="finance-filter-actions"><button class="btn primary" :disabled="busy||!statementMonth">生成对账单</button><button class="btn" type="button" :disabled="busy||!statementMonth" @click="downloadReport('statement')">导出对账单（Excel）</button></div></form>
   <template v-if="statement"><p><b>{{statement.month}}</b> · {{statement.scope}}</p><div class="table-scroll"><table><thead><tr><th v-for="column in statementColumns" :key="column[0]">{{column[1]}}</th></tr></thead><tbody><tr v-for="row in statement.items" :key="row.supplier_id"><td v-for="column in statementColumns" :key="column[0]">{{column[0]==='supplier_name'?row[column[0]]:money(Number(row[column[0]]||0))}}</td></tr><tr v-if="!statement.items.length"><td :colspan="statementColumns.length" class="empty">暂无对账数据</td></tr></tbody></table></div></template>
  </section>
  <div v-if="error&&!activeOrder" class="form-error" role="alert">{{error}}</div><p v-if="notice&&!activeOrder" class="inline-success" role="status">{{notice}}</p>
  <div class="table-scroll"><table><thead><tr><th>采购订单</th><th>供应商</th><th>收货状态</th><th>净应付</th><th>净已付</th><th>待付 / 多付</th><th>付款期限</th><th>结算状态</th><th>操作</th></tr></thead><tbody><tr v-for="row in rows" :key="row.id"><td>{{row.number}}</td><td>{{row.supplier_name}}</td><td>{{deliveryLabels[row.fulfillment_status]||row.fulfillment_status}}</td><td>{{money(row.net_amount||0)}}</td><td>{{money(row.paid||0)}}</td><td>{{money(row.remaining||0)}}</td><td>{{row.due_date||'未设置'}}<small v-if="row.due_date&&row.due_date<today()&&(row.remaining||0)>0" class="finance-overdue">已逾期</small></td><td><span class="status" :class="row.status">{{labels[row.status||'']||'待核对'}}</span></td><td><button class="btn compact" :disabled="busy" @click="openOrder(row.id)">查看对账与结算</button></td></tr><tr v-if="!rows.length"><td colspan="9" class="empty">{{busy?'正在查询…':'暂无匹配订单'}}</td></tr></tbody></table></div>
  <div class="table-footer"><span>共 {{total}} 笔 · 每页 {{size}} 笔</span><div><button class="btn compact" :disabled="busy||page===1" @click="changePage(page-1)">上一页</button><span>{{page}} / {{pageCount}}</span><button class="btn compact" :disabled="busy||page>=pageCount" @click="changePage(page+1)">下一页</button></div></div>
  <Teleport to="body"><dialog v-if="activeOrder" ref="dialog" class="finance-dialog" aria-labelledby="finance-dialog-title" @cancel.prevent="close" @click.self="close">
   <header class="finance-dialog-header"><div><small>采购财务 · 订单结算</small><h2 id="finance-dialog-title">查看对账与结算</h2><p v-if="detail">{{detail.number}} · {{detail.supplier_name}}</p></div><button class="icon-button" aria-label="关闭结算明细" :disabled="busy" @click="close"><X :size="22"/></button></header>
   <div class="finance-dialog-body" :aria-busy="busy">
    <p v-if="busy&&!detail" class="form-hint" role="status">正在加载订单结算明细…</p>
    <div v-if="error" class="form-error" role="alert">{{error}}</div><p v-if="uncertain" class="form-hint">登记结果待确认。请先刷新明细，核对记录后再继续，避免重复登记。</p><p v-if="notice" class="inline-success" role="status">{{notice}}</p>
    <template v-if="detail"><div class="finance-detail-head"><div><h3>结算概览</h3><span class="status" :class="detail.status">{{labels[detail.status]||detail.status}}</span></div><button class="btn compact" :disabled="busy" @click="openOriginal">查看原采购订单</button></div>
   <div class="finance-metrics"><div v-for="m in [{label:'订单金额',v:detail.order_amount},{label:'净收货应付',v:detail.net_amount},{label:'已开票',v:detail.invoiced},{label:'已付款',v:detail.paid},{label:'待付 / 差异',v:detail.remaining}]" :key="m.label"><small>{{m.label}}</small><strong>{{money(m.v)}}</strong></div></div>
   <p v-if="detail.status==='EXCEPTION'" class="form-error">发票、付款与净收货金额存在差异；暂停新增发票及付款。请核对原始凭证后登记红冲、退款或付款冲销，再重新对账。</p>
   <p v-else-if="!detail.reconciled" class="form-hint">先核对实际收货及退货。订单状态、收货数量或财务调整变化后必须重新对账。</p>
   <div class="table-scroll"><table><thead><tr><th>商品</th><th>订单数量</th><th>累计收货</th><th>退货</th><th>订单单价</th><th>净收货金额</th></tr></thead><tbody><tr v-for="line in detail.lines" :key="line.sku"><td>{{line.product_name}}<small>{{line.sku}}</small></td><td>{{line.quantity}}</td><td>{{line.received_quantity}}</td><td>{{line.returned_quantity}}</td><td>{{money(line.unit_price)}}</td><td>{{money(line.net_amount)}}</td></tr></tbody></table></div>
   <form v-if="(!detail.reconciled||editReconciliation)&&detail.status!=='NO_RECEIPT'&&detail.status!=='EXCEPTION'" class="finance-form" @submit.prevent="reconcile"><label>对账说明<textarea v-model="note" :disabled="busy||uncertain" maxlength="300" required rows="2" placeholder="核对收货与订单明细，记录确认依据"/></label><label>付款期限（选填）<input type="date" v-model="dueDate" :disabled="busy||uncertain"/></label><button class="btn primary" :disabled="busy||uncertain||!note.trim()">确认对账</button></form><div v-else-if="detail.reconciliation" class="form-hint">最近对账：{{detail.reconciliation.note}} · 付款期限：{{detail.due_date||'未设置'}} <button v-if="detail.reconciled&&detail.status!=='EXCEPTION'" class="btn compact" :disabled="busy||uncertain" @click="editReconciliation=true">更新账期 / 对账</button></div>
   <h3>发票记录</h3><div class="table-scroll"><table><thead><tr><th>发票号</th><th>日期</th><th>原金额</th><th>剩余有效金额</th></tr></thead><tbody><tr v-for="invoice in detail.invoices" :key="invoice.id"><td>{{invoice.invoice_number}}</td><td>{{invoice.invoice_date}}</td><td>{{money(invoice.amount)}}</td><td>{{money(invoice.available)}}</td></tr><tr v-if="!detail.invoices.length"><td colspan="4" class="empty">暂无发票记录</td></tr></tbody></table></div>
   <h3>付款记录</h3><div class="table-scroll"><table><thead><tr><th>付款凭证号</th><th>日期</th><th>原金额</th><th>剩余有效金额</th></tr></thead><tbody><tr v-for="payment in detail.payments" :key="payment.id"><td>{{payment.reference}}</td><td>{{payment.payment_date}}</td><td>{{money(payment.amount)}}</td><td>{{money(payment.available)}}</td></tr><tr v-if="!detail.payments.length"><td colspan="4" class="empty">暂无付款记录</td></tr></tbody></table></div>
   <form v-if="canPay&&detail.reconciled&&detail.status!=='EXCEPTION'&&detail.net_amount>0" class="finance-form" @submit.prevent="entry"><label>发票号<input v-model="reference" :disabled="busy||uncertain" maxlength="80" required/></label><label>发票日期<input v-model="date" :disabled="busy||uncertain" type="date" required/></label><label>金额（可登记 {{money(maxAmount)}}）<input v-model.number="amount" :disabled="busy||uncertain" type="number" min=".01" :max="maxAmount" step=".01" required/></label><button class="btn primary" :disabled="busy||uncertain||maxAmount<=0||!reference.trim()||!amount||amount>maxAmount">登记发票</button></form><p v-if="!canPay" class="small-copy muted">采购专员负责核对订单和收货；发票、付款审批及差异调整由财务人员或管理员处理。</p>
   <h3>付款申请与审批记录</h3>
   <p class="form-hint">可申请付款 {{money(maxPayment)}} · 待审核及待确认预占 {{money(detail.reserved_payment||0)}}。确认付款前必须由独立审核人通过。</p>
   <form v-if="canPay&&detail.reconciled&&detail.status!=='EXCEPTION'&&maxPayment>0" class="finance-form" @submit.prevent="requestPayment"><label>申请金额<input type="number" v-model.number="paymentDraft.amount" min=".01" :max="maxPayment" step=".01" required :disabled="busy||uncertain"/></label><label>指定审核人<select v-model.number="paymentDraft.reviewerId" required :disabled="busy||uncertain"><option :value="null" disabled>选择独立审核人</option><option v-for="r in reviewers" :key="r.id" :value="r.id">{{r.display_name}} · {{r.role==='ADMIN'?'管理员':'财务'}}</option></select></label><label>付款用途<input v-model="paymentDraft.reason" maxlength="300" required :disabled="busy||uncertain"/></label><button class="btn primary" :disabled="busy||uncertain||!paymentDraft.amount||paymentDraft.amount>maxPayment||!paymentDraft.reviewerId||!paymentDraft.reason.trim()">提交付款申请</button><p v-if="!reviewers.length" class="form-hint">暂无其他财务或管理员可审核，请先由管理员新增独立审核账号。</p></form>
   <div class="table-scroll"><table><thead><tr><th>金额 / 用途</th><th>申请人 / 审核人</th><th>状态 / 审核意见</th><th>付款凭证</th><th>操作</th></tr></thead><tbody><tr v-for="r in detail.payment_requests||[]" :key="r.id"><td>{{money(r.amount)}}<small>{{r.reason}}</small></td><td>{{r.applicant_name}}<small>审核：{{r.reviewer_name}}</small></td><td><span class="status">{{paymentLabels[r.state]}}</span><small v-if="r.review_note">{{r.review_note}}</small><small v-if="r.cancel_note">取消：{{r.cancel_note}}</small><small v-if="r.reviewed_at">{{r.reviewed_at.replace('T',' ').slice(0,16)}}</small></td><td>{{r.payment_reference||'—'}}<small v-if="r.confirmed_by_name">确认：{{r.confirmed_by_name}}</small></td><td><div class="toolbar-filters" v-if="canPay"><button v-if="r.state==='PENDING'&&r.reviewer_id===accountId&&r.applicant_id!==accountId" class="btn compact" :disabled="busy||uncertain" @click="choosePayment(r,'APPROVED')">审核通过</button><button v-if="r.state==='PENDING'&&r.reviewer_id===accountId&&r.applicant_id!==accountId" class="btn compact" :disabled="busy||uncertain" @click="choosePayment(r,'REJECTED')">驳回</button><button v-if="r.state==='APPROVED'&&(isAdmin||r.applicant_id===accountId)" class="btn compact primary" :disabled="busy||uncertain" @click="choosePayment(r,'confirm')">确认已付款</button><button v-if="['PENDING','APPROVED'].includes(r.state)&&(isAdmin||r.applicant_id===accountId)" class="btn compact" :disabled="busy||uncertain" @click="choosePayment(r,'cancel')">取消申请</button></div></td></tr><tr v-if="!detail.payment_requests?.length"><td colspan="5" class="empty">暂无付款审批记录，历史付款凭证仍保留。</td></tr></tbody></table></div>
   <form v-if="paymentAction" class="finance-form payment-action" @submit.prevent="executePayment"><h4>{{paymentAction.kind==='confirm'?'确认已付款':paymentAction.kind==='cancel'?'取消付款申请':paymentAction.kind==='APPROVED'?'审核通过':'驳回付款申请'}} · {{money(paymentAction.request.amount)}}</h4>
    <template v-if="paymentAction.kind==='confirm'"><label>真实付款凭证号<input v-model="paymentAction.reference" maxlength="80" required :disabled="busy||uncertain"/></label><label>付款日期<input v-model="paymentAction.date" type="date" required :disabled="busy||uncertain"/></label><p class="form-hint">请先核实实际付款已完成。确认后生成付款台账记录，不会执行实际转账。</p></template><label v-else>说明 / 审核意见<input v-model="paymentAction.note" maxlength="300" required :disabled="busy||uncertain"/></label>
    <button class="btn primary" :disabled="busy||uncertain||(paymentAction.kind==='confirm'?!paymentAction.reference.trim():!paymentAction.note.trim())">确认操作</button><button type="button" class="btn" :disabled="busy||uncertain" @click="paymentAction=undefined">返回</button>
   </form>
   <div class="finance-detail-head"><h3>财务差异处理记录</h3><button v-if="canPay&&(detail.invoices.some(x=>x.available>0)||detail.payments.some(x=>x.available>0))" class="btn compact" :disabled="busy||uncertain" @click="adjustmentOpen=true">登记调整</button></div>
   <form v-if="canPay&&adjustmentOpen" class="finance-form adjustment-form" @submit.prevent="adjust">
    <label>调整类型<select v-model="adjustment.kind" :disabled="busy||uncertain" @change="adjustment.sourceId='';adjustment.amount=null"><option value="INVOICE_CREDIT">发票红冲</option><option value="REFUND">退货退款</option><option value="PAYMENT_REVERSAL">付款冲销</option></select></label>
    <label>原始凭证<select v-model="adjustment.sourceId" :disabled="busy||uncertain" required><option value="" disabled>请选择原凭证</option><option v-for="source in adjustmentSources" :key="source.id" :value="source.id">{{source.label}} · {{money(source.available)}}</option></select></label>
    <label>新调整凭证号<input v-model="adjustment.reference" :disabled="busy||uncertain" maxlength="80" required/></label><label>调整日期<input type="date" v-model="adjustment.date" :disabled="busy||uncertain" required/></label>
    <label>金额（最多 {{money(adjustmentLimit)}}）<input type="number" min=".01" step=".01" :max="adjustmentLimit" v-model.number="adjustment.amount" :disabled="busy||uncertain" required/></label>
    <label>调整原因<input v-model="adjustment.reason" :disabled="busy||uncertain" maxlength="300" required/></label>
    <p class="form-hint">原始发票和付款记录不会修改或删除；退货退款限实际多付金额，错误付款使用付款冲销。仅记录已人工核实的凭证。</p><button class="btn primary" :disabled="busy||uncertain||!adjustment.sourceId||!adjustment.amount||adjustment.amount>adjustmentLimit||!adjustment.reference.trim()||!adjustment.reason.trim()">确认登记{{adjustmentLabels[adjustment.kind]}}</button>
   </form>
   <div class="table-scroll"><table><thead><tr><th>类型</th><th>原凭证 / 调整凭证</th><th>调整金额</th><th>日期 / 经办人</th><th>原因</th></tr></thead><tbody><tr v-for="a in detail.adjustments||[]" :key="a.id"><td>{{adjustmentLabels[a.kind]}}</td><td>{{a.original_reference}}<small>{{a.reference}}</small></td><td>{{money(a.amount)}}</td><td>{{a.adjustment_date}}<small>{{a.actor_name}}</small></td><td>{{a.reason}}</td></tr><tr v-if="!detail.adjustments?.length"><td colspan="5" class="empty">暂无差异调整记录</td></tr></tbody></table></div>
    </template>
   </div>
   <footer class="finance-dialog-footer"><button class="btn" :disabled="busy" @click="refreshDetail"><RefreshCw :size="16"/>刷新明细</button><button class="btn primary" :disabled="busy" @click="close">关闭详情</button></footer>
  </dialog></Teleport>
 </section>
</template>
<style scoped>
.finance-panel{display:grid;gap:15px;padding:20px}.finance-panel header,.finance-detail-head{display:flex;align-items:flex-start;justify-content:space-between;gap:10px;flex-wrap:wrap}.finance-panel h2,.finance-panel h3{margin:0 0 8px;color:#213e62}.finance-panel p{color:#60758f;margin:4px 0;line-height:1.65}.finance-search{display:flex;gap:9px}.finance-search input{min-width:0;max-width:380px;flex:1}.finance-detail-head{border-top:1px solid #e4ebf5;padding-top:15px}.finance-detail-head>div:last-child{display:flex;gap:7px}.finance-metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(125px,1fr));gap:10px}.finance-metrics>div{background:#eef4ff;border-radius:10px;padding:13px}.finance-metrics small,.finance-metrics strong{display:block}.finance-metrics strong{font-size:18px;color:#315bb6;margin-top:7px}.finance-form{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));align-items:end;gap:12px;border:1px solid #d9e6f8;border-radius:10px;padding:15px;background:#f7faff}.finance-form label{display:grid;gap:6px;color:#405b7b;font-size:14px}@media(max-width:600px){.finance-panel{padding:13px}}
</style>
<style scoped>
.finance-payment-queue,.finance-report-panel{display:grid;gap:10px;border:1px solid #dce7f7;border-radius:12px;padding:14px;background:#f8faff}.payment-queue-row{display:flex;justify-content:space-between;align-items:center;gap:10px;border-top:1px solid #e1e8f3;padding:10px 0}.payment-queue-row>span{display:grid;gap:5px;min-width:0}.payment-queue-row b{color:#28496e}.payment-queue-row small,.finance-payment-queue small{color:#60758f}.finance-report-actions{display:flex;gap:8px;flex-wrap:wrap;align-items:center}.finance-report-panel .table-scroll table{min-width:1350px}.finance-form .form-hint,.payment-action h4{grid-column:1/-1}.payment-action h4{margin:0;color:#25466e}.finance-report-panel h3{margin:0}.finance-report-panel p{line-height:1.65}
</style>
<style scoped>
.finance-dashboard{display:grid;grid-template-columns:repeat(auto-fit,minmax(145px,1fr));gap:10px}.finance-dashboard>div,.finance-dashboard>button{display:grid;gap:7px;text-align:left;min-width:0;padding:13px;border:1px solid #dce7f7;border-radius:10px;background:#f4f7ff;color:#315baf}.finance-dashboard small{font-size:12px;color:#60758f}.finance-dashboard strong{font-size:21px;color:#2b54a4;overflow-wrap:anywhere}.finance-dashboard span{font-size:12px;color:#60758f}.finance-dashboard-stat{cursor:pointer}.finance-dashboard-stat:hover{background:#e7efff;border-color:#9db5f0}.finance-dashboard-stat.attention{background:#fff4f1;border-color:#f2d4cd}.finance-dashboard-stat.attention strong,.finance-overdue{color:#ad493b}.finance-search{display:grid;grid-template-columns:repeat(auto-fit,minmax(155px,1fr));align-items:end;gap:10px;border:1px solid #e0e8f3;padding:13px;border-radius:10px;background:#fafbfd}.finance-search label{display:grid;gap:6px;color:#405b7b;font-size:13px;min-width:0}.finance-search input,.finance-search select{width:100%;min-width:0;max-width:none}.finance-filter-actions{display:flex;gap:7px;flex-wrap:wrap}.finance-panel .status.EXCEPTION{background:#fff0ee;color:#a13b35}.finance-panel .status.PAID{background:#e5f2eb;color:#247754}.finance-panel .status.AWAITING_INVOICE{background:#fff4e0;color:#a06a15}.adjustment-form .form-hint{grid-column:1/-1}.finance-panel .table-scroll table{min-width:960px}
</style>
<style scoped>
.finance-dialog{position:fixed;inset:0;margin:auto;padding:0;border:1px solid #dbe5f0;border-radius:16px;background:white;width:min(1000px,calc(100vw - 40px));max-height:min(90dvh,920px);max-width:none;overflow:hidden;color:#263e5d;box-shadow:0 24px 80px #14263d40}
.finance-dialog[open]{display:flex;flex-direction:column}
.finance-dialog::backdrop{background:#14263d80;backdrop-filter:blur(2px)}
.finance-dialog-header,.finance-dialog-footer{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:17px 24px;background:#fff;flex:none}
.finance-dialog-header{border-bottom:1px solid #e1e8f2}.finance-dialog-header small{font-size:12px;color:#60758f;font-weight:600}.finance-dialog-header h2{margin:5px 0;font-size:22px;color:#183858}.finance-dialog-header p{margin:4px 0 0;font-size:14px;color:#60758f}
.finance-dialog-body{display:grid;gap:16px;padding:18px 24px;overflow-y:auto;overscroll-behavior:contain;min-height:0}.finance-dialog-body h3{font-size:17px;margin:0;color:#213e62}.finance-dialog-body p{margin:0;line-height:1.6}.finance-dialog-body .finance-detail-head{padding-top:0;border-top:0;align-items:center}.finance-detail-head h3{margin-bottom:5px}
.finance-dialog-footer{border-top:1px solid #e1e8f2;justify-content:flex-end}.finance-dialog-body .table-scroll{min-width:0;overflow-x:auto}.finance-dialog-body .table-scroll table{min-width:520px}.finance-dialog-body .finance-metrics{grid-template-columns:repeat(5,minmax(0,1fr))}
.finance-dialog-body .finance-metrics strong{font-size:clamp(14px,1.7vw,20px);overflow-wrap:anywhere}.finance-dialog-body .status.EXCEPTION{background:#fff0ee;color:#a13b35}.finance-dialog-body .status.PAID{background:#e5f2eb;color:#207653}
@media(max-width:700px){.finance-dialog{inset:auto 0 0;margin:0;width:100%;max-height:calc(100dvh - 12px);border-radius:16px 16px 0 0}.finance-dialog-header,.finance-dialog-footer{padding:12px 16px}.finance-dialog-header h2{font-size:19px}.finance-dialog-body{padding:14px 16px;gap:13px}.finance-dialog-body .finance-metrics{grid-template-columns:repeat(2,minmax(0,1fr))}.finance-dialog-footer .btn{flex:1;justify-content:center;min-height:42px}}
</style>

<script setup lang="ts">
import { computed,nextTick,onMounted,onUnmounted,ref,watch } from 'vue'
import { Box, AlertTriangle, ClipboardList, ShoppingCart, Building2, ChartLine, ChartNoAxesCombined, FileChartColumn, BookOpen, CircleHelp, ListTodo, Calculator, SlidersHorizontal, X, ChevronRight } from 'lucide-vue-next'
import { api,post,put,requestTypeLabel,type Product,type RequestType,type RequestItemInput,type QuoteComparison as QuoteResult } from '../api'
import QuoteComparison from './QuoteComparison.vue'

type Tool='inspect'|'catalog'|'shortages'|'tasks'|'guide'|'plan'|'forecast'|'report'|'knowledge'|'requests'|'orders'|'suppliers'|'quotes'|'finance'
type TaskKind='approval'|'purchase'|'receipt'
type Candidate={id:number;name:string;sku:string}
type CatalogItem=Candidate&{category:string;stock:number;min_stock:number;unit:string;price:number;enabled:boolean}
type Shortage=Candidate&{stock:number;min_stock:number;unit:string}
type Task={id:string;number:string;label:string;request_type?:RequestType}
type PlanRow={productId:number;name:string;sku:string;unit:string;stock:number;minimum:number;inbound:number;pending:number;approved:number;need:number;price:number;quantity:number;cost:number;unfilled:number;leadDays:number;leadDemand:number;historyEvents:number}
type Plan={tool:'plan';message?:string;budget?:number;spent?:number;remaining?:number;rows?:PlanRow[];scope?:string;days?:number;cap?:number;totalNeedCost?:number;warnings?:string[];filters?:{product:string;category:string;supplier:string}}
type Insight={title:string;summary?:string;message?:string;columns?:string[];rows?:Record<string,string|number>[]}
type BusinessFilter={tool:'requests'|'orders'|'suppliers';query:string;status:string;days:number}
type RecordRow={number:string;state:string;amount:number;created_at:string;counterpart:string;product_name:string|null;line_count:number}
type SupplierRow={name:string;lead_time_days:number|null;product_count:number;order_count:number;received_count:number;amount:number}
type Trace={tool:Tool;query:string;source:string;status:string;count:number|string;elapsedMs:number}
type Result=
 | {tool:'inspect';product?:Product;facts?:{stock:number;gap:number;inbound:number;pending:number;approved:number;suggested:number;unit:string};candidates?:CatalogItem[];message?:string;total?:number;query?:string;source?:string}
 | {tool:'catalog';products:CatalogItem[];total:number;query:string;source:string}
 | {tool:'shortages';products:Shortage[]}
 | {tool:'tasks';tasks:Partial<Record<TaskKind,Task[]>>}
 | {tool:'guide';title:string;steps:string[]}
 | ({tool:'forecast'}&Insight)
 | ({tool:'report'}&Insight)
 | {tool:'finance';title:string;summary?:string;message?:string;scope?:string;source?:string;metrics?:Record<string,number>;rows?:{supplier_id:number;supplier_name:string;outstanding:number;overdue:number;exceptions:number}[];exceptionOrders?:{id:string;number:string;supplier_name:string;net_amount:number;invoiced:number;paid:number;remaining:number}[];recommendations?:string[]}
 | {tool:'knowledge';status:string;answer:string;sources:{id:string;title:string;source:string;text:string}[]}
 | {tool:'requests'|'orders';title:string;message?:string;total?:number;amount?:number;rows?:RecordRow[];productTotals?:{sku:string;product_name:string;quantity:number;unit:string;amount:number}[];source?:string;scope?:string;filter?:BusinessFilter}
 | {tool:'suppliers';title:string;message?:string;rows?:SupplierRow[];source?:string;scope?:string;summary?:string;filter?:BusinessFilter}
 | ({tool:'quotes';title:string;message?:string;candidates?:CatalogItem[]}&Partial<QuoteResult>)
 | Plan
type Mode='fast'|'deep'
type Answer={status:string;results:Result[];modelStatus?:string;trace?:Trace[];elapsedMs?:number;modelElapsedMs?:number;mode?:Mode;verification?:{status:string;checks:{ref:string;tool:Tool;status:string;message:string}[]};analysis?:{text:string;status:string;references:string[];verifiedClaims?:{ref:string;field:string;label:string;value:string}[]}}
const props=defineProps<{canDraft:boolean;scope?:string;publicDemo?:boolean;canProcurementTask?:boolean;canFinance?:boolean}>()
const emit=defineEmits<{draft:[product:Product,reason:string];purchase:[productId:number];plan:[lines:RequestItemInput[],budget:number,days:number];task:[kind:TaskKind,id:string];busy:[value:boolean];procurementTask:[seed?:{budget:number;days:number;product:string}]}>()
const text=ref('')
const composerInput=ref<HTMLTextAreaElement|null>(null)
watch(text,async()=>{await nextTick();const el=composerInput.value;if(!el?.style)return;el.style.height='auto';el.style.height=Math.min(108,Math.max(34,el.scrollHeight))+'px'})
const mode=ref<Mode>('fast')
const turns=ref<{question:string;mode?:Mode;answer?:Answer;error?:string}[]>([])
const selected=ref<Candidate|null>(null)
const previousQuestion=ref('')
const context=ref<BusinessFilter>()
const busy=ref(false)
const latest=ref<HTMLElement|null>(null)
const chatScroll=ref<HTMLElement|null>(null)
const toolsOpen=ref(false)
const toolPanelMode=ref<'shortcuts'|'plan'>('shortcuts')
const toolTrigger=ref<HTMLButtonElement|null>(null)
const toolPanel=ref<HTMLElement|null>(null)
const toolGroups=[
 {title:'数据查询',items:[
  {tool:'catalog',name:'商品目录',description:'检索在库商品及分类',question:'查看商品目录',icon:Box},
  {tool:'shortages',name:'库存预警',description:'发现低于安全库存的商品',question:'查看低库存商品',icon:AlertTriangle},
  {tool:'requests',name:'采购记录',description:'查询近30天采购申请',question:'查看近30天采购申请',icon:ClipboardList},
  {tool:'orders',name:'采购订单',description:'查看近期下单与收货',question:'查看近30天采购订单',icon:ShoppingCart},
  {tool:'tasks',name:'我的待办',description:'查看需要处理的业务',question:'查看我的待办',icon:ListTodo}
 ]},
 {title:'智能分析',items:[
  {tool:'suppliers',name:'供应商对比',description:'比较供应商交期与订单',question:'对比供应商',icon:Building2},
  {tool:'quotes',name:'商品报价与价格趋势',description:'对比报价与历史价格',question:'比较供应商报价',icon:ChartLine},
  {tool:'forecast',name:'需求预测',description:'分析未来7天及30天需求',question:'查看未来7天和30天需求预测',icon:ChartNoAxesCombined},
  {tool:'report',name:'经营周报',description:'汇总最近7天采购情况',question:'生成近7天采购经营周报',icon:FileChartColumn},
  ...(props.canFinance?[{tool:'finance' as const,name:'财务结算分析',description:'应付、开票、付款、逾期和异常',question:'帮我生成本月采购财务结算报告',icon:Calculator}]:[])
 ]},
 {title:'知识与帮助',items:[
  {tool:'knowledge',name:'采购知识库',description:'查找采购制度与审批依据',question:'采购制度如何规定审批？',icon:BookOpen},
  {tool:'guide',name:'轻舟使用指南',description:'了解系统功能与操作流程',question:'轻舟是做什么的？',icon:CircleHelp}
 ]}
] satisfies {title:string;items:{tool:Tool;name:string;description:string;question:string;icon:unknown}[]}[]
function closeTools(restoreFocus=false){toolsOpen.value=false;if(restoreFocus)void nextTick(()=>toolTrigger.value?.focus())}
function toggleTools(){if(toolsOpen.value){closeTools(true);return}toolPanelMode.value='shortcuts';toolsOpen.value=true;void nextTick(()=>toolPanel.value?.focus())}
function runShortcut(item:{tool:Tool;question:string}){
 void ask(item.tool==='quotes'&&selected.value?'比较当前商品供应商报价':item.question,item.tool)
}
const planBudget=ref<number|string>(5000)
const planOptions=ref({days:7,product:'',category:'',supplier:''})
const budgetCap=ref(100000000)
type Snapshot={turns:typeof turns.value;selected:Candidate|null;previousQuestion:string;context?:BusinessFilter}
type HistoryItem={id:string;title:string;updated_at:string}
const history=ref<HistoryItem[]>([]),conversationId=ref<string>(crypto.randomUUID()),historyBusy=ref(false),historyError=ref(''),historyOpen=ref(false)
const saved=ref(false), restored=ref(false)
const pendingSaves=ref(0)
let saveQueue:Promise<void>=Promise.resolve()
let disposed=false
onUnmounted(()=>{disposed=true})
const storageKey=computed(()=> 'qingzhou-agent-demo:'+props.scope)
type DemoRecord=HistoryItem&{snapshot:Snapshot}
function demoRecords():DemoRecord[]{try{return JSON.parse(sessionStorage.getItem(storageKey.value)||'[]')}catch{return []}}
function snapshot():Snapshot{return {turns:turns.value,selected:selected.value,previousQuestion:previousQuestion.value,context:context.value}}
function restore(data:Snapshot){turns.value=data.turns||[];selected.value=data.selected||null;previousQuestion.value=data.previousQuestion||'';context.value=data.context;restored.value=true;saved.value=true;toolsOpen.value=false;void scrollToLatest()}
async function listHistory(){
 if(!props.scope)return
 history.value=props.publicDemo?demoRecords().map(({snapshot:_,...item})=>item):await api<HistoryItem[]>('/agent/conversations')
}
async function saveHistory(){
 if(disposed||!props.scope||!turns.value.length)return
 const id=conversationId.value,data=JSON.parse(JSON.stringify(snapshot())) as Snapshot
 pendingSaves.value++
 const stillCurrent=()=>!disposed&&conversationId.value===id&&turns.value.length===data.turns.length
 const task=saveQueue.then(async()=>{
  if(disposed)return
  try{
   if(props.publicDemo){
    const items=demoRecords().filter(h=>h.id!==id)
    if(items.length>=12)throw new Error('历史对话已满，请删除不需要的对话')
    items.unshift({id,title:data.turns[0].question.slice(0,120),updated_at:new Date().toISOString(),snapshot:data})
    sessionStorage.setItem(storageKey.value,JSON.stringify(items))
   }else await put('/agent/conversations/'+id,data)
   if(stillCurrent()){saved.value=true;historyError.value=''}
   if(!disposed)await listHistory()
  }catch(e){if(stillCurrent()){saved.value=false;historyError.value='对话暂未保存：'+(e as Error).message}}
 }).finally(()=>{pendingSaves.value--})
 saveQueue=task
 await task
}
async function loadConversation(id:string){
 if(busy.value||historyBusy.value||pendingSaves.value)return
 historyBusy.value=true;historyError.value=''
 try{const data=props.publicDemo?demoRecords().find(h=>h.id===id)?.snapshot:await api<Snapshot>('/agent/conversations/'+id)
  if(!data)throw new Error('对话不存在');conversationId.value=id;restore(data)
 }catch(e){historyError.value=(e as Error).message}finally{historyBusy.value=false;historyOpen.value=false}
}
async function deleteConversation(id:string){
 if(busy.value||historyBusy.value||pendingSaves.value||!window.confirm('删除这条历史对话？'))return
 historyBusy.value=true;historyError.value=''
 try{if(props.publicDemo)sessionStorage.setItem(storageKey.value,JSON.stringify(demoRecords().filter(h=>h.id!==id)));else await api('/agent/conversations/'+id,{method:'DELETE'})
  if(id===conversationId.value)clearConversation();await listHistory()
 }catch(e){historyError.value=(e as Error).message}finally{historyBusy.value=false}
}
onMounted(async()=>{try{const p=await api<{cap?:number;admin_cap?:number}>('/budget-policy');budgetCap.value=p.cap??p.admin_cap??100000000}catch{/* server still validates */}
 try{await listHistory()}catch(e){historyError.value=(e as Error).message}
})
const validBudget=()=>typeof planBudget.value==='number'&&Number.isFinite(planBudget.value)&&planBudget.value>0&&planBudget.value<=100000000&&Math.abs(planBudget.value*100-Math.round(planBudget.value*100))<0.00001
const money=(n:number)=>new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'}).format(n)
const toolNames:Record<Tool,string>={inspect:'商品库存查询',catalog:'商品目录检索',shortages:'库存预警',tasks:'个人待办查询',guide:'业务指南',plan:'补货规划',forecast:'需求预测',report:'经营报告',knowledge:'知识库检索',requests:'采购申请检索',orders:'采购订单检索',suppliers:'供应商对比',quotes:'报价与历史价格',finance:'采购财务结算分析'}
const states:Record<string,string>={PENDING:'待审批',APPROVED:'待下单',REJECTED:'已驳回',ORDERED:'已下单',RECEIVED:'已收货',OPEN:'待收货',PARTIAL:'部分收货',RETURNED:'已退货',WITHDRAWN:'已撤回',CLOSED:'已关闭',CANCELLED:'已取消',TERMINATED:'已终止'}
const filterDescription=(f:BusinessFilter)=>[f.query?'关键词：'+f.query:'不限关键词',f.days?'最近 '+f.days+' 天':'不限时间',f.status?states[f.status]||f.status:'全部状态'].join(' · ')
function clearConversation(){turns.value=[];selected.value=null;previousQuestion.value='';context.value=undefined;conversationId.value=crypto.randomUUID();saved.value=false;restored.value=false;text.value='';historyOpen.value=false;toolsOpen.value=false;historyError.value=''}
async function scrollToLatest(){
 await nextTick()
 const container=chatScroll.value,turn=latest.value?.previousElementSibling
 if(disposed||!container||!turn||typeof container.getBoundingClientRect!=='function')return
 container.scrollTop+=turn.getBoundingClientRect().top-container.getBoundingClientRect().top
}
function onComposerKey(e:KeyboardEvent){
 if(e.key!=='Enter'||e.shiftKey||e.isComposing||e.keyCode===229)return
 e.preventDefault();void ask(text.value)
}
function fillPlan(plan:Plan){if(plan.budget!==undefined&&plan.rows)emit('plan',plan.rows.filter(r=>r.quantity>0).map(r=>({productId:r.productId,quantity:r.quantity})),plan.budget,plan.days??7)}
const titles:Record<TaskKind,string>={approval:'待审批',purchase:'待下单',receipt:'待收货'}
const failures:Record<string,string>={
 unconfigured:'模型尚未配置。你可以使用下面的快捷查询。',
 authorization:'模型服务拒绝授权，请检查 API Key 或模型权限。',
 billing:'模型服务拒绝计费请求，请检查账户额度和模型价格。',
 busy:'模型调用暂时受限，请稍后重试。',
 timeout:'模型理解问题超时，请稍后重试，或使用快捷查询。',
 provider_rejected:'模型服务拒绝了请求，请检查模型和接口配置。',
 invalid_reply:'模型回复格式异常，请换一种问法，或使用快捷查询。'
}

async function ask(question:string,tool?:Tool,productId=selected.value?.id,queryContext=context.value){
 const content=question.trim()
 if(!content||busy.value||historyBusy.value)return
 if(turns.value.length>=20){historyError.value='本会话已达到20轮，请开启新对话。';return}
 restored.value=false;saved.value=false;toolsOpen.value=false
 busy.value=true
 emit('busy',true)
 const entry={question:content,mode:mode.value} as (typeof turns.value)[number]
 turns.value.push(entry)
 const index=turns.value.length-1
 text.value=''
 void scrollToLatest()
 try{
  const answer=await post<Answer>('/inventory/agent',{question:content,tool,productId,previousQuestion:previousQuestion.value,context:queryContext,planOptions:tool==='plan'?planOptions.value:undefined,mode:entry.mode},undefined,entry.mode==='deep'?55000:20000)
  turns.value[index].answer=answer
  if(answer.results.length)previousQuestion.value=content
  if(answer.results.length)context.value=undefined
  for(const result of answer.results){
   if((result.tool==='inspect'||result.tool==='quotes')&&result.product)selected.value=result.product
   if((result.tool==='requests'||result.tool==='orders'||result.tool==='suppliers')&&result.filter)context.value=result.filter
  }
 }catch{
  turns.value[index].error='未能完成本次查询，请稍后再试。'
 }finally{
  const saving=saveHistory()
  busy.value=false
  emit('busy',false)
  await saving
 }
}

function selectProduct(product:Candidate){
 void ask('查看 '+product.name,'inspect',product.id)
}
function bar(value:number,max:number){return Math.max(0,Math.min(100,max>0?value/max*100:0))+'%'}
function maximum(values:number[]){return Math.max(1,...values.filter(Number.isFinite))}
</script>

<template>
 <section class="agent-workspace">
 <aside class="agent-history" :class="{'history-open':historyOpen}">
  <div class="agent-history-heading"><h3>对话历史</h3><button type="button" class="btn compact agent-history-toggle" @click="historyOpen=false">收起</button></div>
  <p class="small-copy muted">{{publicDemo?'演示对话仅保存在当前浏览器标签页。':'历史对话仅当前账号及权限版本可见。'}}</p>
  <p v-if="!history.length" class="muted">暂无历史对话</p>
  <div v-for="item in history" :key="item.id" class="agent-history-item" :class="{active:item.id===conversationId}">
   <button class="agent-history-link" :disabled="busy||historyBusy||pendingSaves>0" @click="loadConversation(item.id)"><strong>{{item.title}}</strong><small>{{item.updated_at.replace('T',' ').slice(0,16)}}</small></button>
   <button class="text-button" :disabled="busy||historyBusy||pendingSaves>0" :aria-label="'删除 '+item.title" @click="deleteConversation(item.id)">删除</button>
  </div>
  <small class="muted">最多保存 12 个会话，每个 20 轮。</small>
 </aside>
 <div class="agent-body agent-main">
  <header class="agent-workspace-header"><div><h2>轻舟智能体</h2><p>查询采购与库存 · 从分析到行动</p></div><div class="agent-head-actions"><button v-if="canProcurementTask" class="btn compact" :disabled="busy" @click="emit('procurementTask')">采购任务助手</button><div class="agent-mode" role="group" aria-label="分析模式"><button :aria-pressed="mode==='fast'" :disabled="busy" @click="mode='fast'" title="用于简单查询">快速</button><button :aria-pressed="mode==='deep'" :disabled="busy" @click="mode='deep'" title="多工具协同查询和数据核验">深度分析</button></div><span v-if="turns.length" class="agent-save-state">{{busy?'正在查询':pendingSaves?'保存中':saved?'已保存':'待保存'}}</span><button class="btn agent-history-toggle" @click="historyOpen=!historyOpen">历史</button><button class="btn compact" :disabled="busy||historyBusy||pendingSaves>0" @click="clearConversation">＋ 新对话</button></div></header>
  <p v-if="historyError" class="form-error" role="alert">{{historyError}} <button v-if="turns.length&&!saved" class="btn compact" :disabled="busy||pendingSaves>0" @click="saveHistory">重试保存</button></p>
  <p v-if="restored" class="form-hint">正在查看历史查询快照，数据可能已变化。可继续提问获取最新数据。</p>
  <div v-if="turns.length&&(context||selected)" class="agent-context"><span>{{context?toolNames[context.tool]+' · '+filterDescription(context):selected?.name+' · '+selected?.sku}}</span><span>{{turns.length}} / 20 轮</span></div>
  <div ref="chatScroll" class="agent-turns" :class="{'agent-empty':!turns.length}" aria-live="polite">
  <div v-if="!turns.length" class="agent-welcome">
   <h2>你好，今天想分析什么？</h2><p class="muted">从一条业务问题开始，或选择下方示例。</p>
   <div class="agent-suggestions">
    <button class="agent-suggestion" :disabled="busy" @click="ask('查一下办公纸库存和在途数量')"><strong>库存分析</strong><small>查一下办公纸库存和在途数量</small></button>
    <button class="agent-suggestion" :disabled="busy" @click="ask('查近30天采购申请')"><strong>采购记录</strong><small>查近30天采购申请</small></button>
    <button class="agent-suggestion" :disabled="busy" @click="ask('制定本周补货计划，预算5000元')"><strong>采购规划</strong><small>本周补货预算 5000 元</small></button>
    <button class="agent-suggestion" :disabled="busy" @click="ask('采购申请需要哪些审批？')"><strong>制度问答</strong><small>了解审批规范与引用依据</small></button>
   </div>
  </div>
   <section v-for="(turn,index) in turns" :key="index" class="agent-turn">
    <div class="agent-question"><span>你</span><strong>{{turn.question}}</strong></div>
    <p v-if="turn.error" class="form-error">{{turn.error}}</p>
    <p v-else-if="!turn.answer" class="agent-thinking" role="status"><span></span>{{turn.mode==='deep'?'深度分析中，查询与核验可能需要更长时间…':'正在理解问题或读取数据…'}}</p>
    <template v-else>
     <p v-if="turn.answer.status==='fallback'" class="form-hint">模型暂时无法处理，已通过系统直接查询返回结果。{{failures[turn.answer.modelStatus||'']||''}}</p>
     <p v-if="!turn.answer.results.length&&turn.answer.status!=='ready'" class="form-hint">{{failures[turn.answer.status]||'暂时无法连接模型，可以使用快捷查询。'}}</p>
     <div class="agent-response-label">轻舟智能体 · {{turn.answer.mode==='deep'?'深度分析':'快速查询'}}</div>
     <details v-if="turn.answer.verification&&turn.answer.verification.status!=='not_requested'" class="agent-trace" :open="turn.answer.verification.status==='mismatch'">
      <summary>数据核验 · {{turn.answer.verification.status==='verified'?'已通过':turn.answer.verification.status==='mismatch'?'存在不一致，请重新查询':'部分核验'}}</summary>
      <p v-for="check in turn.answer.verification.checks" :key="check.ref">{{check.ref}} · {{toolNames[check.tool]}}：{{check.message}}</p>
     </details>
     <div v-if="turn.answer.analysis?.verifiedClaims?.length" class="agent-narrative"><strong>已核对的证据字段</strong><p v-for="claim in turn.answer.analysis.verifiedClaims" :key="claim.ref+claim.field">{{claim.label}}：{{claim.value}}（{{claim.ref}}）</p></div>
     <div v-if="turn.answer.analysis&&(turn.answer.analysis.status==='clarify'||turn.answer.results.some(r=>!['guide','knowledge','tasks'].includes(r.tool)))" class="agent-narrative"><p>{{turn.answer.analysis.text}}</p><small>{{turn.answer.analysis.status==='model'?'AI 综合分析':turn.answer.analysis.status==='clarify'?'等待补充信息':'系统查询摘要'}}<span v-if="turn.answer.analysis.references.length"> · 依据 {{turn.answer.analysis.references.join('、')}}（对应下方工具结果）</span></small></div>
     <details v-if="turn.answer.trace?.length" class="agent-trace">
      <summary>查询执行记录 · {{turn.answer.trace.length}} 项工具<span v-if="turn.answer.elapsedMs!==undefined"> · {{turn.answer.elapsedMs}} ms</span></summary>
      <p class="small-copy muted">{{turn.answer.modelStatus==='not_called'?'系统直接处理':turn.answer.modelStatus==='ready'?'模型完成工具选择':'模型未正常返回，使用可用的系统查询'}}<span v-if="turn.answer.modelElapsedMs!==undefined"> · 模型耗时 {{turn.answer.modelElapsedMs}} ms</span></p>
      <div v-for="(step,i) in turn.answer.trace" :key="i" class="agent-trace-step"><b>T{{i+1}} · {{toolNames[step.tool]}}</b><span>{{step.status==='completed'?'已执行':'有提示'}} · {{step.elapsedMs}} ms</span><small>{{step.source}} · 返回 {{step.count}} 条<span v-if="step.query"> · 关键词：{{step.query}}</span></small></div>
     </details>
     <div v-for="(result,n) in turn.answer.results" :key="n" class="history-entry">
      <template v-if="result.tool==='inspect'">
       <p v-if="result.source" class="agent-search-source">数据来源：{{result.source}}<template v-if="result.query"> · 检索词：{{result.query}}</template></p>
       <p v-if="result.message">{{result.message}}</p>
       <template v-if="result.candidates">
        <p>找到 {{result.total}} 件匹配商品，请选择需要查看的商品（最多展示 20 件）。</p>
        <button v-for="product in result.candidates" :key="product.id" class="agent-catalog-row" :disabled="busy" @click="selectProduct(product)"><strong>{{product.name}}</strong><small>{{product.sku}} · {{product.category}} · {{product.enabled?'启用':'停用'}}</small><span>库存 {{product.stock}} / {{product.min_stock}} {{product.unit}} · {{money(product.price)}} →</span></button>
       </template>
       <template v-if="result.product&&result.facts">
        <h3>{{result.product.name}} · {{result.product.sku}}</h3>
        <div class="agent-plan-summary"><div><small>当前库存</small><strong>{{result.facts.stock}} {{result.facts.unit}}</strong></div><div><small>待到货</small><strong>{{result.facts.inbound}} {{result.facts.unit}}</strong></div><div><small>建议补货</small><strong>{{result.facts.suggested}} {{result.facts.unit}}</strong></div></div>
        <div class="agent-chart" aria-label="当前库存与安全库存比较"><div><span>当前库存</span><i><b :style="{width:bar(result.facts.stock,maximum([result.facts.stock,result.product.min_stock]))}"/></i><strong>{{result.facts.stock}}</strong></div><div><span>安全库存</span><i><b class="benchmark" :style="{width:bar(result.product.min_stock,maximum([result.facts.stock,result.product.min_stock]))}"/></i><strong>{{result.product.min_stock}}</strong></div></div>
        <p>距安全库存差 {{result.facts.gap}} {{result.facts.unit}}；参考单价 {{money(result.product.price)}}。</p>
        <details class="agent-result-details"><summary>查看补货建议依据</summary><p>{{result.product.category}} · 可见待到货 {{result.facts.inbound}}、待审批 {{result.facts.pending}}、待下单 {{result.facts.approved}} {{result.facts.unit}}。建议量已扣减上述待办及在途数量。</p></details>
        <div class="row-actions"><button v-if="props.canDraft&&result.product.enabled&&result.facts.suggested>0" class="btn primary" :disabled="busy||turn.answer.verification?.status==='mismatch'" @click="emit('draft',result.product,'')">带入补货表单</button><button v-if="props.canDraft&&result.product.enabled" class="btn" :disabled="busy||turn.answer.verification?.status==='mismatch'" @click="emit('purchase',result.product.id)">填写普通采购草稿</button></div>
        <div class="agent-recommend"><span>建议下一步</span><button class="btn row-action" :disabled="busy" @click="ask('查询 '+result.product!.sku+' 的采购记录','requests',undefined,{tool:'requests',query:result.product!.sku,status:'',days:30})">查看相关采购记录</button><button v-if="result.facts.suggested>0" class="btn row-action" :disabled="busy" @click="ask('制定本周补货计划，预算5000元','plan')">制定补货计划</button></div>
       </template>
      </template>
      <template v-else-if="result.tool==='catalog'">
       <h3>商品检索结果 · {{result.total}} 件</h3>
       <p class="agent-search-source">数据来源：{{result.source}} · {{result.query||'全部启用商品'}}</p>
       <p v-if="!result.products.length">没有匹配商品，请更换关键词。</p>
       <p v-else-if="result.total>result.products.length" class="muted">展示前 {{result.products.length}} 件，可缩小检索范围。</p>
       <button v-for="product in result.products" :key="product.id" class="agent-catalog-row" :disabled="busy" @click="selectProduct(product)"><strong>{{product.name}}</strong><small>{{product.sku}} · {{product.category}}</small><span>库存 {{product.stock}} / {{product.min_stock}} {{product.unit}} · {{money(product.price)}} →</span></button>
      </template>
      <template v-else-if="result.tool==='requests'||result.tool==='orders'">
       <h3>{{result.title}}</h3><p v-if="result.message" class="form-hint">{{result.message}}</p>
       <template v-else>
        <p class="agent-search-source">{{result.source}} · {{result.scope}}<br/><span v-if="result.filter">{{filterDescription(result.filter)}}</span></p>
        <div class="agent-plan-summary"><div><small>匹配记录</small><strong>{{result.total}} 笔</strong></div><div><small>匹配单据整单金额</small><strong>{{money(result.amount||0)}}</strong></div></div>
        <div v-if="result.productTotals?.length" class="agent-insight-table"><p><strong>匹配商品明细（非整单）</strong> · {{result.tool==='requests'?'申请量':'订单量'}}，不代表实收量</p><table><thead><tr><th>商品</th><th>数量</th><th>明细金额</th></tr></thead><tbody><tr v-for="row in result.productTotals" :key="row.sku"><td>{{row.product_name}} · {{row.sku}}</td><td>{{row.quantity}} {{row.unit}}</td><td>{{money(row.amount)}}</td></tr></tbody></table></div>
        <p v-if="!result.rows?.length" class="muted">当前范围没有匹配记录。</p>
        <div v-else class="agent-insight-table"><table><thead><tr><th>单号 / 商品</th><th>{{result.tool==='orders'?'供应商':'部门'}}</th><th>状态</th><th>金额</th><th>创建时间</th></tr></thead><tbody><tr v-for="row in result.rows" :key="row.number"><td>{{row.number}}<br/><small>{{row.product_name}}<span v-if="row.line_count>1"> 等 {{row.line_count}} 项</span></small></td><td>{{row.counterpart}}</td><td>{{states[row.state]||row.state}}</td><td>{{money(row.amount)}}</td><td>{{row.created_at}}</td></tr></tbody></table></div>
        <p class="small-copy muted">最多展示20笔；汇总包含所有匹配单据的完整金额，不代表实际付款。</p>
        <div class="row-actions"><button class="btn row-action" :disabled="busy" @click="ask('这批总金额是多少',undefined,undefined,result.filter)">这批总金额</button><button v-if="result.tool==='requests'" class="btn row-action" :disabled="busy" @click="ask('其中哪些待审批',undefined,undefined,result.filter)">筛选待审批</button><button v-else class="btn row-action" :disabled="busy" @click="ask('其中哪些待收货',undefined,undefined,result.filter)">筛选待收货</button></div>
       </template>
      </template>
      <template v-else-if="result.tool==='quotes'">
       <h3>{{result.title}}</h3><p v-if="result.message" class="form-hint">{{result.message}}</p>
       <template v-if="result.candidates"><p>找到多个匹配商品，请选择一件。</p><button v-for="p in result.candidates" :key="p.id" class="agent-catalog-row" :disabled="busy" @click="ask('查看 '+p.sku+' 报价','quotes',p.id)">{{p.name}} · {{p.sku}}</button></template>
       <QuoteComparison v-if="result.product&&result.quotes" :result="result as QuoteResult"/>
      </template>
      <template v-else-if="result.tool==='suppliers'">
       <h3>{{result.title}}</h3><p v-if="result.message" class="form-hint">{{result.message}}</p>
       <template v-else>
        <p class="agent-search-source">{{result.source}}</p><p v-if="result.summary"><b>{{result.summary}}</b></p><p class="small-copy muted">{{result.scope}}</p>
        <p v-if="!result.rows?.length">未找到匹配供应商。</p>
        <div v-else class="agent-insight-table"><table><thead><tr><th>供应商</th><th>登记交期</th><th>启用商品</th><th>有效订单</th><th>已收货</th><th>历史订单金额</th></tr></thead><tbody><tr v-for="row in result.rows" :key="row.name"><td>{{row.name}}</td><td>{{row.lead_time_days==null?'未登记':row.lead_time_days+' 天'}}</td><td>{{row.product_count}}</td><td>{{row.order_count}}</td><td>{{row.received_count}}</td><td>{{money(row.amount)}}</td></tr></tbody></table></div>
       </template>
      </template>
      <template v-else-if="result.tool==='shortages'">
       <h3>库存缺口最大的商品 · 最多 5 件</h3>
       <p v-if="!result.products.length">暂无低库存商品。</p>
       <div class="agent-chart"><div v-for="product in result.products" :key="product.id"><button class="text-button" :disabled="busy" @click="selectProduct(product)">{{product.name}}</button><i><b :style="{width:bar(product.min_stock-product.stock,maximum(result.products.map(p=>p.min_stock-p.stock)))}"/></i><strong>{{product.min_stock-product.stock}} {{product.unit}}</strong></div></div>
       <div v-if="result.products.length" class="agent-recommend"><span>建议下一步</span><button class="btn row-action" :disabled="busy" @click="ask('制定本周补货计划，预算5000元','plan')">按预算制定补货方案</button></div>
      </template>
      <template v-else-if="result.tool==='guide'">
       <h3>{{result.title}}</h3>
       <p v-for="step in result.steps" :key="step">{{step}}</p>
      </template>
      <template v-else-if="result.tool==='knowledge'">
       <h3>采购知识库</h3><p class="form-hint">{{result.status==='ready'?'根据检索条款生成 · 请核对引用原文':result.status==='not_found'?'未检索到相关条款':'已返回知识库原文摘录'}}</p>
       <p class="knowledge-answer">{{result.answer}}</p>
       <details v-for="source in result.sources" :key="source.id" class="knowledge-source"><summary>[{{source.id}}] {{source.source}} · {{source.title}}</summary><p>{{source.text}}</p></details>
      </template>
      <template v-else-if="result.tool==='finance'">
       <h3>{{result.title}}</h3><p v-if="result.message" class="form-hint">{{result.message}}</p>
       <template v-if="result.metrics"><p class="form-hint">{{result.scope}}</p><p>{{result.summary}}</p>
        <div class="agent-finance-metrics"><div v-for="m in [{label:'净应付',value:money(result.metrics.net_amount)},{label:'净已付',value:money(result.metrics.paid)},{label:'待付金额',value:money(result.metrics.outstanding)},{label:'已知逾期',value:result.metrics.overdue+' 笔'},{label:'待开票',value:result.metrics.awaiting_invoice+' 笔'},{label:'财务异常',value:result.metrics.exceptions+' 笔'}]" :key="m.label"><small>{{m.label}}</small><strong>{{m.value}}</strong></div></div>
        <div v-if="result.rows?.length" class="agent-insight-table"><h4>供应商应付与逾期（最多20项）</h4><table><thead><tr><th>供应商</th><th>待付金额</th><th>逾期</th><th>异常</th></tr></thead><tbody><tr v-for="s in result.rows" :key="s.supplier_id"><td>{{s.supplier_name}}</td><td>{{money(s.outstanding)}}</td><td>{{s.overdue}} 笔</td><td>{{s.exceptions}} 笔</td></tr></tbody></table></div>
        <div v-if="result.exceptionOrders?.length" class="agent-insight-table"><h4>财务差异订单（最多20项）</h4><table><thead><tr><th>单号 / 供应商</th><th>净应付</th><th>净开票</th><th>净已付</th></tr></thead><tbody><tr v-for="o in result.exceptionOrders" :key="o.id"><td>{{o.number}}<small>{{o.supplier_name}}</small></td><td>{{money(o.net_amount)}}</td><td>{{money(o.invoiced)}}</td><td>{{money(o.paid)}}</td></tr></tbody></table></div>
        <div v-if="result.recommendations?.length" class="form-hint"><strong>建议后续处理</strong><ul><li v-for="r in result.recommendations" :key="r">{{r}}</li></ul></div><p class="small-copy muted">数据来源：{{result.source}} · 只读分析，不会登记付款或修改财务凭证。</p>
       </template>
      </template>
      <template v-else-if="result.tool==='forecast'||result.tool==='report'">
       <h3>{{result.title}}</h3><p v-if="result.summary">{{result.summary}}</p><p v-if="result.message" class="form-hint">{{result.message}}</p>
       <div v-if="result.rows?.length&&result.columns" class="agent-insight-table"><table><thead><tr><th v-for="column in result.columns" :key="column">{{column}}</th></tr></thead><tbody><tr v-for="(row,i) in result.rows" :key="i"><td v-for="column in result.columns" :key="column">{{row[column]}}</td></tr></tbody></table></div>
      </template>
      <template v-else-if="result.tool==='plan'">
       <h3>预算补货计划</h3><p v-if="result.message">{{result.message}}</p>
       <template v-else-if="result.rows">
        <div class="agent-plan-summary"><div><small>预算</small><strong>{{money(result.budget!)}}</strong></div><div><small>预计支出</small><strong>{{money(result.spent!)}}</strong></div><div><small>剩余预算</small><strong>{{money(result.remaining!)}}</strong></div></div>
        <progress class="agent-plan-progress" :value="result.spent" :max="result.budget" aria-label="预算使用进度"/>
        <p class="agent-search-source">周期 {{result.days??7}} 天 · 测算新增需求金额 {{money(result.totalNeedCost??0)}} · 预算利用率 {{((result.spent||0)/result.budget!*100).toFixed(1)}}%<br/>范围：{{[result.filters?.product,result.filters?.category,result.filters?.supplier].filter(Boolean).join(' / ')||'全部商品'}}</p>
        <p v-for="warning in result.warnings" :key="warning" class="form-hint">{{warning}}</p>
        <p class="small-copy muted">{{result.scope}} 按扣减可见待审批、待下单和在途数量后的需求缺口比例分配预算；有历史权限时，考虑规划周期与登记交期中较长期间的预计领用。待办及在途不等于确定到货。</p>
        <p v-if="!result.rows.length">当前没有需要补货的商品。</p>
        <div v-if="result.rows.length" class="agent-insight-table"><table><thead><tr><th>商品</th><th>需求缺口</th><th>建议采购</th><th>预计金额</th><th>未覆盖</th></tr></thead><tbody><tr v-for="row in result.rows" :key="row.productId"><td>{{row.name}}<br/><small>{{row.sku}}</small></td><td>{{row.need}} {{row.unit}}</td><td><strong>{{row.quantity}} {{row.unit}}</strong></td><td>{{money(row.cost)}}</td><td>{{row.unfilled}} {{row.unit}}</td></tr></tbody></table></div>
        <details v-if="result.rows.length" class="agent-result-details"><summary>查看各商品计算依据</summary><div v-for="row in result.rows" :key="row.productId" class="agent-plan-row"><b>{{row.name}} · {{row.sku}}</b><p>库存 {{row.stock}} / 安全线 {{row.minimum}} · 在途 {{row.inbound}} · 待审批 {{row.pending}} · 待下单 {{row.approved}}</p><p>交期 {{row.leadDays>=0?row.leadDays+' 天':'未登记或不可见'}} · {{row.historyEvents?'预计规划期领用 '+row.leadDemand+' '+row.unit:'无可用近期领用记录'}} · 单价 {{money(row.price)}}</p></div></details>
        <button v-if="props.canDraft&&result.rows.some(r=>r.quantity>0)" class="btn primary" :disabled="busy||turn.answer.verification?.status==='mismatch'" @click="fillPlan(result)">确认计划，填写采购申请</button>
        <button v-if="props.canProcurementTask&&result.budget!=null&&!result.filters?.category&&!result.filters?.supplier" class="btn" :disabled="busy||turn.answer.verification?.status==='mismatch'" @click="emit('procurementTask',{budget:result.budget,days:result.days||7,product:result.filters?.product||''})">继续采购任务 · 比较报价</button>
        <p class="small-copy muted">确认后进入申请表，选择审批负责人并核对数量与实时价格，再提交审批。</p>
       </template>
      </template>
      <template v-else-if="result.tool==='tasks'">
       <h3>当前账号待办 · 每类最多 5 笔</h3>
       <p v-if="!Object.values(result.tasks).some(tasks=>tasks?.length)">暂无待办。</p>
       <div v-for="(tasks,kind) in result.tasks" :key="kind">
        <template v-if="tasks?.length"><b>{{titles[kind]}}</b>
         <p v-for="task in tasks" :key="task.id"><button class="text-button" :disabled="busy" @click="emit('task',kind,task.id)">{{task.number}} · {{requestTypeLabel(task.request_type)}} · {{task.label}}</button></p>
        </template>
       </div>
      </template>
     </div>
    </template>
   </section>
   <div ref="latest"/>
  </div>
  <div v-if="toolsOpen" class="agent-tools-backdrop" aria-hidden="true" @click="closeTools(true)"/>
  <div class="agent-composer-shell">
  <section v-if="toolsOpen" id="agent-tool-panel" ref="toolPanel" tabindex="-1" class="agent-tools" aria-label="业务工具面板" @keydown.esc.stop.prevent="closeTools(true)">
   <header class="agent-tools-heading"><div class="agent-tools-title"><span class="agent-tools-emblem"><SlidersHorizontal :size="19"/></span><div><strong>业务工具</strong><small>直接查询真实业务数据，按需选择工具</small></div></div><button class="agent-tools-close" type="button" aria-label="关闭工具面板" @click="closeTools(true)"><X :size="20"/></button></header>
   <div class="agent-tool-tabs" role="group" aria-label="工具类别">
    <button type="button" :aria-pressed="toolPanelMode==='shortcuts'" @click="toolPanelMode='shortcuts'"><ListTodo :size="15"/> 快捷查询</button>
    <button type="button" :aria-pressed="toolPanelMode==='plan'" @click="toolPanelMode='plan'"><Calculator :size="15"/> 采购规划</button>
   </div>
   <div v-if="toolPanelMode==='shortcuts'" class="agent-tool-scroll">
    <section v-for="group in toolGroups" :key="group.title" class="agent-tool-group">
     <h3>{{group.title}}</h3><div class="agent-tool-grid">
      <button v-for="item in group.items" :key="item.tool" type="button" class="agent-tool-card" :disabled="busy" @click="runShortcut(item)">
       <span class="agent-tool-icon"><component :is="item.icon" :size="19"/></span><span class="agent-tool-copy"><strong>{{item.name}}</strong><small>{{item.description}}</small></span><ChevronRight class="agent-tool-arrow" :size="15"/>
      </button>
     </div>
    </section>
   </div>
   <div v-else class="agent-tool-scroll agent-tool-planning">
    <div class="agent-plan-intro"><strong>预算补货计划</strong><p>结合库存、在途订单及需求预测计算建议采购数量，确认后才可填写采购申请。</p></div>
  <form class="agent-plan-form" @submit.prevent="ask('未来 '+planOptions.days+' 天补货计划，预算 '+planBudget+' 元','plan')">
   <div class="agent-plan-budget"><label>计划预算（元）<input v-model.number="planBudget" type="number" min="0.01" max="100000000" step="0.01" required/></label><label>采购周期<select v-model.number="planOptions.days"><option :value="7">未来 7 天</option><option :value="15">未来 15 天</option><option :value="30">未来 30 天</option></select></label><button class="btn primary" :disabled="busy||!validBudget()">生成补货计划</button></div>
   <p class="small-copy muted">角色升级审批参考额度 {{money(budgetCap)}}，不是申请上限；实际采购金额受部门可用预算约束。</p>
   <div class="agent-plan-filters"><label>商品（可选）<input v-model="planOptions.product" maxlength="80" placeholder="例如 办公纸、SKU"/></label><label>分类（可选）<input v-model="planOptions.category" maxlength="80" placeholder="例如 办公耗材"/></label><label>供应商（可选）<input v-model="planOptions.supplier" maxlength="80" placeholder="供应商名称关键词"/></label></div>
  </form></div>
  </section>
  <form class="agent-composer" @submit.prevent="ask(text)">
   <div class="agent-composer-actions"><button ref="toolTrigger" type="button" class="btn agent-tool-trigger" :class="{active:toolsOpen}" :aria-expanded="toolsOpen" aria-controls="agent-tool-panel" :disabled="busy" @click="toggleTools" @keydown.esc.stop.prevent="closeTools(true)" title="打开业务工具"><SlidersHorizontal :size="17"/>{{toolsOpen?'收起工具':'业务工具'}}</button><label class="agent-input-label"><span class="sr-only">给轻舟智能体发消息</span><textarea ref="composerInput" v-model="text" rows="1" maxlength="300" :disabled="busy||historyBusy" placeholder="问一个采购或库存问题…" @keydown="onComposerKey"/></label><button class="btn primary compact" :disabled="busy||historyBusy||!text.trim()" title="Enter 发送，Shift + Enter 换行">{{busy?'查询中…':'发送 ↑'}}</button></div>
   <p class="agent-disclaimer">问题及必要业务摘要可能发送至配置的模型服务，请勿输入密码或个人信息。</p>
  </form></div>
 </div>
 </section>
</template>
<style scoped>
.agent-workspace{display:grid;grid-template-columns:190px minmax(0,1fr);gap:0;align-items:stretch;height:clamp(460px,calc(100dvh - 118px),1400px);background:#fff;border:1px solid #e0e7ef;border-radius:14px;overflow:hidden;position:relative}
.agent-history{background:#f8fafc;border-right:1px solid #e7edf5;padding:14px 10px;min-width:0;overflow:auto}
.agent-history-heading{display:flex;flex-wrap:wrap;gap:8px;align-items:center;justify-content:space-between;margin-bottom:12px}.agent-history-heading h3{margin:0}
.agent-history-item{display:flex;align-items:center;gap:8px;padding:6px;border-radius:8px;margin:6px 0}.agent-history-item.active{background:#eaf1ff}
.agent-history-link{border:0;background:transparent;text-align:left;flex:1;min-width:0;padding:8px;color:#263b58;cursor:pointer}.agent-history-link strong{display:block;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.agent-history-link small{display:block;color:#6b7d91;margin-top:4px}.agent-history-item .text-button{flex:none;font-size:12px}
.agent-main{min-width:0;min-height:0;display:flex;flex-direction:column;gap:8px;padding:0;background:#fff}
.agent-workspace-header{display:flex;gap:10px;justify-content:space-between;align-items:center;padding:14px 22px;border-bottom:1px solid #edf1f6;flex:none}.agent-workspace-header h2{margin:0;color:#162f4d;font-size:19px}.agent-workspace-header p{margin:4px 0 0;color:#61748d;font-size:12px}.agent-head-actions{display:flex;align-items:center;gap:10px}.agent-save-state{font-size:12px;color:#64748b}
.agent-history-toggle{display:none}.agent-tools{flex:0 1 auto;max-height:34vh;overflow:auto;margin:0 18px;padding:12px;border:1px solid #e2eaf5;border-radius:10px;background:#f8faff}.agent-tools-heading{display:flex;align-items:center;justify-content:space-between;margin-bottom:8px}.agent-advanced-plan,.agent-result-details{margin-top:12px;border-top:1px solid #e3eaf4;padding-top:10px}.agent-advanced-plan summary,.agent-result-details summary{cursor:pointer;color:#2c58bd;font-weight:600}.agent-main>.form-error,.agent-main>.form-hint,.agent-main>.agent-context{margin:0 18px;flex:none}.agent-context{padding:7px 12px!important;font-size:12px!important}
.agent-welcome{max-width:620px;margin:auto;padding:24px 12px;width:100%}.agent-welcome h2{font-size:26px;color:#173454;margin:8px 0;text-align:center}.agent-welcome>p{text-align:center;margin-bottom:20px}.agent-suggestions{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
.agent-suggestion{border:1px solid #dae4f3;border-radius:12px;text-align:left;padding:12px;background:#f8faff;color:#203b60;cursor:pointer;transition:background .15s,border-color .15s}.agent-suggestion:hover{background:#edf3ff;border-color:#a6baf0}.agent-suggestion strong,.agent-suggestion small{display:block}.agent-suggestion small{margin-top:4px;color:#64748b;line-height:1.6}
.agent-workspace .agent-turns{flex:1 1 auto;max-height:none;min-height:0;overflow-y:auto;overscroll-behavior:contain;padding:8px clamp(14px,3vw,42px) 16px;scrollbar-gutter:stable}.agent-workspace .agent-turns.agent-empty{display:flex}.agent-workspace .agent-turn{max-width:880px;margin:0 auto 12px;background:#fff;border:0;border-bottom:1px solid #e6edf5;border-radius:0;padding:16px 2px}.agent-workspace .agent-turn .history-entry{margin-top:8px;padding:8px 0}.agent-workspace .agent-turn .history-entry p{line-height:1.6;margin-top:6px}.agent-workspace .agent-trace{padding:7px 10px;margin:6px 0}
.agent-question{display:flex;justify-content:flex-end;align-items:flex-start;gap:8px;margin:4px 0 14px}.agent-question span{color:#61748d;font-size:12px;margin-top:9px}.agent-question strong{border-radius:15px 15px 3px 15px;background:#e7efff;color:#203f80;padding:10px 14px;white-space:pre-wrap;overflow-wrap:anywhere;max-width:86%}
.agent-response-label{font-weight:700;color:#244c95;margin-bottom:12px;font-size:14px}.agent-thinking{display:flex;align-items:center;gap:10px;color:#526a8e}.agent-thinking span{width:10px;height:10px;background:#4068df;border-radius:50%;animation:agent-pulse 1.3s infinite}
@keyframes agent-pulse{50%{opacity:.35;transform:scale(.8)}}
.agent-composer{flex:none;border:1px solid #d7e2f4;border-radius:12px;padding:6px 10px;background:#fbfdff;margin:0 18px 8px}.agent-input-label{display:block;flex:1;min-width:0}.agent-input-label .sr-only{position:absolute;width:1px;height:1px;overflow:hidden;clip:rect(0,0,0,0)}.agent-composer textarea{display:block;width:100%;resize:none;height:34px;min-height:34px;max-height:108px;line-height:22px;border:0;background:transparent;outline:none!important;box-shadow:none!important;padding:6px 4px;font-size:15px}.agent-composer:focus-within{border-color:#a8bdf4}.agent-composer-actions{display:flex;align-items:flex-end;gap:8px;color:#657890}.agent-composer-actions>.btn{flex:none;white-space:nowrap}.agent-disclaimer{font-size:10px;line-height:1.4;color:#788a9f;margin:3px 0 0;text-align:center}
.agent-chart{display:grid;gap:10px;margin:14px 0;padding:12px;background:#f6f9fe;border-radius:10px}.agent-chart>div{display:grid;grid-template-columns:minmax(90px,1.1fr) minmax(60px,2fr) auto;align-items:center;gap:10px;font-size:13px}.agent-chart i{display:block;background:#e2e9f5;border-radius:8px;height:10px;overflow:hidden}.agent-chart i b{display:block;height:100%;background:#3d67dd;border-radius:8px}.agent-chart i .benchmark{background:#8296b1}
.agent-recommend{display:flex;flex-wrap:wrap;align-items:center;gap:8px;margin:12px 0}.agent-recommend>span{font-weight:600;color:#526a8e}
.agent-narrative{background:#f7faff;border-left:3px solid #547ae4;padding:12px 14px;border-radius:6px;margin:8px 0 14px}.agent-narrative p{white-space:pre-line;color:#24384f;font-size:15px;line-height:1.75;margin:0}.agent-narrative small{display:block;color:#62758f;margin-top:6px}
@media(max-width:900px){.agent-workspace{grid-template-columns:1fr;height:clamp(440px,calc(100dvh - 112px),900px)}.agent-history{display:none;position:absolute;z-index:5;top:0;bottom:0;left:0;width:min(280px,85%);box-shadow:6px 0 25px #1c355733}.agent-history.history-open{display:block}.agent-history-toggle{display:inline-flex}.agent-workspace-header{padding:12px 13px}.agent-main{padding:0}.agent-workspace .agent-turns{max-height:none}.agent-composer,.agent-tools{margin-left:10px;margin-right:10px}}
.agent-mode{display:flex;align-items:center;padding:3px;background:#f0f4f9;border:1px solid #d9e3f1;border-radius:8px;white-space:nowrap}.agent-mode button{border:0;background:transparent;color:#546b89;padding:6px 10px;border-radius:5px;font:inherit;font-size:13px;cursor:pointer}.agent-mode button[aria-pressed=true]{background:#fff;color:#2757d5;font-weight:600;box-shadow:0 1px 4px #18376120}
@media(max-width:520px){.agent-suggestions{grid-template-columns:1fr 1fr}.agent-chart>div{grid-template-columns:minmax(85px,1fr) minmax(40px,1fr) auto}.agent-composer-actions{gap:5px}.agent-composer{padding:5px 7px}.agent-composer-actions>.btn{padding:6px 8px}.agent-composer textarea{font-size:14px}.agent-workspace-header{flex-wrap:wrap}.agent-workspace-header p,.agent-save-state{display:none}.agent-workspace-header h2{font-size:16px}.agent-head-actions{gap:5px}.agent-suggestion{padding:9px}.agent-welcome h2{font-size:21px}}
.knowledge-answer{white-space:pre-line;line-height:1.8}.knowledge-source{padding:10px 0;border-top:1px solid #e4ebf4;font-size:12px}.knowledge-source summary{cursor:pointer;color:#315b9b}.knowledge-source p{margin-top:8px;line-height:1.7}.agent-insight-table{overflow:auto;margin-top:10px}.agent-insight-table table{min-width:450px;width:100%;font-size:12px}.agent-insight-table th,.agent-insight-table td{padding:8px;white-space:nowrap}
.agent-plan-budget{display:flex;gap:10px;align-items:end;margin:16px 0}.agent-plan-budget label{flex:1;font-size:12px}.agent-plan-budget input{margin-top:6px}.agent-plan-budget button{white-space:nowrap}.agent-plan-summary{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;margin:12px 0}.agent-plan-summary>div{background:#edf3ff;padding:10px;border-radius:8px;min-width:0}.agent-plan-summary small,.agent-plan-summary strong{display:block}.agent-plan-summary strong{margin-top:5px;color:#2a53a0;overflow-wrap:anywhere}.agent-plan-progress{width:100%;accent-color:#3461cf}.agent-plan-row{border-top:1px solid #e4ebf4;padding:12px 0}.agent-plan-row p{margin:5px 0;font-size:12px}
.knowledge-source{font-size:13px;color:#405874}.knowledge-source summary{font-weight:600;line-height:1.6}
.knowledge-source p.knowledge-answer,.knowledge-answer{font-size:15px;line-height:1.9}
.agent-insight-table table{font-size:13px}
.agent-insight-table th{font-size:12px;color:#52647b}
.agent-insight-table td{font-size:13px;color:#3e526b}
.agent-plan-budget{margin:8px 0;flex-wrap:wrap}
.agent-plan-budget label{font-size:13px;min-width:140px}
.agent-plan-summary small{font-size:13px;color:#52647b}
.agent-plan-summary strong{font-size:17px;font-weight:600}
.agent-plan-row p{font-size:14px;line-height:1.75}
@media(max-width:520px){.agent-plan-budget{align-items:stretch}.agent-plan-budget label{min-width:120px}.agent-plan-budget>.btn{width:100%}.agent-plan-summary{grid-template-columns:repeat(2,minmax(0,1fr))}.agent-plan-summary>div:last-child{grid-column:1/-1}}
/* A popover anchored to the composer, outside the chat's flex sizing. */
.agent-main{position:relative}
.agent-composer-shell{position:relative;flex:none;z-index:7;margin:0 18px 8px;min-width:0}
.agent-composer-shell .agent-composer{margin:0}
.agent-tools-backdrop{position:absolute;inset:0;z-index:6;background:rgba(27,49,78,.07);cursor:default}
.agent-tools{position:absolute;left:0;bottom:calc(100% + 10px);width:min(820px,100%);max-height:min(440px,60dvh,calc(100dvh - 200px));display:flex;flex-direction:column;overflow:hidden;margin:0;padding:0;border:1px solid #dbe5f2;border-radius:15px;background:#fff;box-shadow:0 12px 38px #162f4d25;outline:none;animation:tools-enter .15s ease-out}
@keyframes tools-enter{from{opacity:0;transform:translateY(5px)}to{opacity:1;transform:translateY(0)}}
.agent-tools-heading{flex:none;margin:0;padding:16px 18px 10px;display:flex;align-items:center;justify-content:space-between;gap:10px}
.agent-tools-title{display:flex;align-items:center;gap:10px;min-width:0}.agent-tools-title strong,.agent-tools-title small{display:block}.agent-tools-title strong{font-size:17px;color:#1c3557}.agent-tools-title small{font-size:12px;margin-top:3px;color:#677e99}
.agent-tools-emblem{display:grid;place-items:center;width:36px;height:36px;border-radius:10px;background:#edf3ff;color:#3860c9;flex:none}
.agent-tools-close{display:grid;place-items:center;flex:none;width:34px;height:34px;border:0;border-radius:8px;background:transparent;color:#6a819c;cursor:pointer}.agent-tools-close:hover{background:#edf2f8;color:#234f9d}
.agent-tool-tabs{display:flex;gap:8px;flex:none;margin:0 18px;padding:0 0 10px;border-bottom:1px solid #e8eef6}
.agent-tool-tabs button{display:inline-flex;align-items:center;gap:6px;padding:7px 12px;border:1px solid transparent;border-radius:8px;background:#f6f8fb;color:#546b86;font:inherit;font-size:13px;cursor:pointer;white-space:nowrap}.agent-tool-tabs button[aria-pressed=true]{background:#eaf1ff;color:#2c56c9;border-color:#d5e1ff;font-weight:600}
.agent-tool-scroll{min-height:0;overflow:auto;overscroll-behavior:contain;scrollbar-gutter:stable;padding:2px 18px 14px}
.agent-tool-group{margin-top:13px}.agent-tool-group h3{font-size:13px;line-height:1.5;color:#61748e;margin:0 0 7px;font-weight:600}
.agent-tool-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,214px),1fr));gap:7px}
.agent-tool-card{display:flex;gap:9px;align-items:center;text-align:left;min-width:0;min-height:60px;padding:9px 10px;border:1px solid #e2e9f4;border-radius:10px;background:#f9fbfe;color:#233d60;cursor:pointer;font:inherit;transition:background .15s,border-color .15s}.agent-tool-card:hover:not(:disabled){background:#edf3ff;border-color:#aabff0}.agent-tool-card:disabled{opacity:.5;cursor:not-allowed}
.agent-tool-icon{display:grid;place-items:center;width:32px;height:32px;border-radius:8px;background:#e9f0ff;color:#3f65c8;flex:none}.agent-tool-copy{min-width:0;flex:1}.agent-tool-copy strong,.agent-tool-copy small{display:block;line-height:1.4;overflow-wrap:anywhere}.agent-tool-copy strong{font-size:14px;font-weight:600}.agent-tool-copy small{font-size:12px;color:#647890;margin-top:3px}.agent-tool-arrow{color:#8da0b8;flex:none}
.agent-tool-planning{padding-top:12px}.agent-plan-intro{border:1px solid #dce8fa;background:#f4f8ff;border-radius:10px;padding:12px;margin-bottom:12px}.agent-plan-intro strong{font-size:15px;color:#234b9a}.agent-plan-intro p{margin:5px 0 0;font-size:13px;line-height:1.6;color:#506a8e}
.agent-composer-actions>.agent-tool-trigger{display:inline-flex;align-items:center;gap:7px;min-height:36px;font-weight:600;color:#315b9f;background:#eef4ff;border-color:#d9e4f8;padding:7px 12px}.agent-composer-actions>.agent-tool-trigger.active{color:#fff;background:#3867cf;border-color:#3867cf}
.agent-tool-card:focus-visible,.agent-tool-tabs button:focus-visible,.agent-tools-close:focus-visible,.agent-tool-trigger:focus-visible{outline:2px solid #5279d6;outline-offset:2px}
@media(max-width:900px){.agent-composer-shell{margin-left:10px;margin-right:10px}}
@media(max-width:520px){.agent-tools-heading{padding:13px 12px 8px}.agent-tool-tabs{margin:0 12px}.agent-tool-scroll{padding-left:12px;padding-right:12px}.agent-tool-grid{grid-template-columns:1fr}.agent-tools-title small{font-size:11px}.agent-composer-actions>.agent-tool-trigger{padding:7px 8px;gap:4px;font-size:12px}}
@media(prefers-reduced-motion:reduce){.agent-tools{animation:none}}
</style>
<style scoped>
.agent-finance-metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(125px,1fr));gap:8px;margin:12px 0}.agent-finance-metrics>div{background:#eff4ff;border:1px solid #e0e9fa;padding:12px;border-radius:9px;display:grid;gap:6px}.agent-finance-metrics small{font-size:12px;color:#60758f}.agent-finance-metrics strong{font-size:18px;color:#3159ad;overflow-wrap:anywhere}.agent-insight-table h4{margin:9px 0;color:#315476}
</style>

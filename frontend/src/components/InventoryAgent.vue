<script setup lang="ts">
import { nextTick,onMounted,ref } from 'vue'
import { api,post,requestTypeLabel,type Product,type RequestType,type RequestItemInput,type QuoteComparison as QuoteResult } from '../api'
import QuoteComparison from './QuoteComparison.vue'

type Tool='inspect'|'catalog'|'shortages'|'tasks'|'guide'|'plan'|'forecast'|'report'|'knowledge'|'requests'|'orders'|'suppliers'|'quotes'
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
 | {tool:'knowledge';status:string;answer:string;sources:{id:string;title:string;source:string;text:string}[]}
 | {tool:'requests'|'orders';title:string;message?:string;total?:number;amount?:number;rows?:RecordRow[];source?:string;scope?:string;filter?:BusinessFilter}
 | {tool:'suppliers';title:string;message?:string;rows?:SupplierRow[];source?:string;scope?:string;summary?:string;filter?:BusinessFilter}
 | ({tool:'quotes';title:string;message?:string;candidates?:CatalogItem[]}&Partial<QuoteResult>)
 | Plan
type Answer={status:string;results:Result[];modelStatus?:string;trace?:Trace[];elapsedMs?:number;modelElapsedMs?:number}
const props=defineProps<{canDraft:boolean}>()
const emit=defineEmits<{draft:[product:Product,reason:string];plan:[lines:RequestItemInput[],budget:number,days:number];task:[kind:TaskKind,id:string];busy:[value:boolean]}>()
const text=ref('')
const turns=ref<{question:string;answer?:Answer;error?:string}[]>([])
const selected=ref<Candidate|null>(null)
const previousQuestion=ref('')
const context=ref<BusinessFilter>()
const busy=ref(false)
const latest=ref<HTMLElement|null>(null)
const planBudget=ref<number|string>(5000)
const planOptions=ref({days:7,product:'',category:'',supplier:''})
const budgetCap=ref(100000000)
onMounted(async()=>{try{const p=await api<{cap?:number;admin_cap?:number}>('/budget-policy');budgetCap.value=p.cap??p.admin_cap??100000000}catch{/* server still validates */}})
const validBudget=()=>typeof planBudget.value==='number'&&Number.isFinite(planBudget.value)&&planBudget.value>0&&planBudget.value<=100000000&&Math.abs(planBudget.value*100-Math.round(planBudget.value*100))<0.00001
const money=(n:number)=>new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'}).format(n)
const toolNames:Record<Tool,string>={inspect:'商品库存查询',catalog:'商品目录检索',shortages:'库存预警',tasks:'个人待办查询',guide:'业务指南',plan:'补货规划',forecast:'需求预测',report:'经营报告',knowledge:'知识库检索',requests:'采购申请检索',orders:'采购订单检索',suppliers:'供应商对比',quotes:'报价与历史价格'}
const states:Record<string,string>={PENDING:'待审批',APPROVED:'待下单',REJECTED:'已驳回',ORDERED:'已下单',RECEIVED:'已收货',OPEN:'待收货',PARTIAL:'部分收货',RETURNED:'已退货',WITHDRAWN:'已撤回',CLOSED:'已关闭',CANCELLED:'已取消',TERMINATED:'已终止'}
const filterDescription=(f:BusinessFilter)=>[f.query?'关键词：'+f.query:'不限关键词',f.days?'最近 '+f.days+' 天':'不限时间',f.status?states[f.status]||f.status:'全部状态'].join(' · ')
function clearConversation(){turns.value=[];selected.value=null;previousQuestion.value='';context.value=undefined}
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
 if(!content||busy.value)return
 busy.value=true
 emit('busy',true)
 const entry={question:content} as (typeof turns.value)[number]
 turns.value.push(entry)
 const index=turns.value.length-1
 text.value=''
 try{
  const answer=await post<Answer>('/inventory/agent',{question:content,tool,productId,previousQuestion:previousQuestion.value,context:queryContext,planOptions:tool==='plan'?planOptions.value:undefined})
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
  busy.value=false
  emit('busy',false)
  await nextTick()
  latest.value?.scrollIntoView({block:'nearest'})
 }
}

function selectProduct(product:Candidate){
 void ask('查看 '+product.name,'inspect',product.id)
}
</script>

<template>
 <div class="modal-body agent-body">
  <p class="muted">试着问「近30天采购订单有哪些」「对比供应商」「查一下办公纸库存」，再追问「这批总金额是多少」。智能体会检索实时业务数据、保留查询条件并展示依据。</p>
  <div class="row-actions">
   <button class="btn row-action" :disabled="busy" @click="ask('查看商品目录','catalog')">检索商品目录</button>
   <button class="btn row-action" :disabled="busy" @click="ask('查看近30天采购申请','requests')">采购记录</button>
   <button class="btn row-action" :disabled="busy" @click="ask('查看近30天采购订单','orders')">采购订单</button>
   <button class="btn row-action" :disabled="busy" @click="ask('对比供应商','suppliers')">供应商对比</button>
   <button class="btn row-action" :disabled="busy" @click="ask(selected?'比较当前商品供应商报价':'比较供应商报价','quotes')">商品报价与价格趋势</button>
   <button class="btn row-action" :disabled="busy" @click="ask('查看低库存商品','shortages')">低库存商品</button>
   <button class="btn row-action" :disabled="busy" @click="ask('查看我的待办','tasks')">我的待办</button>
   <button class="btn row-action" :disabled="busy" @click="ask('轻舟是做什么的？','guide')">轻舟使用指南</button>
   <button class="btn row-action" :disabled="busy" @click="ask('查看未来7天和30天需求预测','forecast')">需求预测</button>
   <button class="btn row-action" :disabled="busy" @click="ask('生成近7天采购经营周报','report')">经营周报</button>
   <button class="btn row-action" :disabled="busy" @click="ask('采购制度如何规定审批？','knowledge')">采购知识库</button>
  </div>
  <form class="agent-plan-form" @submit.prevent="ask('未来 '+planOptions.days+' 天补货计划，预算 '+planBudget+' 元','plan')">
   <div class="agent-plan-budget"><label>计划预算（元）<input v-model.number="planBudget" type="number" min="0.01" max="100000000" step="0.01" required/></label><label>采购周期<select v-model.number="planOptions.days"><option :value="7">未来 7 天</option><option :value="15">未来 15 天</option><option :value="30">未来 30 天</option></select></label><button class="btn primary" :disabled="busy||!validBudget()">生成补货计划</button></div>
   <p class="small-copy muted">角色升级审批参考额度 {{money(budgetCap)}}，不是申请上限；实际采购金额受部门可用预算约束。</p>
   <div class="agent-plan-filters"><label>商品（可选）<input v-model="planOptions.product" maxlength="80" placeholder="例如 办公纸、SKU"/></label><label>分类（可选）<input v-model="planOptions.category" maxlength="80" placeholder="例如 办公耗材"/></label><label>供应商（可选）<input v-model="planOptions.supplier" maxlength="80" placeholder="供应商名称关键词"/></label></div>
  </form>
  <p v-if="selected" class="small-copy muted">当前商品：{{selected.name}} · {{selected.sku}}</p>
  <div v-if="turns.length" class="agent-context"><span v-if="context">当前分析：{{toolNames[context.tool]}} · {{filterDescription(context)}}<br/>可继续追问总金额、状态或时间范围。</span><span v-else>当前对话</span><button class="btn row-action" :disabled="busy" @click="clearConversation">新对话</button></div>
  <div class="agent-turns" aria-live="polite">
   <section v-for="(turn,index) in turns" :key="index" class="agent-turn">
    <strong>{{turn.question}}</strong>
    <p v-if="turn.error" class="form-error">{{turn.error}}</p>
    <p v-else-if="!turn.answer" class="muted">正在理解问题或读取数据…</p>
    <template v-else>
     <p v-if="turn.answer.status==='fallback'" class="form-hint">模型暂时无法处理，已通过系统直接查询返回结果。{{failures[turn.answer.modelStatus||'']||''}}</p>
     <p v-if="!turn.answer.results.length" class="form-hint">{{turn.answer.status==='ready'?'暂未识别出可用操作。可以提供商品名称或 SKU，或问当前有哪些待办。':failures[turn.answer.status]||'暂时无法连接模型，可以使用快捷查询。'}}</p>
     <details v-if="turn.answer.trace?.length" class="agent-trace">
      <summary>查询执行记录 · {{turn.answer.trace.length}} 项工具<span v-if="turn.answer.elapsedMs!==undefined"> · {{turn.answer.elapsedMs}} ms</span></summary>
      <p class="small-copy muted">{{turn.answer.modelStatus==='not_called'?'系统直接处理':turn.answer.modelStatus==='ready'?'模型完成工具选择':'模型未正常返回，使用可用的系统查询'}}<span v-if="turn.answer.modelElapsedMs!==undefined"> · 模型耗时 {{turn.answer.modelElapsedMs}} ms</span></p>
      <div v-for="(step,i) in turn.answer.trace" :key="i" class="agent-trace-step"><b>{{i+1}}. {{toolNames[step.tool]}}</b><span>{{step.status==='completed'?'已执行':'有提示'}} · {{step.elapsedMs}} ms</span><small>{{step.source}} · 返回 {{step.count}} 条<span v-if="step.query"> · 关键词：{{step.query}}</span></small></div>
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
        <p>{{result.product.category}} · 参考单价 {{money(result.product.price)}} · 安全库存 {{result.product.min_stock}} {{result.product.unit}}</p>
        <p>当前库存 {{result.facts.stock}} {{result.facts.unit}}，距安全库存差 {{result.facts.gap}} {{result.facts.unit}}。</p>
        <p>可见待到货 {{result.facts.inbound}}，待审批 {{result.facts.pending}}，待下单 {{result.facts.approved}} {{result.facts.unit}}。</p>
        <p><b>参考补货 {{result.facts.suggested}} {{result.facts.unit}}</b>。建议量已扣减可见待审批、待下单和待到货数量。</p>
        <button v-if="props.canDraft&&result.product.enabled&&result.facts.suggested>0" class="btn" :disabled="busy" @click="emit('draft',result.product,'')">带入补货表单</button>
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
       <p v-for="product in result.products" :key="product.id"><button class="text-button" :disabled="busy" @click="selectProduct(product)">{{product.name}} · {{product.sku}}</button> · 缺 {{product.min_stock-product.stock}} {{product.unit}}</p>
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
        <div v-for="row in result.rows" :key="row.productId" class="agent-plan-row"><b>{{row.name}} · {{row.sku}}</b><p>库存 {{row.stock}} / 安全线 {{row.minimum}} · 在途 {{row.inbound}} · 待审批 {{row.pending}} · 待下单 {{row.approved}}</p><p>交期 {{row.leadDays>=0?row.leadDays+' 天':'未登记或不可见'}} · {{row.historyEvents?'预计规划期领用 '+row.leadDemand+' '+row.unit:'无可用近期领用记录'}}</p><p>缺口 {{row.need}} {{row.unit}} · 单价 {{money(row.price)}}</p><p><strong>建议采购 {{row.quantity}} {{row.unit}} · {{money(row.cost)}}</strong><span v-if="row.unfilled"> · 未覆盖 {{row.unfilled}} {{row.unit}}</span></p></div>
        <button v-if="props.canDraft&&result.rows.some(r=>r.quantity>0)" class="btn primary" :disabled="busy" @click="fillPlan(result)">确认计划，填写采购申请</button>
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
  <form @submit.prevent="ask(text)">
   <label class="field-block">给轻舟智能体发消息<textarea v-model="text" rows="2" maxlength="300" :disabled="busy" placeholder="例如：查一下办公纸库存和在途数量"/></label>
   <p class="small-copy muted">自然语言问题会发送给配置的模型服务。请勿输入密码或个人资料。</p>
   <button class="btn primary" :disabled="busy||!text.trim()">{{busy?'查询中…':'发送'}}</button>
  </form>
 </div>
</template>
<style scoped>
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
</style>

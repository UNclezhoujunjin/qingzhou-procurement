<script setup lang="ts">
import { nextTick,ref } from 'vue'
import { post,requestTypeLabel,type Product,type RequestType,type RequestItemInput } from '../api'

type Tool='inspect'|'shortages'|'tasks'|'guide'|'plan'|'forecast'|'report'|'knowledge'
type TaskKind='approval'|'purchase'|'receipt'
type Candidate={id:number;name:string;sku:string}
type Shortage=Candidate&{stock:number;min_stock:number;unit:string}
type Task={id:string;number:string;label:string;request_type?:RequestType}
type PlanRow={productId:number;name:string;sku:string;unit:string;stock:number;minimum:number;inbound:number;pending:number;approved:number;need:number;price:number;quantity:number;cost:number;unfilled:number;leadDays:number;leadDemand:number;historyEvents:number}
type Plan={tool:'plan';message?:string;budget?:number;spent?:number;remaining?:number;rows?:PlanRow[];scope?:string}
type Insight={title:string;summary?:string;message?:string;columns?:string[];rows?:Record<string,string|number>[]}
type Result=
 | {tool:'inspect';product?:Product;facts?:{stock:number;gap:number;inbound:number;pending:number;approved:number;suggested:number;unit:string};candidates?:Candidate[];message?:string}
 | {tool:'shortages';products:Shortage[]}
 | {tool:'tasks';tasks:Partial<Record<TaskKind,Task[]>>}
 | {tool:'guide';title:string;steps:string[]}
 | ({tool:'forecast'}&Insight)
 | ({tool:'report'}&Insight)
 | {tool:'knowledge';status:string;answer:string;sources:{id:string;title:string;source:string;text:string}[]}
 | Plan
type Answer={status:string;results:Result[];modelStatus?:string}
const props=defineProps<{canDraft:boolean}>()
const emit=defineEmits<{draft:[product:Product,reason:string];plan:[lines:RequestItemInput[],budget:number];task:[kind:TaskKind,id:string];busy:[value:boolean]}>()
const text=ref('')
const turns=ref<{question:string;answer?:Answer;error?:string}[]>([])
const selected=ref<Product|null>(null)
const previousQuestion=ref('')
const busy=ref(false)
const latest=ref<HTMLElement|null>(null)
const planBudget=ref<number|string>(5000)
const validBudget=()=>typeof planBudget.value==='number'&&Number.isFinite(planBudget.value)&&planBudget.value>0&&planBudget.value<=100000000&&Math.abs(planBudget.value*100-Math.round(planBudget.value*100))<0.00001
const money=(n:number)=>new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'}).format(n)
function fillPlan(plan:Plan){if(plan.budget!==undefined&&plan.rows)emit('plan',plan.rows.filter(r=>r.quantity>0).map(r=>({productId:r.productId,quantity:r.quantity})),plan.budget)}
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

async function ask(question:string,tool?:Tool,productId=selected.value?.id){
 const content=question.trim()
 if(!content||busy.value)return
 busy.value=true
 emit('busy',true)
 const entry={question:content} as (typeof turns.value)[number]
 turns.value.push(entry)
 const index=turns.value.length-1
 text.value=''
 try{
  const answer=await post<Answer>('/inventory/agent',{question:content,tool,productId,previousQuestion:previousQuestion.value})
  turns.value[index].answer=answer
  if(!tool&&answer.status==='ready'&&answer.results.length)previousQuestion.value=content
  for(const result of answer.results)if(result.tool==='inspect'&&result.product)selected.value=result.product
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
  <p class="muted">可以问「轻舟是做什么的？」「我该去哪里审批？」或「A4 办公纸还需要补多少？」。</p>
  <div class="row-actions">
   <button class="btn row-action" :disabled="busy" @click="ask('查看低库存商品','shortages')">低库存商品</button>
   <button class="btn row-action" :disabled="busy" @click="ask('查看我的待办','tasks')">我的待办</button>
   <button class="btn row-action" :disabled="busy" @click="ask('轻舟是做什么的？','guide')">轻舟使用指南</button>
   <button class="btn row-action" :disabled="busy" @click="ask('查看未来7天和30天需求预测','forecast')">需求预测</button>
   <button class="btn row-action" :disabled="busy" @click="ask('生成近7天采购经营周报','report')">经营周报</button>
   <button class="btn row-action" :disabled="busy" @click="ask('采购制度如何规定审批？','knowledge')">采购知识库</button>
  </div>
  <form class="agent-plan-budget" @submit.prevent="ask('本周补货计划，预算 '+planBudget+' 元','plan')"><label>计划预算（元） <input v-model.number="planBudget" type="number" min="0.01" max="100000000" step="0.01" required/></label><button class="btn primary" :disabled="busy||!validBudget()">生成补货计划</button></form>
  <p v-if="selected" class="small-copy muted">当前商品：{{selected.name}} · {{selected.sku}}</p>
  <div class="agent-turns" aria-live="polite">
   <section v-for="(turn,index) in turns" :key="index" class="agent-turn">
    <strong>{{turn.question}}</strong>
    <p v-if="turn.error" class="form-error">{{turn.error}}</p>
    <p v-else-if="!turn.answer" class="muted">正在理解问题或读取数据…</p>
    <template v-else>
     <p v-if="turn.answer.status==='fallback'" class="form-hint">模型暂时无法处理，已通过系统直接查询返回结果。{{failures[turn.answer.modelStatus||'']||''}}</p>
     <p v-if="!turn.answer.results.length" class="form-hint">{{turn.answer.status==='ready'?'暂未识别出可用操作。可以提供商品名称或 SKU，或问当前有哪些待办。':failures[turn.answer.status]||'暂时无法连接模型，可以使用快捷查询。'}}</p>
     <div v-for="(result,n) in turn.answer.results" :key="n" class="history-entry">
      <template v-if="result.tool==='inspect'">
       <p v-if="result.message">{{result.message}}</p>
       <template v-if="result.candidates">
        <p>找到多件商品，请选择要查询的一件。</p>
        <div class="row-actions"><button v-for="product in result.candidates" :key="product.id" class="btn row-action" :disabled="busy" @click="selectProduct(product)">{{product.name}} · {{product.sku}}</button></div>
       </template>
       <template v-if="result.product&&result.facts">
        <h3>{{result.product.name}} · {{result.product.sku}}</h3>
        <p>当前库存 {{result.facts.stock}} {{result.facts.unit}}，距安全库存差 {{result.facts.gap}} {{result.facts.unit}}。</p>
        <p>可见待到货 {{result.facts.inbound}}，待审批 {{result.facts.pending}}，待下单 {{result.facts.approved}} {{result.facts.unit}}。</p>
        <p><b>参考补货 {{result.facts.suggested}} {{result.facts.unit}}</b>。建议量只扣减可见待到货。</p>
        <button v-if="props.canDraft&&result.product.enabled&&result.facts.suggested>0" class="btn" :disabled="busy" @click="emit('draft',result.product,'')">带入补货表单</button>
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
        <p class="small-copy muted">{{result.scope}} 按扣除在途后的需求缺口比例分配预算；有需求历史与已登记交期时，额外考虑交货期间预计领用量。待审批和待下单仅供参考；在途数量不代表到货日期。</p>
        <p v-if="!result.rows.length">当前没有需要补货的商品。</p>
        <div v-for="row in result.rows" :key="row.productId" class="agent-plan-row"><b>{{row.name}} · {{row.sku}}</b><p>库存 {{row.stock}} / 安全线 {{row.minimum}} · 在途 {{row.inbound}} · 待审批 {{row.pending}} · 待下单 {{row.approved}}</p><p v-if="row.leadDays>=0">交期 {{row.leadDays}} 天 · {{row.historyEvents?'预计交期领用 '+row.leadDemand+' '+row.unit:'没有近期领用记录'}}</p><p v-else class="muted">无已登记或可见交期，按当前安全库存规划。</p><p>缺口 {{row.need}} {{row.unit}} · 单价 {{money(row.price)}}</p><p><strong>建议采购 {{row.quantity}} {{row.unit}} · {{money(row.cost)}}</strong><span v-if="row.unfilled"> · 未覆盖 {{row.unfilled}} {{row.unit}}</span></p></div>
        <button v-if="props.canDraft&&result.rows.some(r=>r.quantity>0)" class="btn primary" :disabled="busy" @click="fillPlan(result)">确认计划，填写采购申请</button>
        <p class="small-copy muted">确认后进入申请表，选择审批负责人并核对数量与实时价格，再提交审批。</p>
       </template>
      </template>
      <template v-else>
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
</style>

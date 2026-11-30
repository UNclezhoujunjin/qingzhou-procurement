<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowLeft, ArrowRight, Check, Layers, RotateCcw, LayoutDashboard, ClipboardList, Package, Sparkles } from 'lucide-vue-next'
import SiteFiling from './SiteFiling.vue'
const emit=defineEmits<{close:[]}>()
const step=ref(0), quantity=ref<number|string>(12)
const stages=[
 {name:'提交申请',role:'申请人',description:'办公纸库存低于安全线。填写补货数量，提交给示例审批人林主管。',action:'提交给林主管'},
 {name:'审批申请',role:'林主管 · 审批负责人',description:'核对申请数量和金额。审批通过后交给采购专员。',action:'通过审批'},
 {name:'采购下单',role:'陈采购 · 采购专员',description:'根据已批准的申请向示例供应商创建采购订单。',action:'生成采购订单'},
 {name:'收货入库',role:'周仓管 · 仓库管理员',description:'确认实际收到的货物，登记入库后库存增加。',action:'确认全量收货'}
]
const current=computed(()=>stages[step.value])
const valid=computed(()=>typeof quantity.value==='number'&&Number.isInteger(quantity.value)&&quantity.value>=1&&quantity.value<=100)
const stock=computed(()=>8+(step.value===4?Number(quantity.value):0))
const tabs=[{id:'overview',name:'工作台',icon:LayoutDashboard},{id:'flow',name:'采购与审批',icon:ClipboardList},{id:'stock',name:'库存预警',icon:Package},{id:'ai',name:'AI 智能体',icon:Sparkles}] as const
const tab=ref<typeof tabs[number]['id']>('overview')
const products=computed(()=>[
 {sku:'OF-001',name:'A4 办公纸',stock:stock.value,min:20,inbound:step.value===3?Number(quantity.value):0,unit:'包',price:25},
 {sku:'OF-002',name:'文件夹',stock:16,min:30,inbound:0,unit:'个',price:7.5},
 {sku:'IT-001',name:'无线鼠标',stock:42,min:15,inbound:0,unit:'个',price:89},
 {sku:'OF-003',name:'签字笔',stock:65,min:40,inbound:0,unit:'支',price:3}
])
const shortages=computed(()=>products.value.filter(p=>p.stock<p.min))
const value=computed(()=>products.value.reduce((sum,p)=>sum+p.stock*p.price,0))
const status=computed(()=>['草稿','待审批','待下单','待收货','已入库'][step.value])
const prompts=['A4 办公纸还需要补多少？','哪些商品低于安全库存？','我有哪些待办？','采购申请如何审批？','采购制度如何规定审批？','预测办公纸未来7天需求','生成本周采购经营周报']
const question=ref('')
const turns=ref<{question:string;answer:string;draft:boolean}[]>([])
function ask(input:string){
 const q=input.trim();if(!q)return
 const p=products.value[0]!
 let answer='',draft=false
 if(/制度|规范|知识库|手册/.test(q))answer='知识库示例 [KB-02] 轻舟示例审批规范 §2：申请人不能审批本人创建的申请；指定负责人审批，主管限本部门；驳回须填写理由。正式智能体会检索相关原文并生成带引用的答案。'
 else if(/预测|未来/.test(q))answer='模拟历史：办公纸近30天领用35包、归还5包，净领用30包，日均1包；预计未来7天需求7包、30天需求30包。示例为均值外推，需结合实际需求核对。'
 else if(/周报|经营报告/.test(q))answer='模拟经营摘要：当前展示 '+products.value.length+' 种商品，'+shortages.value.length+' 种低于安全库存。办公纸采购状态：'+status.value+'。库存参考价值 ¥'+value.value.toFixed(2)+'，建议关注低库存与待办。'
 else if(/待办|进度/.test(q))answer='办公纸补货单：'+status.value+'。'+(current.value?'下一步：'+current.value.role+' · '+current.value.name:'流程已完成。')
 else if(/审批|流程/.test(q))answer='申请人提交 → 指定主管审批 → 采购人员下单 → 仓管确认收货。收货完成后才增加库存。'
 else if(/办公纸|A4|OF-001/i.test(q)){const gap=Math.max(0,p.min-p.stock-p.inbound);answer='现存量 '+p.stock+' 包，安全库存 '+p.min+' 包，待到货 '+p.inbound+' 包。建议补货 '+gap+' 包，预计金额 ¥'+(gap*p.price).toFixed(2)+'。';draft=gap>0&&step.value===0}
 else if(/库存|预警|商品/.test(q))answer=shortages.value.map(p=>p.name+'：当前 '+p.stock+'，安全线 '+p.min+'，缺口 '+(p.min-p.stock)).join('；')||'所有商品均达到安全库存。'
 else answer='可以选择上方示例问题，体验库存查询、补货建议、待办和审批流程。'
 turns.value.push({question:q,answer,draft});question.value=''
}
function draft(){if(step.value===0){quantity.value=12;tab.value='flow'}}
function advance(){if(valid.value&&step.value<4)step.value++}
function reset(){step.value=0;quantity.value=12;turns.value=[];question.value=''}
</script>

<template>
 <main class="guest-preview">
  <header class="guest-header"><span><Layers :size="24"/> 轻舟 · 产品体验</span><div class="guest-actions"><button class="btn" @click="reset"><RotateCcw :size="16"/>重置</button><button class="btn" @click="emit('close')"><ArrowLeft :size="16"/>正式登录</button></div></header>
  <nav class="guest-nav" aria-label="体验导航"><button v-for="item in tabs" :key="item.id" :class="{active:tab===item.id}" :aria-current="tab===item.id?'page':undefined" @click="tab=item.id"><component :is="item.icon" :size="19"/>{{item.name}}</button></nav>
  <section v-if="tab==='overview'" class="guest-area">
   <div class="guest-intro"><span class="guest-pill">无需账号 · 独立模拟数据</span><h1>采购协同工作台</h1><p>从采购需求到审批、下单与收货，体验库存与 AI 协同的全过程。</p></div>
   <div class="guest-metrics"><div><span>商品总数</span><strong>{{products.length}}</strong><small>办公与 IT 用品</small></div><div><span>待处理申请</span><strong>{{step>0&&step<3?1:0}}</strong><small>{{status}}</small></div><div><span>低库存商品</span><strong>{{shortages.length}}</strong><small>低于安全库存</small></div><div><span>库存参考价值</span><strong>¥{{value.toLocaleString('zh-CN')}}</strong><small>根据现存量计算</small></div></div>
   <div class="guest-grid"><section class="panel guest-panel"><h2>采购履约进度</h2><p>每一步都有明确的业务负责人。</p><ol class="guest-steps"><li v-for="(item,i) in stages" :key="item.name" :class="{current:step===i,done:step>i}"><b>{{step>i?'✓':i+1}}</b>{{item.name}}</li></ol><button class="btn primary" @click="tab='flow'">体验完整流程<ArrowRight :size="16"/></button></section><section class="panel guest-panel"><h2>库存预警</h2><p v-for="p in shortages" :key="p.sku" class="guest-alert">{{p.name}} <b>缺 {{p.min-p.stock}} {{p.unit}}</b></p><button class="btn" @click="tab='stock'">查看库存<ArrowRight :size="16"/></button></section></div>
   <section class="panel guest-panel guest-ai-banner"><div><h2><Sparkles :size="20"/> 轻舟智能体</h2><p>体验自然语言查询、库存分析及一键带入补货申请。</p></div><button class="btn primary" @click="tab='ai'">体验 AI 示例<ArrowRight :size="16"/></button></section>
  </section>
  <template v-else-if="tab==='flow'">
  <section class="guest-intro"><span class="guest-pill">无需账号 · 示例数据</span><h1>一笔采购，如何从需求走到入库？</h1><p>按步骤体验申请、审批、下单与收货。操作只保存在当前页面，刷新后重置。</p></section>
  <ol class="guest-steps" aria-label="演示进度"><li v-for="(stage,index) in stages" :key="stage.name" :aria-current="step===index?'step':undefined" :class="{current:step===index,done:step>index}"><b>{{step>index?'✓':index+1}}</b>{{stage.name}}</li></ol>
  <div class="guest-grid">
   <section class="panel guest-panel" aria-live="polite">
    <template v-if="current"><span class="guest-pill">{{current.role}}</span><h2>{{current.name}}</h2><p>{{current.description}}</p>
     <form @submit.prevent="advance"><label v-if="step===0" class="field-block">申请数量（包）<input v-model.number="quantity" type="number" min="1" max="100" step="1" required/></label>
      <button class="btn primary" :disabled="!valid">{{current.action}}<ArrowRight :size="16"/></button>
     </form>
    </template>
    <template v-else><span class="guest-pill"><Check :size="15"/>流程完成</span><h2>办公纸已入库</h2><p>本次入库 {{quantity}} 包，库存从 8 包增加到 {{stock}} 包。</p><button class="btn" @click="reset"><RotateCcw :size="16"/>重新体验</button></template>
   </section>
   <aside class="panel guest-panel"><span class="mini-label">示例商品 · OF-001</span><h2>A4 办公纸</h2><dl class="guest-facts"><div><dt>当前库存</dt><dd>{{stock}} 包</dd></div><div><dt>安全库存</dt><dd>20 包</dd></div><div><dt>参考单价</dt><dd>¥25.00 / 包</dd></div><div><dt>申请金额</dt><dd>{{valid?'¥'+(Number(quantity)*25).toFixed(2):'—'}}</dd></div></dl></aside>
  </div>
  </template>
  <section v-else-if="tab==='stock'" class="guest-area">
   <div class="guest-intro"><span class="guest-pill">库存管理</span><h1>库存预警</h1><p>查看安全库存、待到货以及建议补货量。完成入库后数据会同步更新。</p></div>
   <section class="panel guest-panel guest-table-wrap"><table class="guest-table"><thead><tr><th>商品 / SKU</th><th>现存量</th><th>安全库存</th><th>待到货</th><th>建议补货</th><th>状态</th></tr></thead><tbody><tr v-for="p in products" :key="p.sku"><td><b>{{p.name}}</b><small>{{p.sku}}</small></td><td>{{p.stock}} {{p.unit}}</td><td>{{p.min}}</td><td>{{p.inbound}}</td><td>{{Math.max(0,p.min-p.stock-p.inbound)}}</td><td><span :class="p.stock<p.min?'guest-warning':'guest-healthy'">{{p.stock<p.min?'低库存':'正常'}}</span></td></tr></tbody></table><button class="btn primary" @click="tab='flow'">体验办公纸补货<ArrowRight :size="16"/></button></section>
  </section>
  <section v-else class="guest-area">
   <div class="guest-intro"><span class="guest-pill">AI 示例 · 本地模拟</span><h1>轻舟智能体</h1><p>以下交互通过本地规则和模拟数据演示业务工具，不调用外部模型。</p></div>
   <section class="panel guest-panel"><h2>有什么可以帮你？</h2><div class="guest-prompts"><button v-for="prompt in prompts" :key="prompt" class="btn" @click="ask(prompt)">{{prompt}}</button></div><div aria-live="polite" class="guest-chat"><div v-for="(turn,i) in turns" :key="i"><p class="guest-question">{{turn.question}}</p><p class="guest-answer">{{turn.answer}}</p><button v-if="turn.draft&&step===0" class="btn primary" @click="draft">带入补货表单<ArrowRight :size="16"/></button></div></div><form class="guest-chat-form" @submit.prevent="ask(question)"><input v-model="question" maxlength="200" placeholder="例如：A4 办公纸库存如何？" aria-label="示例问题"/><button class="btn primary" :disabled="!question.trim()">发送</button></form></section>
  </section>
  <SiteFiling/>
 </main>
</template>

<style scoped>
.guest-preview{padding:clamp(16px,3vw,38px);background:#f3f6fb}.guest-header,.guest-nav,.guest-area,.guest-intro,.guest-steps,.guest-grid{max-width:1180px;margin-inline:auto}.guest-header{font-size:19px}.guest-actions{display:flex;gap:8px}.guest-nav{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;background:#19334f;padding:10px;border-radius:12px;margin-top:24px}.guest-nav button{display:flex;align-items:center;justify-content:center;gap:9px;padding:13px 8px;border:0;border-radius:8px;background:transparent;color:#c9d9ee;font-size:14px;cursor:pointer}.guest-nav button.active{background:#345f9c;color:white;font-weight:700}.guest-intro{margin-block:30px 24px}.guest-metrics{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:14px;margin-bottom:20px}.guest-metrics>div{padding:22px;background:white;border:1px solid #e2e9f3;border-radius:12px}.guest-metrics span,.guest-metrics small{display:block;color:#5d7390;font-size:12px}.guest-metrics strong{display:block;font-size:clamp(20px,3vw,32px);color:#2654a4;margin:12px 0;overflow-wrap:anywhere}.guest-panel .guest-steps{margin:20px 0}.guest-panel h2{font-size:20px;display:flex;align-items:center;gap:8px}.guest-alert{display:flex;justify-content:space-between;gap:12px;padding:12px 0;border-bottom:1px solid #e4ebf5}.guest-alert b{color:#b3681c}.guest-ai-banner{margin-top:18px;display:flex;justify-content:space-between;align-items:center;gap:18px;background:#e9f0ff}.guest-table-wrap{overflow:auto}.guest-table{width:100%;min-width:620px;border-collapse:collapse;text-align:left}.guest-table th,.guest-table td{padding:14px 10px;border-bottom:1px solid #e3eaf4}.guest-table th,.guest-table small{font-size:12px;color:#60758e}.guest-table small{display:block;margin-top:5px}.guest-warning,.guest-healthy{padding:5px 8px;border-radius:6px}.guest-warning{background:#fff0dc;color:#a15b13}.guest-healthy{background:#e5f4eb;color:#24724d}.guest-prompts{display:flex;gap:10px;flex-wrap:wrap}.guest-chat{display:grid;gap:18px;margin-top:22px}.guest-question,.guest-answer{padding:12px 14px;border-radius:9px}.guest-question{background:#e7eeff;font-weight:600}.guest-answer{background:#f4f7fa;margin-top:6px}.guest-chat-form{display:flex;gap:10px;margin-top:22px}.guest-chat-form input,.guest-panel input{width:100%;padding:12px;border:1px solid #cdd9ea;border-radius:8px;background:white;font:inherit}.guest-chat-form .btn{margin:0}.guest-chat-form input{min-width:0}.guest-panel form label{display:block;margin-top:16px}.guest-panel form label input{margin-top:8px}@media(max-width:720px){.guest-metrics{grid-template-columns:repeat(2,minmax(0,1fr))}.guest-grid{grid-template-columns:1fr}.guest-nav button{flex-direction:column;font-size:12px}.guest-header{font-size:14px}.guest-actions .btn{font-size:11px}.guest-ai-banner{display:block}.guest-metrics>div{padding:16px}}
.guest-metrics span,.guest-metrics small,.guest-table th,.guest-table small{font-size:13px;color:#52647b}
.guest-answer{font-size:15px;line-height:1.8;color:#354d66}
@media(max-width:720px){.guest-nav button,.guest-actions .btn{font-size:13px}}
</style>

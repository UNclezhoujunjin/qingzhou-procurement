<script setup lang="ts">
import { computed,nextTick,onMounted,ref } from 'vue'
import { ArrowRight,Box,CheckCircle2,ClipboardList,PackageSearch,ShieldCheck,ShoppingCart,Sparkles,Users,RotateCcw } from 'lucide-vue-next'
import { api,post,type Account,type Product,type PurchaseRequest,type Order,type Supplier } from '../api'

const props=defineProps<{account:Account;switchRole:(username:string)=>Promise<Account>;publicDemo:boolean}>()
const emit=defineEmits<{explore:[page:string]}>()
const steps=[
 {name:'发现库存不足',role:'管理员',icon:PackageSearch,description:'创建本次体验专用的低库存模拟商品。'},
 {name:'智能分析需求',role:'员工',icon:Sparkles,description:'调用真实库存查询工具，计算合理补货量。'},
 {name:'生成采购申请',role:'员工',icon:ClipboardList,description:'核对数量与金额，指定部门主管审批。'},
 {name:'审批采购申请',role:'审批负责人',icon:ShieldCheck,description:'切换独立审批人，确认本次采购。'},
 {name:'创建采购订单',role:'采购专员',icon:ShoppingCart,description:'将已审批申请转换成供应商订单。'},
 {name:'确认收货入库',role:'仓库管理员',icon:Box,description:'登记实际收货，库存与业务记录同步更新。'}
]
type State={id:string;step:number;product?:Product;initialStock?:number;quantity?:number;request?:PurchaseRequest;order?:Order;approverId?:number;receiptVersion?:number;receiptLines?:{orderLineId:string;quantity:number}[];finalStock?:number;verification?:string}
type AgentResponse={results:{tool:string;product?:Product;facts?:{stock:number;minimum:number;gap:number;inbound:number;pending:number;approved:number;suggested:number}}[];verification?:{status:string};trace?:{tool:string;status:string}[]}
const storageKey=computed(()=>props.publicDemo?'qingzhou-public-journey-v1':'qingzhou-local-journey-v1')
function fresh():State{return{id:crypto.randomUUID(),step:0}}
function restore():State{try{const raw=sessionStorage.getItem(storageKey.value);if(raw){const s=JSON.parse(raw);if(typeof s.id==='string'&&/^[a-f\d-]{36}$/i.test(s.id)&&Number.isInteger(s.step)&&s.step>=0&&s.step<=6)return s}}catch{/* storage unavailable */}return fresh()}
const state=ref<State>(restore())
const busy=ref(false),error=ref(''),notice=ref(''),ready=ref(false)
const activePanel=ref<HTMLElement|null>(null)
const sku=computed(()=> 'TOUR-'+state.value.id.slice(0,18).replaceAll('-','').toUpperCase())
const money=(n:number)=>new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'}).format(n)
const roleNames:Record<string,string>={ADMIN:'系统管理员',EMPLOYEE:'员工',MANAGER:'部门主管',BUYER:'采购专员',WAREHOUSE:'仓库管理员',FINANCE:'财务人员'}
const statusNames:Record<string,string>={PENDING:'待审批',APPROVED:'已审批',ORDERED:'收货中',RECEIVED:'已入库',OPEN:'待收货',PARTIAL:'部分收货'}
const progress=computed(()=>Math.min(state.value.step,6))
const current=computed(()=>steps[state.value.step])
const actor=computed(()=>state.value.step===0?(props.publicDemo?'demo':'admin'):state.value.step<=2?'employee':state.value.step===3?(state.value.request?.approver_username||'manager'):state.value.step===4?'buyer':'warehouse')
const actionLabel=computed(()=>['开始体验 · 准备低库存商品','分析库存与补货需求','确认并提交采购申请','通过当前审批节点','生成采购订单','确认收货并入库'][state.value.step]||'')
function save(){try{sessionStorage.setItem(storageKey.value,JSON.stringify(state.value))}catch{/* no persistence */}}
function advance(step:number){state.value.step=step;save();void nextTick(()=>activePanel.value?.scrollIntoView({block:'nearest',behavior:'auto'}))}
// Stable keys are derived from a tab's random scenario ID, not from mutable input.
function key(operation:string){return state.value.id+'-'+operation}
async function perform(work:()=>Promise<void>){if(busy.value)return;busy.value=true;error.value='';notice.value='';try{await work()}catch(e){error.value=(e as Error).message||'暂时无法完成，请重试。'}finally{save();busy.value=false}}
async function switchTo(username:string){const result=await props.switchRole(username);if(result.username!==username)throw new Error('当前体验角色未切换成功，请重试。');return result}
async function product(){const rows=await api<Product[]>('/products');return rows.find(p=>p.sku===sku.value)}
async function verifyRequest(){if(!state.value.request)throw new Error('本次体验申请不存在，请重新开始。');const req=await api<PurchaseRequest>('/requests/'+state.value.request.id);if(req.lines.length!==1||req.lines[0].sku!==sku.value||req.lifecycle_state!=='ACTIVE')throw new Error('体验单据已变化或失效，请重新开始。');state.value.request=req;return req}
async function verifyOrder(){if(!state.value.order||!state.value.request)throw new Error('本次体验订单不存在，请重新开始。');const order=await api<Order>('/orders/'+state.value.order.id);if(order.request_id!==state.value.request.id||order.lines.length!==1||order.lines[0].sku!==sku.value||order.lifecycle_state!=='ACTIVE')throw new Error('体验订单已变化或失效，请重新开始。');state.value.order=order;return order}
async function prepare(){
 if(props.account.username!==actor.value)await switchTo(actor.value)
 let p=await product()
 if(!p){const suppliers=await api<Supplier[]>('/suppliers');if(!suppliers.length)throw new Error('当前演示暂无供应商，请稍后重试。')
  await post('/products',{sku:sku.value,name:'体验专用 · A4 资料夹',category:'体验物资',unit:'件',price:25,minStock:8,supplierId:suppliers[0].id},key('product'))
  p=await product()
 }
 if(!p||!p.enabled||p.stock>=p.min_stock)throw new Error('体验商品已被其他操作改变，请重新开始。')
 state.value.product=p;state.value.initialStock=p.stock;advance(1);notice.value='已发现库存不足，下一步由员工调用智能体分析需求。'
}
async function analyze(){
 if(props.account.username!==actor.value)await switchTo(actor.value)
 const p=await product();if(!p||p.id!==state.value.product?.id)throw new Error('演示数据已重置，请重新开始体验。')
 const answer=await post<AgentResponse>('/inventory/agent',{question:'查询 '+p.sku+' 库存与补货需求',tool:'inspect',productId:p.id,mode:'deep'},undefined,55000)
 const result=answer.results.find(r=>r.tool==='inspect'&&r.product?.id===p.id)
 if(!result?.facts||!result.product||result.facts.suggested<=0||answer.verification?.status==='mismatch')throw new Error('当前库存无需新增补货或数据不一致，请重新开始。')
 state.value.product=result.product;state.value.quantity=result.facts.suggested;state.value.verification=answer.verification?.status||'partial';advance(2);notice.value='补货量来自实时库存及在途数据，不由模型编造。'
}
async function submitRequest(){
 if(props.account.username!==actor.value)await switchTo(actor.value)
 const s=state.value,p=s.product;if(!p||!s.quantity)throw new Error('请先完成库存分析。')
 const live=await product();if(!live||live.id!==p.id||Number(live.price)!==Number(p.price))throw new Error('体验商品价格或记录已变化，请重新开始。')
 if(!s.approverId){const choices=await api<{items:{id:number;username:string;role:string}[]}>('/requests/approvers');const manager=choices.items.find(a=>a.username==='manager');if(!manager)throw new Error('暂无独立部门主管可审批，请稍后重试。');s.approverId=manager.id;save()}
 const req=await post<PurchaseRequest>('/requests',{lines:[{productId:p.id,quantity:s.quantity}],reason:'公开体验 · 库存补货 '+s.id.slice(0,8),approverId:s.approverId,requestType:'RESTOCK',budget:Number(p.price)*s.quantity},key('request'))
 if(req.lines.length!==1||req.lines[0].sku!==p.sku)throw new Error('返回单据与体验商品不符。');s.request=req;advance(3);notice.value='申请已提交，审批负责人已收到待办。'
}
async function approve(){
 const allowed=['manager','demo','admin','demo_reviewer'];if(!allowed.includes(actor.value))throw new Error('体验审批负责人不属于预设演示角色，请重新开始。')
 const account=props.account.username===actor.value?props.account:await switchTo(actor.value)
 const s=state.value,req=await verifyRequest()
 if(req.status==='APPROVED'||req.status==='ORDERED'||req.status==='RECEIVED'){advance(4);return}
 if(req.status!=='PENDING'||req.approver_id!==account.id)throw new Error('当前审批节点已经变化，请核对并切换到实际负责人。')
 // Bind each approval attempt to the current version; a retry first reads the current state.
 await post('/requests/'+req.id+'/review',{decision:'APPROVED',note:'体验审批：已核对库存缺口、预算和用途',version:req.version},key('approve-'+req.version))
 const updated=await verifyRequest()
 if(updated.status==='APPROVED')advance(4);else if(updated.status!=='PENDING')throw new Error('申请没有进入可继续处理的状态。')
 notice.value=updated.status==='PENDING'?'本级已通过，继续处理下一审批节点。':'审批完成，请切换采购专员下单。'
}
async function order(){
 if(props.account.username!==actor.value)await switchTo(actor.value)
 const req=await verifyRequest();if(!['APPROVED','ORDERED','RECEIVED'].includes(req.status))throw new Error('申请尚未通过审批。')
 const result=await post<{orders:Order[]}>('/requests/'+req.id+'/order')
 if(result.orders.length!==1||result.orders[0].lines.length!==1||result.orders[0].lines[0].sku!==sku.value)throw new Error('返回订单与本次体验商品不符。')
 state.value.order=result.orders[0];await verifyRequest();advance(5);notice.value='采购订单已生成，当前库存尚未增加。'
}
async function receive(){
 if(props.account.username!==actor.value)await switchTo(actor.value)
 const s=state.value,order=await verifyOrder(),remaining=order.lines.filter(l=>l.remaining>0)
 if(remaining.length){
  // Persist the original payload and key before sending; never change a retry's quantity.
  if(s.receiptVersion===undefined){s.receiptVersion=order.version;s.receiptLines=remaining.map(l=>({orderLineId:l.id,quantity:l.remaining}));save()}
  await post('/orders/'+order.id+'/receive',{lines:s.receiptLines,reason:'公开体验 · 主仓收货',warehouseId:1,version:s.receiptVersion},key('receive'))
 }
 const updated=await verifyOrder();const p=await product()
 if(updated.lines.some(l=>l.remaining>0)||!p||p.id!==s.product?.id)throw new Error('尚未确认完整收货，请重新核对。')
 const req=await verifyRequest();if(req.status!=='RECEIVED')throw new Error('订单已收货，但采购申请状态尚未同步，请稍后核对。')
 s.finalStock=p.stock;s.product=p;advance(6);notice.value='已通过真实收货接口验证订单及库存结果。'
}
const actions=[prepare,analyze,submitRequest,approve,order,receive]
function next(){const action=actions[state.value.step];if(action)void perform(action)}
function exploreAnalytics(){void perform(async()=>{await switchTo(props.publicDemo?'demo':'admin');emit('explore','analytics')})}
async function reloadJourney(){
 if(state.value.step===0)return
 const p=await product();if(!p||p.id!==state.value.product?.id)throw new Error('演示数据已定时重置，请点击重新体验。')
}
function restart(){if(busy.value)return;state.value=fresh();save();error.value='';notice.value=''}
onMounted(async()=>{await perform(reloadJourney);ready.value=true})
</script>

<template>
 <div class="journey">
  <header class="journey-hero"><div><span class="journey-kicker"><Sparkles :size="15"/> 轻舟 · 三分钟业务体验</span><h1>从库存预警，到采购入库</h1><p>体验一笔独立模拟商品的真实业务操作，切换员工、审批、采购和仓储角色，不需要注册。</p><div class="journey-tags"><span><CheckCircle2 :size="15"/> 真实业务 API</span><span><ShieldCheck :size="15"/> 演示数据隔离</span><span><Users :size="15"/> 多角色协同</span></div><button v-if="state.step===0" class="btn journey-hero-start" :disabled="busy||!ready" @click="next">开始三分钟体验<ArrowRight :size="17"/></button></div><div class="journey-progress"><span>体验进度</span><strong>{{progress}} / 6</strong><progress :value="progress" max="6" aria-label="体验进度"/></div></header>
  <ol class="journey-steps" aria-label="体验流程"><li v-for="(step,i) in steps" :key="step.name" :class="{active:state.step===i,done:state.step>i}" :aria-current="state.step===i?'step':undefined"><span class="journey-step-icon"><CheckCircle2 v-if="state.step>i" :size="20"/><component v-else :is="step.icon" :size="20"/></span><div><small>步骤 {{i+1}} · {{step.role}}</small><strong>{{step.name}}</strong></div></li></ol>
  <div v-if="error" class="form-error" role="alert">{{error}}<button class="btn compact" :disabled="busy" @click="restart"><RotateCcw :size="14"/>重新体验</button></div>
  <div class="journey-grid">
   <section ref="activePanel" class="panel journey-panel" aria-live="polite">
    <template v-if="current">
     <div class="journey-panel-heading"><div><small>下一步 · {{current.role}}</small><h2>{{current.name}}</h2></div><span class="journey-role"><Users :size="16"/> 当前：{{roleNames[account.role]||account.role}}</span></div>
     <p>{{current.description}}</p><p v-if="account.username!==actor" class="journey-info">执行下一步会切换到 {{current.role}} 的演示账号，所有权限仍由服务端检查。</p>
     <div v-if="state.step===1" class="journey-facts"><div><small>当前库存</small><b>{{state.product?.stock}} 件</b></div><div><small>安全库存</small><b>{{state.product?.min_stock}} 件</b></div></div>
     <div v-if="state.step===2" class="journey-facts"><div><small>建议补货</small><b>{{state.quantity}} 件</b></div><div><small>预计金额</small><b>{{money(Number(state.product?.price||0)*Number(state.quantity||0))}}</b></div></div>
     <p v-if="state.step===2" class="journey-info">依据：实时商品库存、待审批/待下单及在途数据。核验：{{state.verification==='verified'?'已通过':'部分核验'}}。公开演示使用确定性工具结果，不消耗外部模型额度。</p>
     <p v-if="state.request&&state.step===3" class="journey-info">审批负责人：{{state.request.approver_name||'指定负责人'}} · {{state.request.number}}。申请人不能审批自己的申请。</p>
     <p v-if="state.order&&state.step===5" class="journey-info">订单 {{state.order.number}} 已创建 · 确认收货后新增库存，并生成真实出入库流水。</p>
     <button class="btn primary journey-next" :disabled="busy||!ready" @click="next">{{busy?'正在执行，请稍候…':actionLabel}}<ArrowRight v-if="!busy" :size="18"/></button>
    </template>
    <template v-else><span class="journey-success"><CheckCircle2 :size="28"/></span><h2>恭喜，完成采购闭环！</h2><p>本次订单已确认收货，库存已从 {{state.initialStock}} 件更新到 {{state.finalStock}} 件。采购申请、审批、订单及库存记录均由真实业务接口生成。</p><div class="journey-facts"><div><small>体验前库存</small><b>{{state.initialStock}} 件</b></div><div><small>收货后库存</small><b>{{state.finalStock}} 件</b></div></div><button class="btn primary journey-next"  :disabled="busy" @click="exploreAnalytics">切回管理员 · 探索经营分析<ArrowRight :size="18"/></button></template>
    <p v-if="notice" class="inline-success">{{notice}}</p>
   </section>
   <aside class="panel journey-panel journey-summary"><h2>本次体验的业务凭证</h2><div v-if="state.product"><small>商品 / SKU</small><strong>{{state.product.name}}</strong><span>{{state.product.sku}}</span></div><div v-if="state.request"><small>采购申请 · {{statusNames[state.request.status]||state.request.status}}</small><strong>{{state.request.number}}</strong><span>{{money(state.request.amount)}} · {{state.quantity}} 件</span></div><div v-if="state.order"><small>采购订单 · {{statusNames[state.order.fulfillment_status]||state.order.fulfillment_status}}</small><strong>{{state.order.number}}</strong><span>{{state.order.supplier_name}}</span></div><p v-if="!state.product" class="muted">点击开始后，本次体验专属单据将依次显示在这里。</p><p class="journey-info">演示数据库按计划恢复初始状态；重新体验会创建新的模拟场景，不会删除其他访客的单据。</p><button class="btn" :disabled="busy" @click="emit('explore','overview')">自由探索工作台<ArrowRight :size="15"/></button><button class="btn" :disabled="busy" @click="restart"><RotateCcw :size="15"/>重新体验</button></aside>
  </div>
 </div>
</template>

<style scoped>
.journey{display:grid;gap:18px;min-width:0}.journey-hero{display:flex;justify-content:space-between;align-items:center;gap:20px;background:linear-gradient(120deg,#173553,#274e87);color:#fff;padding:clamp(20px,3vw,36px);border-radius:16px}.journey-kicker,.journey-tags span{display:inline-flex;align-items:center;gap:6px}.journey-kicker{color:#b9d3ff;font-size:13px;font-weight:600}.journey-hero h1{font-size:clamp(24px,3vw,36px);margin:12px 0;line-height:1.35}.journey-hero p{color:#e1eaff;line-height:1.7;max-width:55ch;font-size:14px}.journey-tags{display:flex;gap:12px;flex-wrap:wrap;margin-top:18px;font-size:12px;color:#d9e6ff}.journey-progress{min-width:150px;padding:18px;background:#ffffff16;border:1px solid #ffffff28;border-radius:12px;display:grid;gap:10px}.journey-progress strong{font-size:30px}.journey-progress progress{width:100%;accent-color:#8db4ff;height:8px}.journey-steps{display:grid;grid-template-columns:repeat(6,minmax(0,1fr));gap:8px;padding:0;list-style:none;margin:0}.journey-steps li{display:flex;align-items:center;gap:8px;min-width:0;border:1px solid #dae4f1;border-radius:10px;padding:11px 9px;background:#fff;color:#64748b}.journey-steps li.active{border:1px solid #7294ee;background:#eff4ff;color:#2b59ca}.journey-steps li.done{border-color:#cae6d9;color:#207653;background:#f0faf5}.journey-step-icon{display:grid;place-items:center;flex:none;width:32px;height:32px;border-radius:8px;background:#dde8fb}.done .journey-step-icon{background:#d7f1e3}.journey-steps small,.journey-steps strong{display:block;overflow-wrap:anywhere}.journey-steps small{font-size:11px}.journey-steps strong{font-size:13px;font-weight:600;margin-top:4px}.journey-grid{display:grid;grid-template-columns:minmax(0,1.6fr) minmax(0,1fr);gap:16px;align-items:start}.journey-panel{padding:22px;min-width:0}.journey-panel h2{font-size:20px;color:#213b5c;margin:6px 0 12px}.journey-panel p{font-size:14px;line-height:1.7;color:#526981;margin:10px 0}.journey-panel-heading{display:flex;align-items:flex-start;justify-content:space-between;gap:8px;flex-wrap:wrap}.journey-panel-heading small{color:#526e9a;font-weight:600}.journey-role{display:inline-flex;align-items:center;gap:6px;color:#42639b;background:#edf3ff;padding:8px 10px;border-radius:8px;font-size:12px}.journey-info{background:#f1f5fc;border:1px solid #e0e8f5;border-radius:9px;padding:11px 12px}.journey-facts{display:grid;grid-template-columns:1fr 1fr;gap:10px;margin:14px 0}.journey-facts>div{background:#f0f5ff;border-radius:10px;padding:14px}.journey-facts small,.journey-facts b{display:block}.journey-facts small{color:#5b7090}.journey-facts b{font-size:22px;color:#305bb6;margin-top:6px}.journey-next{margin:10px 0;min-height:44px!important}.journey-summary>div{border-bottom:1px solid #e4ebf5;padding:12px 0;display:grid;gap:5px;overflow-wrap:anywhere}.journey-summary small,.journey-summary span{color:#64748b;font-size:12px}.journey-summary strong{font-size:14px;color:#29496f}.journey-summary>.btn{margin:6px 6px 0 0}.journey-success{display:inline-flex;padding:12px;border-radius:50%;background:#d9f3e6;color:#22865f}@media(max-width:1100px){.journey-steps{grid-template-columns:repeat(3,minmax(0,1fr))}}@media(max-width:680px){.journey-hero{flex-direction:column;align-items:stretch}.journey-progress{min-width:0}.journey-steps{grid-template-columns:repeat(2,minmax(0,1fr))}.journey-grid{grid-template-columns:1fr}.journey-panel{padding:16px}.journey-next{width:100%}.journey-tags{gap:8px}}
.journey-hero-start{margin-top:18px;background:#fff;color:#234b89;border-color:#fff;font-size:14px;min-height:44px}.journey-hero-start:hover{background:#eaf2ff;color:#1d427d}
@media(max-width:680px){.journey-hero-start{width:100%}}
</style>

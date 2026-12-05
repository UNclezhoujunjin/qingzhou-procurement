<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {ArrowRight,BookOpen,CheckCircle2,ClipboardList,Package,ShieldCheck,ShoppingCart} from 'lucide-vue-next'
import {api,type Account,type Order,type Product,type PurchaseRequest} from '../api'

type Role='EMPLOYEE'|'MANAGER'|'BUYER'|'WAREHOUSE'
export type TrainingOutcome={kind:'request'|'review'|'order'|'receive';id:string;actor:number;approved?:boolean}
export type TrainingGuide={role:Role;stage:1|2;page:string}
type Lesson={role:Role;username:string;stage:1|2|3;record?:string;number?:string;sku?:string;accountId:number}
const props=defineProps<{account:Account;page:string;modal:string;requestId?:string;orderId?:string;search:string;products:Product[];loaded:boolean;outcome?:TrainingOutcome;publicDemo:boolean;switchRole:(name:string)=>Promise<Account>}>()
const emit=defineEmits<{guide:[value:TrainingGuide|null]}>()
const roles=[
 {role:'EMPLOYEE' as Role,username:'employee',name:'员工',icon:ClipboardList,permission:'提出物资需求、查看自己的申请及审批进度',task:'创建一笔真实的模拟采购申请',target:'requests',after:'采购申请'},
 {role:'MANAGER' as Role,username:'manager',name:'部门主管',icon:ShieldCheck,permission:'处理本部门分配给自己的审批，不审批自己的申请',task:'审批一笔分配给你的待办申请',target:'requests',after:'采购申请'},
 {role:'BUYER' as Role,username:'buyer',name:'采购专员',icon:ShoppingCart,permission:'查看已通过申请、核对供应商并生成采购订单',task:'为一笔已审批申请生成订单',target:'requests',after:'采购订单'},
 {role:'WAREHOUSE' as Role,username:'warehouse',name:'仓库管理员',icon:Package,permission:'登记到货数量、查看分仓库存及库存流水',task:'登记一笔仍有待收数量的订单',target:'orders',after:'库存管理'}
]
const storageKey=computed(()=>props.publicDemo?'qingzhou-public-training-v1':'qingzhou-local-training-v1')
function restore():Lesson|null{try{const s=JSON.parse(sessionStorage.getItem(storageKey.value)||'null');if(s&&roles.some(r=>r.role===s.role&&r.username===s.username)&&[1,2,3].includes(s.stage)&&Number.isInteger(s.accountId))return s}catch{}return null}
const lesson=ref<Lesson|null>(restore()),busy=ref(false),error=ref(''),paused=ref(false),pendingOutcome=ref<TrainingOutcome>()
const selected=computed(()=>roles.find(r=>r.role===lesson.value?.role))
const matching=computed(()=>lesson.value?.accountId===props.account.id&&lesson.value?.role===props.account.role)
const active=computed(()=>!!lesson.value&&matching.value&&!paused.value&&lesson.value.stage!==3)
const target=computed(()=>lesson.value?.stage===2?(lesson.value.role==='BUYER'?'orders':lesson.value.role==='WAREHOUSE'?'inventory':'requests'):selected.value?.target||'')
const instructions=computed(()=>{
 if(lesson.value?.stage===2)return lesson.value.role==='WAREHOUSE'
  ?'关闭收货窗口，前往「库存管理」，搜索下方 SKU 并核对商品现存数量，然后点击验证任务。'
  :'关闭详情窗口，返回指定页面，在搜索框输入下方单号，找到并点击对应商品名称打开单据详情。'
 switch(lesson.value?.role){
 case 'EMPLOYEE':return '从左侧进入「采购申请」，点击新建采购申请；亲自选择商品与数量、填写用途、选择审批负责人，核对金额后提交。'
 case 'MANAGER':return '进入「采购申请」，选择待审批状态，在分配给你的申请上点击审批。核对申请人、金额与用途，选择通过并填写意见后提交。'
 case 'BUYER':return '进入「采购申请」，点击「待下单」筛选已审批申请，点击商品名查看详情及供应商、采购数量和金额；核对后点击生成采购订单。'
 case 'WAREHOUSE':return '进入「采购订单」，查看「待收货」或「部分收货」，选择仍需收货的订单，点击分批收货。核对待收数量、选择实际仓库，填写本次实际收货数量（可分批）并确认。'
 default:return ''
 }
})
function save(){try{sessionStorage.setItem(storageKey.value,JSON.stringify(lesson.value))}catch{}}
watch(lesson,save,{deep:true})
watch([active,target,lesson],()=>emit('guide',active.value?{role:lesson.value!.role,stage:lesson.value!.stage as 1|2,page:target.value}:null),{deep:true,immediate:true})
async function start(role:typeof roles[number]){
 if(busy.value||props.page!=='guided')return
 busy.value=true;error.value=''
 try{const account=await props.switchRole(role.username);if(account.username!==role.username||account.role!==role.role)throw new Error('角色切换失败，请重新选择。')
  lesson.value={role:role.role,username:role.username,stage:1,accountId:account.id};paused.value=false;pendingOutcome.value=undefined
 }catch(e){error.value=(e as Error).message}finally{busy.value=false}
}
function pause(){paused.value=true;emit('guide',null)}
function reset(){lesson.value=null;paused.value=false;error.value='';pendingOutcome.value=undefined;save()}
async function checkOutcome(event:TrainingOutcome|undefined){
 const s=lesson.value;if(!active.value||!s||s.stage!==1||!event||event.actor!==s.accountId)return
 const expected={EMPLOYEE:'request',MANAGER:'review',BUYER:'order',WAREHOUSE:'receive'}[s.role]
 if(event.kind!==expected||(event.kind==='review'&&!event.approved))return
 pendingOutcome.value=event
 // Read the resulting record with the current role; only a successful real business action can advance.
 try{
  if(event.kind==='order'||event.kind==='receive'){
   const order=await api<Order>('/orders/'+encodeURIComponent(event.id))
   if(!order.lines.length||(event.kind==='receive'&&!order.lines.some(l=>l.received_quantity>0)))return
   if(lesson.value!==s||!active.value)return
   s.record=order.id;s.number=order.number;s.sku=order.lines.find(l=>l.received_quantity>0)?.sku||order.lines[0].sku
  }else{
   const request=await api<PurchaseRequest>('/requests/'+encodeURIComponent(event.id))
   if(event.kind==='request'&&request.applicant_id!==s.accountId)return
   if(lesson.value!==s||!active.value)return
   s.record=request.id;s.number=request.number;s.sku=request.lines[0]?.sku
  }
  s.stage=2;error.value='';pendingOutcome.value=undefined
 }catch(e){error.value='操作已完成，但暂时无法读取教学凭证：'+(e as Error).message}
}
watch(()=>props.outcome,event=>void checkOutcome(event))
const practiceReady=computed(()=>{
 const s=lesson.value
 if(!active.value||s?.stage!==2||props.page!==target.value)return false
 if(s.role==='WAREHOUSE')return props.loaded&&!!s.sku&&props.search.trim().toLowerCase()===s.sku.toLowerCase()&&props.products.some(p=>p.sku===s.sku)
 return s.role==='BUYER'?props.modal==='orderDetail'&&props.orderId===s.record:props.modal==='detail'&&props.requestId===s.record
})
watch(practiceReady,ready=>{if(ready&&lesson.value?.role!=='WAREHOUSE')completePractice()})
async function completePractice(){
 const s=lesson.value;if(!s||!practiceReady.value||busy.value)return
 busy.value=true;error.value=''
 try{
  if(s.role==='WAREHOUSE'){const rows=await api<Product[]>('/products');if(!rows.some(p=>p.sku===s.sku))throw new Error('商品已不存在，请重新开始教学。')}
  else await api((s.role==='BUYER'?'/orders/':'/requests/')+encodeURIComponent(s.record!))
  if(lesson.value===s&&active.value)s.stage=3
 }catch(e){error.value=(e as Error).message}finally{busy.value=false}
}
</script>

<template>
 <section v-if="page==='guided'" class="training-home panel">
  <div class="training-heading"><BookOpen :size="25"/><div><h2>新手教学 · 亲手完成业务</h2><p>5–10 分钟 · 选择一个角色，通过真实页面学习操作。不会代填表单、自动审批或收货。</p></div></div>
  <div class="training-roles"><button v-for="role in roles" :key="role.role" class="training-role-card" :disabled="busy" @click="start(role)"><component :is="role.icon" :size="23"/><strong>{{role.name}}</strong><small>{{role.permission}}</small><span>{{role.task}} <ArrowRight :size="15"/></span></button></div>
  <p class="form-hint">点击角色卡片即确认切换演示账号。主管、采购和仓管使用当前模拟数据库中可处理的单据；若已被其他访客处理，请等待数据重置或先由其他角色创建一笔模拟业务。演示数据不会进入正式工作空间。</p>
  <p v-if="lesson&&!matching" class="form-hint">当前角色与上次课程不同，请重新选择角色开始。</p>
 </section>
 <section v-if="lesson&&matching&&!paused" class="training-coach panel" aria-live="polite">
  <template v-if="lesson.stage!==3">
   <div class="training-coach-head"><span><BookOpen :size="17"/> {{selected?.name}}教学 · {{lesson.stage}} / 2</span><button class="btn compact" @click="pause">暂停引导</button></div>
   <h3>{{lesson.stage===1?selected?.task:'独立练习 · 不看演示，自己找单据'}}</h3>
   <p>{{instructions}}</p><p v-if="lesson.stage===2" class="training-certificate">请核对：{{lesson.role==='WAREHOUSE'?lesson.sku:lesson.number}}</p>
   <button v-if="lesson.stage===2&&lesson.role==='WAREHOUSE'" class="btn primary compact" :disabled="busy||!practiceReady" @click="completePractice">验证库存任务</button>
   <small v-else>{{lesson.stage===1?'操作成功后自动验证真实单据。':'成功打开对应详情后自动验证。'}}</small>
  </template>
  <template v-else><div class="training-coach-head"><span><CheckCircle2 :size="19"/> {{selected?.name}}教学完成</span><button class="btn compact" @click="reset">完成并关闭</button></div><p>你已亲自完成业务操作和独立查找任务。业务凭证：{{lesson.number}}。可以返回「产品体验」选择其他角色继续学习。</p></template>
 </section>
 <div v-if="lesson&&matching&&paused" class="training-paused"><button class="btn compact" @click="paused=false"><BookOpen :size="16"/>继续新手教学</button><button class="btn compact" @click="reset">结束教学</button></div>
 <p v-if="error" class="form-error" role="alert">{{error}} <button v-if="pendingOutcome&&active" class="btn compact" @click="checkOutcome(pendingOutcome)">重试读取凭证</button><button v-else-if="practiceReady" class="btn compact" @click="completePractice">重新验证</button></p>
</template>

<style scoped>
.training-home{padding:23px;display:grid;gap:15px}.training-heading{display:flex;gap:12px;color:#3159c1;align-items:flex-start}.training-heading h2{margin:0 0 6px;color:#213b5c;font-size:21px}.training-heading p,.training-coach p{margin:0;line-height:1.65;color:#526981}.training-roles{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}.training-role-card{display:flex;flex-direction:column;align-items:flex-start;gap:10px;text-align:left;padding:16px;border:1px solid #d9e4f4;border-radius:12px;background:#f8faff;cursor:pointer;color:#3159c1}.training-role-card:hover{border-color:#92adf1;background:#eef4ff}.training-role-card strong{font-size:17px;color:#213b5c}.training-role-card small{font-size:13px;line-height:1.5;color:#60758f}.training-role-card span{display:flex;gap:5px;align-items:center;margin-top:auto;font-size:13px;font-weight:600}.training-coach{padding:14px 18px;margin:12px 0;border:1px solid #a4bbf5;background:#f3f7ff;display:grid;gap:8px}.training-coach-head{display:flex;align-items:center;justify-content:space-between;gap:8px;color:#3159c1;font-weight:600}.training-coach-head span{display:flex;align-items:center;gap:6px}.training-coach h3{font-size:17px;margin:0;color:#213b5c}.training-coach small{color:#60758f}.training-certificate{font-weight:600;overflow-wrap:anywhere}.training-coach .btn.primary{justify-self:start}.training-paused{display:flex;gap:8px;margin:10px 0}@media(max-width:1050px){.training-roles{grid-template-columns:repeat(2,minmax(0,1fr))}}@media(max-width:540px){.training-roles{grid-template-columns:1fr}.training-home{padding:15px}.training-coach{padding:12px}}
</style>

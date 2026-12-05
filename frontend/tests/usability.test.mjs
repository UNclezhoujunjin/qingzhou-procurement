import test from 'node:test'
import assert from 'node:assert/strict'
import {readFile} from 'node:fs/promises'
import {parse,compileScript} from '@vue/compiler-sfc'
import ts from 'typescript'
import {createRenderer,nextTick} from 'vue'

// Mount actual component setup code with Vue's renderer; no browser or live API is used.
const url=code=>'data:text/javascript;base64,'+Buffer.from(code).toString('base64')
const mockUrl=url(`export class ApiError extends Error {constructor(status){super('记录已更新');this.status=status}}
export const api=(...a)=>globalThis.componentApi(...a);
export const post=(...a)=>globalThis.componentPost(...a);
export const put=(...a)=>globalThis.componentPut(...a);
export const requestTypeLabel=value=>value||'历史未分类';
export const csrf=async()=>{};`)
const {ApiError}=await import(mockUrl)
const renderer=createRenderer({
 insert(){},remove(){},patchProp(){},createElement:()=>({}),createText:()=>({}),createComment:()=>({}),
 setText(){},setElementText(){},parentNode:()=>null,nextSibling:()=>null
})
const settle=async()=>{await new Promise(resolve=>setImmediate(resolve));await nextTick()}
async function mount(name,props={}){
 const source=await readFile(new URL(`../src/components/${name}.vue`,import.meta.url),'utf8')
 const {descriptor}=parse(source)
 const script=compileScript(descriptor,{id:name}).content
 let code=ts.transpileModule(script,{compilerOptions:{module:ts.ModuleKind.ES2022,target:ts.ScriptTarget.ES2022}}).outputText
 code=code.replace(/from ['"]vue['"]/g,`from '${import.meta.resolve('vue')}'`)
  .replace(/from ['"]lucide-vue-next['"]/g,`from '${import.meta.resolve('lucide-vue-next')}'`)
  .replace(/from ['"]\.\.\/api['"]/g,`from '${mockUrl}'`)
  .replace(/from ['"][^'"]+\.vue['"]/g,`from '${url('export default {}')}'`)
 const component=(await import(url(code))).default
 component.render=()=>null
 const app=renderer.createApp(component,props),vm=app.mount({})
 await settle()
 return {state:vm.$.setupState,props:vm.$.props,unmount:()=>app.unmount()}
}
test('workspace navigation groups available items, keeps the active group expanded and preserves badges',async()=>{
 const icon={render:()=>null}
 const items=[{id:'requests',name:'采购申请',group:'采购协同',icon},{id:'orders',name:'采购订单',group:'采购协同',icon},{id:'products',name:'商品',group:'基础资料',icon},{id:'notifications',name:'通知',group:'工作空间',icon}]
 const {state:s,unmount}=await mount('WorkspaceNavigation',{items,active:'requests',unread:3,pending:2})
 assert.deepEqual(s.groups.map(g=>g.name),['采购协同','基础资料','工作空间'])
 const [procurement,catalog]=s.groups
 assert.equal(s.expanded(procurement),true);s.toggle(procurement);assert.equal(s.expanded(procurement),true)
 assert.equal(s.expanded(catalog),false);s.toggle(catalog);assert.equal(s.expanded(catalog),true)
 assert.equal(s.badge('requests'),2);assert.equal(s.badge('notifications'),3);assert.equal(s.badge('orders'),0)
 unmount()
})
test('related orders prioritize outstanding receipts and expose receiving only with permission',async()=>{
 const records=[{id:'done',lifecycle_state:'ACTIVE',lines:[{quantity:4,net_received:4,remaining:0}]},{id:'closed',lifecycle_state:'CANCELLED',lines:[{quantity:4,net_received:0,remaining:4}]},{id:'pending',lifecycle_state:'ACTIVE',lines:[{quantity:4,net_received:1,remaining:3}]}]
 globalThis.componentApi=async()=>records
 const {state:s,props,unmount}=await mount('RelatedOrders',{requestId:'r1',canOpen:true,canReceive:true,statuses:{}})
 assert.equal(s.pendingOrders,1);assert.equal(s.ordered[0].id,'pending')
 assert.equal(s.percent(records[2].lines[0]),25);assert.equal(s.canRegister(records[2]),true);assert.equal(s.canRegister(records[0]),false);assert.equal(s.canRegister(records[1]),false)
 props.canReceive=false;await settle();assert.equal(s.canRegister(records[2]),false)
 unmount()
})
test('procurement task requires explicit confirmation and resumes from saved task',async()=>{
 const task={id:'t1',state:'PLANNED',version:0,budget:500,days:7,plan:{rows:[{productId:1,quantity:2}],spent:100}}
 const calls=[]
 globalThis.componentApi=async path=>path.endsWith('/approvers')?{items:[{id:3,username:'manager'}]}:path.endsWith('/t1')?task:[task]
 globalThis.componentPost=async(path,body)=>{calls.push({path,body});if(path.endsWith('/compare'))return {...task,state:'COMPARED',version:1};return {...task,state:'SUBMITTED',version:2,request:{id:'r1',number:'PR-1',status:'PENDING'}}}
 const {state:s,unmount}=await mount('ProcurementTask',{account:{id:1,role:'ADMIN',username:'admin'}})
 await s.load('t1');assert.equal(s.task.state,'PLANNED')
 await s.compare();assert.equal(s.task.state,'COMPARED')
 s.approver=3;s.reason='核对库存';await s.submit();assert.equal(calls.length,1)
 s.confirmed=true;await s.submit();assert.equal(calls.length,2);assert.equal(s.task.request.id,'r1');assert.equal(s.confirmed,false)
 unmount()
})
test('finance detail opens independently of the list and protects unfinished entries',async()=>{
 const record={id:'o1',number:'PO-1',supplier_name:'供应商',status:'UNRECONCILED',net_amount:125,paid:0,invoiced:0,lines:[],invoices:[],payments:[]}
 globalThis.componentApi=async path=>path.startsWith('/finance?q=')?{items:[record],total:1,page:1,size:20,metrics:{total:1},suppliers:[]}:record
 const previousWindow=globalThis.window
 let confirmed=false
 globalThis.window={confirm:()=>confirmed}
 const {state:s,unmount}=await mount('ProcurementFinance',{canPay:true})
 try{
  s.q='PO-1';await s.openOrder('o1')
  assert.equal(s.activeOrder,'o1');assert.equal(s.detail.id,'o1');assert.equal(s.rows.length,1)
  s.note='未保存的对账说明'
  assert.equal(s.close(),false);assert.equal(s.activeOrder,'o1');assert.equal(s.note,'未保存的对账说明')
  confirmed=true;assert.equal(s.close(),true);assert.equal(s.activeOrder,'');assert.equal(s.detail,undefined);assert.equal(s.q,'PO-1')
  await s.openOrder('o1');assert.equal(s.note,'');assert.equal(s.detail.id,'o1')
 }finally{unmount();if(previousWindow===undefined)delete globalThis.window;else globalThis.window=previousWindow}
})
test('finance dashboard requests server filters and adjustment limits retain original documents',async()=>{
 const record={id:'o1',number:'PO-1',status:'EXCEPTION',net_amount:80,paid:100,invoiced:100,remaining:-20,version:2,lines:[],invoices:[{id:'i1',invoice_number:'INV',amount:100,available:100}],payments:[{id:'p1',reference:'PAY',amount:100,available:80}],adjustments:[]}
 const paths=[],writes=[]
 globalThis.componentApi=async path=>{paths.push(path);return path.startsWith('/finance?')?{items:[record],total:42,page:1,size:20,metrics:{total:42,outstanding:130,exceptions:5},suppliers:[{id:1,name:'供应商'}]}:record}
 globalThis.componentPost=async(path,body)=>{writes.push({path,body});return {...record,paid:80,adjustments:[{id:'a1',amount:20}]}}
 const {state:s,unmount}=await mount('ProcurementFinance',{canPay:true})
 try{
  assert.equal(s.pageCount,3);s.supplierId=1;s.statusFilter='EXCEPTION';s.from='2026-01-01';s.to='2026-01-31';await s.search()
  const query=new URLSearchParams(paths.filter(p=>p.startsWith('/finance?')).at(-1).split('?')[1]);assert.equal(query.get('supplierId'),'1');assert.equal(query.get('status'),'EXCEPTION');assert.equal(query.get('from'),'2026-01-01')
  s.changePage(2);await settle();assert.match(paths.filter(p=>p.startsWith('/finance?')).at(-1),/page=2/)
  await s.openOrder('o1');s.adjustment.kind='REFUND';s.adjustment.sourceId='p1';s.adjustment.reference='REF';s.adjustment.reason='退货';s.adjustment.amount=21
  assert.equal(s.adjustmentLimit,20);await s.adjust();assert.equal(writes.length,0)
  s.adjustment.amount=20;await s.adjust();assert.equal(writes.length,1);assert.equal(writes[0].body.sourceId,'p1');assert.equal(s.detail.adjustments.length,1);assert.equal(s.detail.payments[0].amount,100)
 }finally{unmount()}
})
test('payment request uses reserved available balance and confirmation targets approval endpoint; reports preserve filters',async()=>{
 const base={id:'o1',number:'PO-1',status:'UNPAID',version:2,net_amount:100,invoiced:100,paid:0,reserved_payment:30,lines:[],invoices:[],payments:[],adjustments:[],payment_requests:[]}
 const paths=[],writes=[]
 globalThis.componentApi=async path=>{paths.push(path);if(path.startsWith('/finance?'))return {items:[base],total:1,page:1,size:20,metrics:{total:1},suppliers:[{id:1,name:'供应商'}]};if(path.endsWith('/payment-reviewers'))return [{id:2,display_name:'审核人',role:'ADMIN'}];if(path.endsWith('/payment-requests'))return [];if(path.includes('supplier-statement'))return {month:'2026-01',items:[],scope:'月度'};if(path.includes('/aging'))return {asOf:'2026-01-01',buckets:{未设账期:100},orderCount:1,scope:'当前'};return base}
 globalThis.componentPost=async(path,body)=>{writes.push({path,body});return {...base,payment_requests:[{id:'p1',version:1,amount:70,applicant_id:1,reviewer_id:2,state:'APPROVED'}]}}
 const {state:s,unmount}=await mount('ProcurementFinance',{canPay:true,accountId:1})
 try{
  await s.openOrder('o1');assert.equal(s.maxPayment,70);s.paymentDraft={amount:71,reviewerId:2,reason:'货款'};await s.requestPayment();assert.equal(writes.length,0)
  s.paymentDraft.amount=70;await s.requestPayment();assert.equal(writes[0].path,'/finance/o1/payment-requests')
  s.choosePayment(s.detail.payment_requests[0],'confirm');s.paymentAction.reference='PAY-1';await s.executePayment()
  assert.equal(writes[1].path,'/finance/o1/payment-requests/p1/confirm');assert.equal(writes[1].body.version,1)
  s.close();s.statementMonth='2026-01';s.statementSupplier=1;await s.loadStatement();assert.match(paths.at(-1),/month=2026-01&supplierId=1/)
  s.from='2026-01-01';s.statusFilter='UNPAID';await s.loadAging();assert.match(paths.at(-1),/status=UNPAID/);assert.match(paths.at(-1),/from=2026-01-01/)
 }finally{unmount()}
})
test('notification mutations ignore double clicks and refresh after marking all read',async()=>{
 let unread=21,writes=0,finish
 globalThis.componentApi=async()=>({items:[],total:unread,unread,page:unread?2:1,size:20})
 globalThis.componentPost=()=>{writes++;return new Promise(resolve=>{finish=()=>{unread=0;resolve()}})}
 const {state:s,unmount}=await mount('NotificationCenter')
 const operation=s.readAll();await s.readAll()
 assert.equal(writes,1);assert.equal(s.busy,true)
 finish();await operation;await settle()
 assert.equal(s.result.unread,0);assert.equal(s.page,1);assert.equal(s.busy,false)
 unmount()
})
test('profile load failure can retry and version conflict preserves typed input',async()=>{
 let fail=true
 globalThis.componentApi=async()=>{if(fail)throw new Error('网络中断');return {display_name:'旧姓名',email:'',phone:'',version:2}}
 globalThis.componentPut=async()=>{throw new ApiError(409)}
 const {state:s,unmount}=await mount('PersonalCenter')
 assert.equal(s.profile,null);assert.equal(s.error,'网络中断')
 fail=false;await s.load();s.name='我正在编辑的姓名';await s.save()
 assert.equal(s.conflict,true)
 await s.load(true)
 assert.equal(s.name,'我正在编辑的姓名');assert.equal(s.profile.version,2);assert.equal(s.conflict,false)
 unmount()
})
test('stocktake refresh keeps physical count and subsequent selection uses fresh snapshot',async()=>{
 const old={id:1,stock:5,stock_version:1},latest={id:1,stock:12,warehouse_quantity:8,stock_version:2}
 globalThis.componentApi=async path=>path==='/warehouses/1/stock'?[latest]:[]
 const {state:s,unmount}=await mount('StockTools',{products:[old]})
 s.add();s.countLines[0].countedQuantity=4
 await s.reloadCountSnapshot()
 assert.equal(s.countLines[0].expected,8);assert.equal(s.countLines[0].stockVersion,2)
 assert.equal(s.countLines[0].countedQuantity,4)
 s.select(0)
 assert.equal(s.countLines[0].expected,8);assert.equal(s.countLines[0].stockVersion,2)
 s.quantity=9;s.rotateReturnKey();assert.equal(s.quantity,1)
 unmount()
})
test('warehouse preview uses source and destination quantities, not global stock',async()=>{
 globalThis.componentApi=async path=>path==='/warehouses'?[{id:1,name:'主仓'},{id:2,name:'分仓'}]:path==='/warehouses/1/stock'?[{id:7,name:'纸',sku:'P',stock:14,warehouse_quantity:10}]:path==='/warehouses/2/stock'?[{id:7,name:'纸',sku:'P',stock:14,warehouse_quantity:4}]:[]
 const {state:s,unmount}=await mount('WarehouseManagement',{canCreate:true,canTransfer:true,canHistory:true,initialProduct:7})
 assert.equal(s.form.productId,7);assert.equal(s.available,10);assert.equal(s.targetQuantity,4)
 s.form.quantity=11;assert.equal(s.previewValid,false)
 s.form.quantity=3;assert.equal(s.previewValid,true)
 unmount()
})
test('agent conversation resumes the previous query and demo history stays in the tab',async()=>{
 const memory=new Map()
 globalThis.sessionStorage={getItem:k=>memory.get(k)||null,setItem:(k,v)=>memory.set(k,v)}
 globalThis.componentApi=async()=>({cap:5000})
 let sent=[]
 globalThis.componentPost=async(path,body)=>{sent.push({path,body});return {status:'ready',results:[{tool:'requests',filter:{tool:'requests',query:'办公纸',status:'',days:30}}]}}
 const {state:s,unmount}=await mount('InventoryAgent',{canDraft:true,scope:'test-demo',publicDemo:true})
 await s.ask('查询办公纸采购记录')
 assert.equal(s.history.length,1);assert.equal(s.saved,true)
 const old=s.conversationId;s.clearConversation()
 assert.equal(s.turns.length,0)
 await s.loadConversation(old)
 assert.equal(s.turns.length,1);assert.equal(s.context.query,'办公纸')
 await s.ask('这批总金额是多少')
 assert.equal(sent[1].body.context.query,'办公纸');assert.equal(s.turns.length,2)
 assert.ok(sent.every(x=>x.path==='/inventory/agent'))
 unmount();delete globalThis.sessionStorage
})
test('agent accepts a follow-up before history finishes saving and orders the snapshots',async()=>{
 globalThis.componentApi=async path=>path==='/budget-policy'?{cap:5000}:[]
 let sent=0,finish
 const saved=[]
 globalThis.componentPost=async()=>{sent++;return {status:'ready',results:[]}}
 globalThis.componentPut=async(path,body)=>{saved.push(body.turns.length);if(saved.length===1)await new Promise(resolve=>{finish=resolve});return {id:path}}
 const {state:s,unmount}=await mount('InventoryAgent',{canDraft:true,scope:'test-account',publicDemo:false})
 s.toolsOpen=true
 let first=s.ask('第一个问题');await settle()
 assert.equal(s.busy,false);assert.equal(s.pendingSaves,1);assert.equal(s.toolsOpen,false)
 let second=s.ask('追问');await settle()
 assert.equal(sent,2);assert.deepEqual(saved,[1])
 finish();await Promise.all([first,second])
 assert.deepEqual(saved,[1,2]);assert.equal(s.pendingSaves,0);assert.equal(s.saved,true)
 unmount()
})
test('agent switches modes and allows extra time for deep verification',async()=>{
 globalThis.componentApi=async()=>({cap:5000})
 const calls=[]
 globalThis.componentPost=async(path,body,key,timeout)=>{calls.push({body,timeout});return {status:'ready',mode:body.mode,results:[],verification:{status:'verified',checks:[]}}}
 const {state:s,unmount}=await mount('InventoryAgent',{canDraft:true})
 await s.ask('库存')
 s.mode='deep'
 await s.ask('分析库存与采购')
 assert.equal(calls[0].body.mode,'fast')
 assert.equal(calls[0].timeout,20000)
 assert.equal(calls[1].body.mode,'deep')
 assert.equal(calls[1].timeout,55000)
 assert.equal(s.turns[1].answer.verification.status,'verified')
 unmount()
})
test('agent tool panel separates shortcuts and planning and closes after a selection',async()=>{
 globalThis.componentApi=async()=>({cap:5000})
 const calls=[]
 globalThis.componentPost=async(path,body)=>{calls.push({path,body});return {status:'ready',results:[]}}
 const {state:s,unmount}=await mount('InventoryAgent',{canDraft:true})
 s.toggleTools()
 assert.equal(s.toolsOpen,true)
 assert.equal(s.toolPanelMode,'shortcuts')
 assert.equal(s.toolGroups.flatMap(group=>group.items).length,11)
 s.toolPanelMode='plan'
 s.closeTools()
 s.toggleTools()
 assert.equal(s.toolPanelMode,'shortcuts')
 s.mode='deep'
 const item=s.toolGroups.flatMap(group=>group.items).find(item=>item.tool==='requests')
 s.runShortcut(item)
 await settle()
 assert.equal(s.toolsOpen,false)
 assert.equal(calls[0].body.tool,'requests')
 assert.equal(calls[0].body.mode,'deep')
 assert.equal(calls[0].body.question,'查看近30天采购申请')
 unmount()
})
test('analytics applies filters and sends only the displayed scope to AI analysis',async()=>{
 const paths=[],posts=[]
 globalThis.componentApi=async path=>{paths.push(path);const q=new URLSearchParams(path.split('?')[1]);return {from:q.get('from')||'2026-10-01',to:q.get('to')||'2026-10-31',department:q.get('department')||'',warehouseId:Number(q.get('warehouseId')||0),departments:['产品研发部'],warehouses:[{id:1,name:'主仓库'}],recommendations:[{id:'review',text:'复核'}]}}
 globalThis.componentPost=async(path,body)=>{posts.push({path,body});return {status:'system',recommendations:['复核']}}
 const {state:s,unmount}=await mount('BusinessAnalytics')
 s.filter.department='产品研发部';s.filter.warehouseId=1;await s.load()
 assert.match(paths[1],/warehouseId=1/)
 s.filter.department=''
 await s.analyze()
 assert.equal(posts[0].body.department,'产品研发部')
 assert.equal(posts[0].body.warehouseId,1)
 assert.equal(s.analysis.status,'system')
 unmount()
})
test('status summary computes scoped distribution and handles empty data',async()=>{
 const {state:s,unmount}=await mount('StatusSummary',{kind:'requests',counts:[{status:'PENDING',total:3},{status:'RECEIVED',total:1}],selected:'ALL'})
 assert.equal(s.total,4)
 assert.equal(s.rows.find(r=>r.status==='PENDING').total,3)
 assert.equal(s.proportion(3),75)
 unmount()
 const empty=await mount('StatusSummary',{kind:'orders',counts:[],selected:'ALL'})
 assert.equal(empty.state.total,0)
 assert.equal(empty.state.proportion(0),0)
 empty.unmount()
})
test('guided demo advances only after real endpoint results and retains stable retry keys',async()=>{
 const memory=new Map()
 globalThis.sessionStorage={getItem:k=>memory.get(k)||null,setItem:(k,v)=>memory.set(k,v)}
 const account={id:1,username:'demo',role:'ADMIN',department:'管理中心',name:'演示'}
 const roles={employee:{id:2,role:'EMPLOYEE'},manager:{id:3,role:'MANAGER'},buyer:{id:4,role:'BUYER'},warehouse:{id:5,role:'WAREHOUSE'}}
 const switches=[],calls=[];let item,request,order,failed=false
 globalThis.componentApi=async path=>{
  if(path==='/products')return item?[item]:[]
  if(path==='/suppliers')return [{id:1}]
  if(path==='/requests/approvers')return {items:[{id:3,username:'manager',role:'MANAGER'}]}
  if(path==='/requests/r1')return {...request}
  if(path==='/orders/o1')return {...order}
  throw new Error(path)
 }
 globalThis.componentPost=async(path,body,key)=>{
  calls.push({path,body,key,role:account.role})
  if(path==='/products'){item={id:101,sku:body.sku,name:body.name,stock:0,min_stock:8,enabled:true,price:25};return {}}
  if(path==='/inventory/agent')return {results:[{tool:'inspect',product:item,facts:{suggested:8}}],verification:{status:'verified'}}
  if(path==='/requests'){
   request={id:'r1',number:'PR-DEMO',lifecycle_state:'ACTIVE',status:'PENDING',approver_username:'manager',approver_id:3,lines:[{sku:item.sku}],version:0,amount:200}
   if(!failed){failed=true;throw new Error('模拟响应中断')}
   return request
  }
  if(path==='/requests/r1/review'){request.status='APPROVED';request.version=1;return {}}
  if(path==='/requests/r1/order'){request.status='ORDERED';order={id:'o1',number:'PO-DEMO',request_id:'r1',lifecycle_state:'ACTIVE',fulfillment_status:'OPEN',version:0,lines:[{id:'line1',sku:item.sku,remaining:8}]};return {orders:[order]}}
  if(path==='/orders/o1/receive'){request.status='RECEIVED';order.fulfillment_status='RECEIVED';order.lines[0].remaining=0;item.stock=8;return {}}
  throw new Error(path)
 }
 const {state:s,unmount}=await mount('DemoJourney',{account,publicDemo:true,switchRole:async name=>{switches.push(name);Object.assign(account,roles[name],{username:name});return {...account}}})
 for(let i=0;i<3;i++){s.next();await settle()}
 assert.equal(s.state.step,2);assert.match(s.error,/模拟响应中断/)
 s.next();await settle();assert.equal(s.state.step,3)
 assert.equal(calls.filter(c=>c.path==='/requests')[0].key,calls.filter(c=>c.path==='/requests')[1].key)
 for(let i=0;i<3;i++){s.next();await settle()}
 assert.equal(s.state.step,6);assert.equal(s.state.finalStock,8);assert.equal(s.state.request.status,'RECEIVED')
 assert.deepEqual(switches,['employee','manager','buyer','warehouse'])
 assert.equal(calls.find(c=>c.path.endsWith('/review')).role,'MANAGER')
 assert.equal(calls.find(c=>c.path.endsWith('/receive')).role,'WAREHOUSE')
 unmount();delete globalThis.sessionStorage
})
test('newcomer lessons require user actions in the real workspace and independently verify the resulting records',async()=>{
 const cases=[
  {role:'EMPLOYEE',username:'employee',kind:'request',target:'requests',practice:'requests'},
  {role:'MANAGER',username:'manager',kind:'review',target:'requests',practice:'requests'},
  {role:'BUYER',username:'buyer',kind:'order',target:'requests',practice:'orders'},
  {role:'WAREHOUSE',username:'warehouse',kind:'receive',target:'orders',practice:'inventory'}
 ]
 for(const c of cases){
  const memory=new Map(),reads=[],switches=[]
  globalThis.sessionStorage={getItem:k=>memory.get(k)||null,setItem:(k,v)=>memory.set(k,v)}
  const account={id:2,username:c.username,role:c.role,department:'产品研发部',name:'演示'}
  globalThis.componentPost=async()=>{throw new Error('教学组件不得代替用户写入业务数据')}
  globalThis.componentApi=async path=>{
   reads.push(path)
   if(path==='/products')return [{sku:'OF-001'}]
   if(path==='/requests/r1')return {id:'r1',number:'PR-001',applicant_id:2,lines:[{sku:'OF-001'}]}
   if(path==='/orders/o1')return {id:'o1',number:'PO-001',lines:[{sku:'OF-001',received_quantity:2}]}
   throw new Error(path)
  }
  const {state:s,props,unmount}=await mount('DemoTraining',{account,page:'guided',modal:'',search:'',products:[],loaded:false,publicDemo:true,switchRole:async name=>{switches.push(name);return account}})
  await s.start(s.roles.find(r=>r.role===c.role));await settle()
  assert.equal(s.lesson.stage,1);assert.deepEqual(switches,[c.username]);assert.equal(reads.length,0)
  props.page=c.target;await settle();assert.equal(s.lesson.stage,1)
  const id=c.kind==='order'||c.kind==='receive'?'o1':'r1'
  props.outcome={kind:c.kind,id,actor:99,approved:true};await settle();assert.equal(s.lesson.stage,1)
  if(c.kind==='review'){props.outcome={kind:c.kind,id,actor:2,approved:false};await settle();assert.equal(s.lesson.stage,1)}
  props.outcome={kind:c.kind,id,actor:2,approved:true};await settle()
  assert.equal(s.lesson.stage,2);assert.equal(s.lesson.record,id);assert.equal(reads.length,1)
  props.page=c.practice;await settle()
  if(c.role==='WAREHOUSE'){
   props.search='wrong';props.products=[{sku:'OF-001'}];props.loaded=true;await settle();assert.equal(s.practiceReady,false)
   props.search='OF-001';await settle();assert.equal(s.practiceReady,true);await s.completePractice();await settle()
  }else{
   props.modal=c.role==='BUYER'?'orderDetail':'detail'
   if(c.role==='BUYER')props.orderId='wrong';else props.requestId='wrong'
   await settle();assert.equal(s.lesson.stage,2)
   if(c.role==='BUYER')props.orderId=id;else props.requestId=id
   await settle()
  }
  assert.equal(s.lesson.stage,3);assert.equal(reads.length,2)
  unmount();delete globalThis.sessionStorage
 }
})

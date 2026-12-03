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
 return {state:vm.$.setupState,unmount:()=>app.unmount()}
}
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

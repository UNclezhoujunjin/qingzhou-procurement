<script setup lang="ts">
import {onMounted,ref} from 'vue'
import {api,post,put,type Product,type Supplier,type SupplierQuote,type QuoteComparison as Comparison} from '../api'
import QuoteComparison from './QuoteComparison.vue'
const products=ref<Product[]>([]),suppliers=ref<Supplier[]>([]),records=ref<SupplierQuote[]>([]),comparison=ref<Comparison>()
const productId=ref(0),quantity=ref(1),days=ref(90),busy=ref(false),error=ref(''),message=ref('')
const today=()=>{const parts=new Intl.DateTimeFormat('en-CA',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit'}).formatToParts(new Date());return ['year','month','day'].map(k=>parts.find(p=>p.type===k)?.value).join('-')}
const form=ref({supplierId:0,unitPrice:1,minQuantity:1,leadDays:7,validFrom:today(),validUntil:today(),note:''})
const money=(n:number)=>new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'}).format(n)
async function refresh(){if(!productId.value)return;busy.value=true;error.value='';comparison.value=undefined;records.value=[];try{const [a,b]=await Promise.all([api<Comparison>('/quotes/compare?productId='+productId.value+'&quantity='+quantity.value+'&days='+days.value),api<SupplierQuote[]>('/quotes?productId='+productId.value)]);comparison.value=a;records.value=b}catch(e){error.value=(e as Error).message}finally{busy.value=false}}
async function init(){busy.value=true;try{[products.value,suppliers.value]=await Promise.all([api<Product[]>('/products'),api<Supplier[]>('/suppliers')]);productId.value=products.value.find(p=>p.enabled)?.id??0;form.value.supplierId=suppliers.value[0]?.id??0}catch(e){error.value=(e as Error).message}finally{busy.value=false}await refresh()}
const pendingKey=ref(''),pendingPayload=ref('')
async function create(){if(busy.value)return;busy.value=true;error.value='';message.value='';const payload={...form.value,productId:productId.value};const fingerprint=JSON.stringify(payload)
 if(pendingKey.value&&pendingPayload.value!==fingerprint){error.value='上一笔报价登记结果未确认，请保持原内容重试或刷新台账核对。';busy.value=false;return}
 if(!pendingKey.value){pendingKey.value=crypto.randomUUID();pendingPayload.value=fingerprint}
 try{await post('/quotes',payload,pendingKey.value);pendingKey.value='';pendingPayload.value='';message.value='报价已登记。';await refresh()}catch(e){error.value=(e as Error).message;if((e as {status?:number}).status&&((e as {status:number}).status<500)){pendingKey.value='';pendingPayload.value=''}}finally{busy.value=false}}
async function withdraw(q:SupplierQuote){if(busy.value||!confirm('确认撤销此报价？历史记录仍会保留。'))return;busy.value=true;error.value='';try{await put('/quotes/'+q.id+'/withdraw',{version:q.version});message.value='报价已撤销。';await refresh()}catch(e){error.value=(e as Error).message}finally{busy.value=false}}
onMounted(init)
</script>
<template>
 <div class="quote-panels">
  <section class="panel feature-panel"><h2>报价比较与价格分析</h2><p class="muted">同一商品按实际采购数量筛选有效报价，历史成交价来自净收货订单。</p>
   <form class="quote-filters" @submit.prevent="refresh"><label>商品<select v-model.number="productId" @change="refresh"><option :value="0">请选择</option><option v-for="p in products" :key="p.id" :value="p.id">{{p.name}} · {{p.sku}}{{p.enabled?'':'（停用）'}}</option></select></label><label>采购数量<input v-model.number="quantity" type="number" min="1" max="100000" required/></label><label>历史周期<select v-model.number="days"><option :value="30">30 天</option><option :value="90">90 天</option><option :value="365">365 天</option></select></label><button class="btn primary" :disabled="busy||!productId">查询</button></form>
   <p v-if="error" class="form-error">{{error}}</p><p v-if="message" class="form-hint">{{message}}</p><QuoteComparison v-if="comparison" :result="comparison"/>
  </section>
  <section class="panel feature-panel"><h2>登记供应商报价</h2><p class="muted">可为同一商品登记多家供应商。新增报价不会改写历史订单或商品参考价。</p>
   <form class="quote-entry" @submit.prevent="create"><div class="form-row"><label>供应商<select v-model.number="form.supplierId" required><option v-for="s in suppliers" :key="s.id" :value="s.id">{{s.name}}</option></select></label><label>单价（元）<input v-model.number="form.unitPrice" type="number" min=".01" max="100000000" step=".01" required/></label></div><div class="form-row"><label>起订量<input v-model.number="form.minQuantity" type="number" min="1" max="100000" required/></label><label>交货周期（天）<input v-model.number="form.leadDays" type="number" min="0" max="365" required/></label></div><div class="form-row"><label>有效起始<input v-model="form.validFrom" type="date" required/></label><label>有效截止<input v-model="form.validUntil" type="date" required/></label></div><label>报价说明<textarea v-model="form.note" maxlength="300" rows="2" placeholder="例如：含税、不含运费"/></label><button class="btn primary" :disabled="busy||!productId||!form.supplierId||!products.find(p=>p.id===productId)?.enabled">保存报价</button></form>
   <h3>当前商品报价台账（最近 100 条）</h3><div class="table-scroll"><table><thead><tr><th>供应商</th><th>单价</th><th>有效期</th><th>说明</th><th>状态</th><th>操作</th></tr></thead><tbody><tr v-for="q in records" :key="q.id"><td>{{q.supplier_name}}</td><td>{{money(q.unit_price)}}</td><td>{{q.valid_from}} 至 {{q.valid_until}}</td><td>{{q.note||'—'}}</td><td>{{q.enabled?'登记有效':'已撤销'}}</td><td><button v-if="q.enabled" class="btn row-action" :disabled="busy" @click="withdraw(q)">撤销</button></td></tr></tbody></table></div><p v-if="!records.length" class="muted">尚未登记报价。</p>
  </section>
 </div>
</template>
<style scoped>
.quote-panels{display:grid;gap:18px}.quote-filters{display:grid;grid-template-columns:minmax(220px,2fr) 1fr 1fr auto;gap:12px;align-items:end;margin:18px 0}.quote-filters label,.quote-entry label{display:grid;gap:6px}.quote-filters input,.quote-filters select,.quote-entry input,.quote-entry select,.quote-entry textarea{padding:10px;border:1px solid #dfe6ef;border-radius:6px;width:100%;background:white}.quote-entry{display:grid;gap:12px;margin:18px 0}.quote-entry>.btn{justify-self:start}@media(max-width:780px){.quote-filters{grid-template-columns:1fr 1fr}.quote-filters label:first-child{grid-column:1/-1}}
</style>

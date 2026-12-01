<script setup lang="ts">
import {onMounted,ref} from 'vue'
import {api,put,type User} from '../api'
const props=defineProps<{admin:boolean}>()
type Rule={minAmount:number;approverIds:number[]}
type Budget={department:string;period_start:string;period_kind:'MONTH'|'YEAR';amount:number;version:number;reserved:number;executed:number;remaining:number}
const rules=ref<Rule[]>([]),budgets=ref<Budget[]>([]),users=ref<User[]>([])
const form=ref<{department:string;periodStart:string;periodKind:'MONTH'|'YEAR';amount:number;version?:number}>({department:'',periodStart:new Date().toISOString().slice(0,7)+'-01',periodKind:'MONTH',amount:0})
const busy=ref(false),error=ref(''),message=ref('')
const money=(n:number)=>new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'}).format(n)
async function load(){busy.value=true;error.value='';try{budgets.value=await api<Budget[]>('/enterprise/budgets');if(props.admin){users.value=await api<User[]>('/users');const r=await api<{rules:{min_amount:number;approver_ids:string}[]}>('/enterprise/rules');rules.value=r.rules.map(x=>({minAmount:x.min_amount,approverIds:x.approver_ids.split(',').map(Number)}))}}catch(e){error.value=(e as Error).message}finally{busy.value=false}}
async function saveRules(){busy.value=true;error.value='';try{await put('/enterprise/rules',rules.value);message.value='审批策略已保存，仅影响新申请及重新提交。'}catch(e){error.value=(e as Error).message}finally{busy.value=false}}
async function saveBudget(){busy.value=true;error.value='';try{budgets.value=await put<Budget[]>('/enterprise/budgets',form.value);message.value='部门预算已保存。';form.value={...form.value,version:undefined}}catch(e){error.value=(e as Error).message}finally{busy.value=false}}
function edit(b:Budget){form.value={department:b.department,periodStart:b.period_start,periodKind:b.period_kind,amount:b.amount,version:b.version}}
onMounted(load)
</script>
<template>
 <div class="enterprise-panels">
  <section v-if="admin" class="panel feature-panel">
   <h2>金额审批流程</h2><p class="muted">选择满足金额的最高门槛规则；申请人指定首级审批人，随后依次由配置的管理员处理。未配置规则时沿用原审批策略。</p>
   <form @submit.prevent="saveRules">
    <div v-for="(rule,i) in rules" :key="i" class="enterprise-rule">
     <label>金额达到（元）<input v-model.number="rule.minAmount" type="number" min="0" max="100000000" step=".01" required/></label>
     <div v-for="(_,j) in rule.approverIds" :key="j" class="row-actions"><label>第 {{j+2}} 级审批人<select v-model.number="rule.approverIds[j]" required><option :value="0" disabled>选择管理员</option><option v-for="u in users.filter(x=>x.role==='ADMIN'&&x.enabled)" :key="u.id" :value="u.id">{{u.display_name}}（{{u.username}}）</option></select></label><button type="button" class="btn" @click="rule.approverIds.splice(j,1)">移除节点</button></div>
     <div class="row-actions"><button type="button" class="btn" :disabled="rule.approverIds.length>=4" @click="rule.approverIds.push(0)">添加下一级</button><button type="button" class="btn" @click="rules.splice(i,1)">移除规则</button></div>
    </div>
    <div class="row-actions"><button type="button" class="btn" @click="rules.push({minAmount:5000,approverIds:[0]})">新增金额规则</button><button class="btn primary" :disabled="busy||rules.some(r=>!r.approverIds.length||r.approverIds.includes(0))">保存审批策略</button></div>
   </form>
  </section>
  <section class="panel feature-panel">
   <h2>部门预算管理</h2><p class="muted">按申请归属期间统计：待审批、已审批及有效订单未交付金额为占用，净收货金额为执行；撤回、驳回、取消未收货部分释放额度。不是付款统计。</p>
   <p v-if="!budgets.length" class="form-hint">暂无预算配置；未配置的期间不限制部门额度。</p>
   <div v-else class="table-scroll"><table><thead><tr><th>部门</th><th>期间</th><th>预算</th><th>占用</th><th>已执行</th><th>剩余</th><th v-if="admin">操作</th></tr></thead><tbody><tr v-for="b in budgets" :key="b.department+b.period_start+b.period_kind"><td>{{b.department}}</td><td>{{b.period_kind==='YEAR'?'年度':'月度'}} {{b.period_start}}</td><td>{{money(b.amount)}}</td><td>{{money(b.reserved)}}</td><td>{{money(b.executed)}}</td><td>{{money(b.remaining)}}</td><td v-if="admin"><button class="btn row-action" @click="edit(b)">编辑</button></td></tr></tbody></table></div>
   <form v-if="admin" @submit.prevent="saveBudget" class="enterprise-rule">
    <div class="form-row"><label>部门<select v-model="form.department" required :disabled="form.version!==undefined"><option value="">请选择</option><option v-for="d in [...new Set(users.map(u=>u.department))]" :key="d">{{d}}</option></select></label><label>预算类型<select v-model="form.periodKind" :disabled="form.version!==undefined"><option value="MONTH">月度</option><option value="YEAR">年度</option></select></label></div>
    <div class="form-row"><label>周期起始日（年初或月初）<input type="date" v-model="form.periodStart" required :disabled="form.version!==undefined"/></label><label>预算金额（元）<input v-model.number="form.amount" type="number" min="0" max="100000000" step=".01" required/></label></div>
    <div class="row-actions"><button class="btn primary" :disabled="busy">{{form.version===undefined?'创建预算':'保存修改'}}</button><button type="button" class="btn" @click="form={...form,version:undefined}">新建</button></div>
   </form>
  </section>
  <p v-if="error" class="form-error">{{error}}</p><p v-if="message" class="form-hint">{{message}}</p><button class="btn" :disabled="busy" @click="load">刷新配置及统计</button>
 </div>
</template>
<style scoped>
.enterprise-panels{display:grid;gap:18px}.enterprise-rule{display:grid;gap:12px;border:1px solid #dfe7f4;border-radius:8px;padding:16px;margin:14px 0}.enterprise-rule label{display:grid;gap:6px;font-size:13px}.enterprise-rule input,.enterprise-rule select{padding:9px;border:1px solid #d8e1ef;border-radius:6px;width:100%;background:white}.enterprise-rule .row-actions{align-items:end}
</style>

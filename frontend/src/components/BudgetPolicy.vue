<script setup lang="ts">
import { onMounted,ref } from 'vue'
import {api,put} from '../api'
type Policy={employee_cap:number;manager_cap:number;admin_cap:number;admin_threshold:number;version:number}
const policy=ref<Policy>()
const busy=ref(false),message=ref(''),error=ref('')
async function load(){busy.value=true;error.value='';try{policy.value=await api<Policy>('/budget-policy')}catch(e){error.value=(e as Error).message}finally{busy.value=false}}
async function save(){if(!policy.value||busy.value)return;busy.value=true;error.value='';message.value='';const p=policy.value
 try{policy.value=await put<Policy>('/budget-policy',{employeeCap:p.employee_cap,managerCap:p.manager_cap,adminCap:p.admin_cap,adminThreshold:p.admin_threshold,version:p.version});message.value='预算策略已保存，新申请和重新提交将按新规则校验。'}catch(e){error.value=(e as Error).message}finally{busy.value=false}}
onMounted(load)
</script>
<template>
 <section class="panel list-panel" style="padding:24px">
  <h2>采购预算策略</h2><p class="muted">管理按角色升级审批的参考额度和大额审批门槛。超过门槛可提交，但须升级审批。</p>
  <p v-if="error" class="form-error">{{error}}</p><p v-if="message" class="form-hint">{{message}}</p>
  <form v-if="policy" class="modal-form" @submit.prevent="save">
   <div class="form-row"><label>员工升级审批额度（元）<input v-model.number="policy.employee_cap" type="number" min="0.01" max="100000000" step="0.01" required/></label><label>主管升级审批额度（元）<input v-model.number="policy.manager_cap" type="number" min="0.01" max="100000000" step="0.01" required/></label></div>
   <div class="form-row"><label>管理员升级审批额度（元）<input v-model.number="policy.admin_cap" type="number" min="0.01" max="100000000" step="0.01" required/></label><label>大额管理员审批门槛（元）<input v-model.number="policy.admin_threshold" type="number" min="0.01" max="100000000" step="0.01" required/></label></div>
   <p class="form-hint">达到大额门槛的申请必须由另一位管理员审批。用户不能审批自己的申请，如无人可选，请配置另一位管理员。策略变更不追溯已提交的申请。</p>
   <p class="small-copy muted">以上不是硬性采购上限。部门月度、年度余额才是硬性约束；预算不代表付款。</p>
   <div class="row-actions"><button class="btn primary" :disabled="busy">保存预算策略</button><button type="button" class="btn" :disabled="busy" @click="load">刷新</button></div>
  </form><button v-else class="btn" :disabled="busy" @click="load">重新加载</button>
 </section>
</template>

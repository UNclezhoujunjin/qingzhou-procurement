<script setup lang="ts">
import {ref,onMounted} from 'vue'
import {api} from '../api'
const model=defineModel<number|undefined>()
const warehouses=ref<{id:number;name:string;code:string}[]>([])
const error=ref('')
onMounted(async()=>{try{warehouses.value=await api('/warehouses');if(!model.value)model.value=1}catch(e){error.value=(e as Error).message}})
</script>
<template><label class="field-block">操作仓库<select v-model="model" required><option v-for="w in warehouses" :key="w.id" :value="w.id">{{w.name}} · {{w.code}}</option></select><span v-if="error" class="form-error">{{error}}</span></label></template>

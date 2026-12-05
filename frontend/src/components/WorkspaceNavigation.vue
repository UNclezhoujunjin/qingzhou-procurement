<script setup lang="ts">
import {computed,ref,type Component} from 'vue'
import {ChevronDown} from 'lucide-vue-next'
type Item={id:string;name:string;group:string;icon:Component}
const props=defineProps<{items:Item[];active:string;unread:number;pending:number;teachingTarget?:string}>()
const emit=defineEmits<{navigate:[id:string]}>()
const collapsed=ref<string[]>(['基础资料','数据与记录','系统设置'])
const groups=computed(()=>{
 const grouped=new Map<string,Item[]>()
 for(const item of props.items){if(!grouped.has(item.group))grouped.set(item.group,[]);grouped.get(item.group)!.push(item)}
 return [...grouped].map(([name,items])=>({name,items}))
})
function expanded(group:{name:string;items:Item[]}){return group.items.some(i=>i.id===props.active||i.id===props.teachingTarget)||!collapsed.value.includes(group.name)}
function toggle(group:{name:string;items:Item[]}){
 if(group.items.some(i=>i.id===props.active))return
 collapsed.value=collapsed.value.includes(group.name)?collapsed.value.filter(n=>n!==group.name):[...collapsed.value,group.name]
}
function badge(id:string){return id==='notifications'?props.unread:id==='requests'?props.pending:0}
</script>
<template>
 <nav class="workspace-navigation" aria-label="主导航">
  <section v-for="group in groups" :key="group.name" class="workspace-nav-group">
   <button type="button" class="workspace-group-toggle" :aria-expanded="expanded(group)" @click="toggle(group)"><span>{{group.name}}</span><ChevronDown :size="14" :class="{closed:!expanded(group)}"/></button>
   <div v-if="expanded(group)" class="workspace-group-items">
    <button v-for="item in group.items" :key="item.id" :class="{active:active===item.id}" :data-training-highlight="teachingTarget===item.id&&active!==item.id||undefined" :aria-current="active===item.id?'page':undefined" type="button" @click="emit('navigate',item.id)"><component :is="item.icon" :size="19"/><span>{{item.name}}</span><span v-if="badge(item.id)" class="nav-count">{{badge(item.id)}}</span></button>
   </div>
  </section>
 </nav>
</template>
<style scoped>
.workspace-navigation{min-height:0;overflow-y:auto;overscroll-behavior:contain;padding-right:4px;scrollbar-width:thin}.workspace-nav-group{margin:4px 0 7px}.workspace-navigation .workspace-group-toggle{padding:8px 12px!important;display:flex;align-items:center;justify-content:space-between;margin:0 0 3px!important;background:transparent!important;color:#a3b6cc!important;font-size:12px!important;font-weight:600;letter-spacing:.4px}.workspace-group-toggle svg{transition:transform .15s}.workspace-group-toggle svg.closed{transform:rotate(-90deg)}.workspace-group-items>button{min-height:41px;padding:9px 12px!important;margin-bottom:3px!important}.workspace-group-items>button span:nth-child(2){flex:1;min-width:0;line-height:1.4}.workspace-group-items>button svg{flex:none}.workspace-group-items .nav-count{flex:none}.workspace-group-items>button[aria-current=page]{box-shadow:0 3px 9px #080d2030}
</style>

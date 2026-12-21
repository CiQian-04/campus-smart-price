<script setup>
import {ref,watch} from 'vue';
import {Search,RefreshRight} from '@element-plus/icons-vue';

const props=defineProps({filters:Object,statuses:Array,placeholder:String,list:Object});
const emit=defineEmits(['search']);
const input=ref(props.filters.q);
watch(()=>props.filters.q,q=>{input.value=q;});
function apply(changes={}) {
  emit('search',{...props.filters,q:input.value.trim(),...changes});
}
function reset(){
  input.value='';
  apply(props.filters.role?{role:'all',status:null,itemId:null,todo:false}:{status:null});
}
</script>
<template>
  <div class="trade-toolbar">
    <div class="toolbar-line">
      <slot/>
      <form class="trade-search" @submit.prevent="apply()">
        <el-input v-model="input" :prefix-icon="Search" :aria-label="placeholder" :placeholder="placeholder"
          maxlength="80" clearable @clear="apply({q:''})"/>
        <el-button native-type="submit" type="primary">搜索</el-button>
      </form>
      <el-button text :icon="RefreshRight" @click="reset">重置</el-button>
    </div>
    <div class="status-filter" role="group" aria-label="按状态筛选">
      <button v-for="[code,label] in [[null,'全部'],...statuses]" :key="String(code)"
        :aria-pressed="filters.status===code" @click="apply({status:code})">{{label}}</button>
      <small v-if="!list.loading&&!list.error" aria-live="polite">共 {{list.total}} {{filters.role?'笔':'件'}}</small>
    </div>
  </div>
</template>
<style scoped>
.trade-toolbar{background:white;border:1px solid #dde8df;border-radius:16px;padding:16px 20px;margin:0 0 16px}
.toolbar-line,.trade-search,.status-filter{display:flex;align-items:center;gap:8px}
.trade-search{width:min(100%,390px);min-width:0}
.toolbar-line:has(>div) .trade-search{margin-left:auto}
.status-filter{margin-top:14px;flex-wrap:wrap;gap:5px}
.status-filter button{padding:7px 13px;background:none;color:#52695c;border:0;border-radius:9px;font-size:14px}
.status-filter button:hover{background:#f3f7f4}
.status-filter button[aria-pressed=true]{background:#e1f1e6;font-weight:650;color:#185c3d}
small{margin-left:auto;color:#556e61}
@media(max-width:760px){
  .trade-toolbar{padding:12px}
  .toolbar-line{flex-wrap:wrap;gap:8px 2px}
  .trade-search{flex:1}
  .status-filter button{padding:6px;font-size:13px}
  .status-filter:has(button:nth-child(8)){display:grid;grid-template-columns:repeat(4,1fr)}
  .status-filter:has(button:nth-child(8)) small{grid-column:1/-1}
}
</style>

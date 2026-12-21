<script setup>
import {ref,watch} from 'vue';
import api,{data} from './api';
import TradeCover from './TradeCover.vue';
const props=defineProps({selectedId:Number});
defineEmits(['open']);
const rows=ref([]),busy=ref(false),failed=ref(false);
async function load(){
  const request=++sequence;
  busy.value=true;
  failed.value=false;
  try{
    const result=await data(api.get('/users/me/recommendations'));
    if(request===sequence) rows.value=result;
  }catch{
    if(request===sequence) failed.value=true;
  }finally{
    if(request===sequence) busy.value=false;
  }
}
let sequence=0;
watch(()=>props.selectedId,id=>{if(!id)load()},{immediate:true});
</script>
<template>
  <section v-if="rows.length||failed" class="panel rec">
    <div class="actions"><b>{{rows[0]?.affinity?'猜你喜欢':'热门闲置'}}</b>
      <small v-if="failed">推荐暂时不可用</small>
      <small v-else-if="rows[0]?.affinity">根据近期浏览、收藏和已购品类推荐</small>
      <el-button text :loading="busy" @click="load">刷新</el-button>
    </div>
    <div class="strip">
      <button v-for="row in rows" :key="row.id" @click="$emit('open',row.id)">
        <TradeCover v-if="row.cover" :src="row.cover"/>
        <span v-else>{{row.category}}</span>
        <div><small>{{row.cover?.startsWith('/demo-goods/')?'演示 · ':''}}{{row.affinity?'偏好品类':'热门'}} · {{row.category}}</small>
          <b>{{row.title}}</b><strong>¥{{row.price}}</strong></div>
      </button>
    </div>
  </section>
</template>
<style scoped>
.rec{padding:12px 18px}
.strip{display:flex;overflow-x:auto;gap:14px;padding:6px 0}
.strip button{display:flex;align-items:center;text-align:left;gap:10px;background:#f5f8f5;border:1px solid transparent;color:inherit;border-radius:10px;padding:8px}
.strip button:hover{border-color:#28734f}
.strip span,.strip .trade-cover{display:grid;place-items:center;width:70px;height:70px;border-radius:7px;background:#deede4}
.strip b{display:block;width:140px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin:3px 0}
.strip strong{color:#a14c30}
small{color:#506d60}
</style>

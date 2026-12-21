<script setup>
import {ref,onMounted,onUnmounted} from 'vue';
import {Bell} from '@element-plus/icons-vue';
import {ElMessage} from 'element-plus';
import api,{data,message} from './api';
const emit=defineEmits(['open','unread']);
const unread=ref(0),rows=ref([]),dialog=ref(false),more=ref(false),busy=ref(false),error=ref('');
let timer,version=0;
async function load(append=false){
  const current=++version;
  busy.value=true;
  try{
    const result=await data(api.get('/users/me/notices',{params:{before:append?rows.value.at(-1)?.id:0}}));
    if(current!==version) return;
    error.value='';
    unread.value=result.unread;
    emit('unread',result.chatUnread);
    rows.value=append?[...rows.value,...result.rows]:result.rows;
    more.value=result.rows.length===30;
  }catch(e){if(current===version) error.value=message(e);}
  finally{if(current===version) busy.value=false;}
}
async function read(row,all=false){
  try{
    await api.post('/users/me/notices/read',null,{params:{id:row.id,all}});
    if(!all){
      dialog.value=false;
      emit('open',row);
    }
    await load();
  }catch(e){ElMessage.error(message(e));}
}
onMounted(()=>{
  load();
  timer=setInterval(()=>{if(!dialog.value&&!document.hidden&&!busy.value) load();},30000);
});
onUnmounted(()=>{clearInterval(timer);version++;});
</script>
<template>
<button class="bell" title="系统通知" aria-label="系统通知" @click="dialog=true;load()"><Bell/><b v-if="unread">{{unread>99?'99+':unread}}</b></button>
<el-dialog v-model="dialog" title="系统通知" width="min(540px,94vw)">
  <div class="actions"><el-button :loading="busy" @click="load()">刷新</el-button><el-button :disabled="!unread||busy" @click="read(rows[0],true)">全部已读</el-button></div>
  <p v-if="error" role="alert">{{error}}</p>
  <p v-else-if="!busy&&!rows.length">暂无系统通知</p>
  <div class="notices">
    <button v-for="row in rows" :key="row.id" :class="{fresh:!row.is_read}" @click="read(row)">
      {{row.content}}<small>{{new Date(row.epoch*1000).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai'})}}</small>
    </button>
    <el-button v-if="more" :loading="busy" @click="load(true)">更早通知</el-button>
  </div>
</el-dialog>
</template>
<style scoped>
.bell{margin-left:auto;position:relative;background:none;border:none;color:#235b42;display:grid;place-items:center;padding:8px}
.bell svg{width:22px;height:22px}
.bell b{position:absolute;right:-3px;top:0;background:#c14034;color:white;border-radius:12px;padding:2px 5px;font-size:11px}
.notices{max-height:56dvh;overflow:auto;margin-top:10px}
.notices button:not(.el-button){width:100%;display:block;text-align:left;border:0;border-bottom:1px solid #e3ece6;color:#56695f;background:white;padding:14px;overflow-wrap:anywhere}
.notices button.fresh{background:#edf7ef;color:#175235;font-weight:600}
.notices small{display:block;color:#697c72;margin-top:6px;font-weight:400}
</style>

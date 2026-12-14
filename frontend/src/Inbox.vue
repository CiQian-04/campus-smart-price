<script setup>
import {onMounted,onUnmounted,ref} from 'vue';
import {ElMessage} from 'element-plus';
import api,{data,message} from './api';
const props=defineProps({me:Object,initialChat:Object});
const rows=ref([]), active=ref(null), history=ref([]), text=ref('');
let timer, fetching=false, disposed=false;
async function load() { rows.value=await data(api.get('/conversations')); }
async function open(row) {
  if(active.value?.id!==row.id) history.value=[];
  active.value=row;
  const entries=await data(api.get('/conversations/'+row.id+'/messages'));
  if(active.value?.id===row.id) history.value=entries;
}
async function poll() {
  if(fetching) return;
  fetching=true;
  try { if(active.value)await open(active.value); await load(); }
  catch { /* Keep the last successful view during polling. */ }
  finally {fetching=false;}
}
async function select(row) { try {await open(row);await load();} catch(error){ElMessage.error(message(error));} }
async function send() {
  try {
    await api.post('/conversations/'+active.value.id+'/messages',{content:text.value});
    text.value='';await select(active.value);
  } catch(error) {ElMessage.error(message(error));}
}
onMounted(async()=>{
  if(props.initialChat) await select(props.initialChat);
  if(disposed) return;
  await poll();
  if(!disposed) timer=setInterval(poll,4000);
});
onUnmounted(()=>{disposed=true;clearInterval(timer);});
</script>
<template>
<section class="panel">
  <h1>消息</h1>
  <el-empty v-if="!rows.length" description="从商品详情联系卖家"/>
  <div v-else class="inbox">
    <div class="threads"><button v-for="row in rows" :key="row.id" :class="{active:active?.id===row.id}" @click="select(row)">
      <strong>{{row.nickname}} · {{row.title}}</strong><span>{{row.last_msg || '暂无消息'}} {{row.unread?'· '+row.unread+' 条未读':''}}</span>
    </button></div>
    <div v-if="active" class="chat">
      <p v-for="entry in history" :key="entry.id" :class="{outgoing:entry.sender_id===me.id}">{{entry.content}}</p>
      <form class="actions" @submit.prevent="send"><el-input v-model="text" maxlength="500" placeholder="填写面交相关消息"/>
        <el-button native-type="submit" type="primary" :disabled="!text.trim()">发送</el-button></form>
    </div>
  </div>
</section>
</template>

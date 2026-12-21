<script setup>
import {computed,onMounted,onUnmounted,ref,watch} from 'vue';
import {ElMessage} from 'element-plus';
import {ChatDotRound,Search,Refresh} from '@element-plus/icons-vue';
import {chatToken} from "./api";
import api,{data,message} from './api';
import ConversationWindow from './ConversationWindow.vue';

const props=defineProps({me:Object,initialChat:Object,state:Object});
const emit=defineEmits(['opened','item','order','unread']);
const rows=ref([]),activeId=ref(null),search=ref(''),expanded=ref(false);
const loading=ref(true),error=ref('');
const {drafts,pending}=props.state;
const current=computed(()=>rows.value.find(row=>row.id===activeId.value));
const filtered=computed(()=>{
  const term=search.value.trim().toLowerCase();
  return rows.value.filter(row=>[row.nickname,row.title].some(value=>value.toLowerCase().includes(term)));
});
const unread=computed(()=>rows.value.reduce((n,row)=>n+row.unread,0));
const mobile=matchMedia('(max-width:700px)');
const day=new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit'});
const clock=new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',hour:'2-digit',minute:'2-digit',hourCycle:'h23'});
function stamp(epoch) {
  const date=day.format(epoch*1000);
  return date===day.format(Date.now())?clock.format(epoch*1000):date.slice(5);
}
let timer,request=0,initialized=false;
function scheduleRefresh() {
  clearTimeout(timer);
  timer=setTimeout(()=>document.hidden?scheduleRefresh():load(),4000);
}
async function load() {
  clearTimeout(timer);
  const sequence=++request;
  try {
    const result=await data(api.get('/conversations'));
    if(sequence!==request) return;
    rows.value=result;
    emit('unread',unread.value);
    error.value='';
    if(props.initialChat) {
      activeId.value=props.initialChat.id;
      search.value='';
      emit('opened');
    } else if(!initialized&&!mobile.matches) activeId.value=result[0]?.id;
    initialized=true;
  } catch(e) {
    if(sequence===request) error.value=message(e);
  } finally {
    if(sequence===request) {
      loading.value=false;
      scheduleRefresh();
    }
  }
}
// A send can finish after the user has switched to a different product.
async function sendMessage(id) {
  const content=drafts[id]?.trim();
  if(!content||pending.has(id)) return false;
  pending.add(id);
  try {
    if(ready&&socket.readyState===WebSocket.OPEN){
      const key=String(++serial);
      await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>{acks.delete(key);reject(new Error('发送结果未知，请核对消息后再试'));},8000);
        acks.set(key,msg=>{clearTimeout(timeout);msg.ok?resolve():reject(new Error(msg.error));});
        socket.send(JSON.stringify({id,key,content}));
      });
    } else await api.post('/conversations/'+id+'/messages',{content});
    drafts[id]='';
    return true;
  } catch(e) {
    ElMessage.error(message(e));
    return false;
  } finally {pending.delete(id);}
}
function back(){activeId.value=null;expanded.value=false;}
function escape(event) {
  if(event.key==='Escape' && !document.querySelector('.el-overlay:not([style*="display: none"])')) expanded.value=false;
}
watch(()=>props.initialChat,chat=>{if(chat) void load();});
let socket,ready=false,serial=0,reconnect,closed=false;
const acks=new Map();
function connect(){
  if(closed||!chatToken()) return;
  socket=new WebSocket((location.protocol==='https:'?'wss://':'ws://')+location.host+'/ws/chat');
  socket.onopen=()=>socket.send(JSON.stringify({token:chatToken()}));
  socket.onmessage=({data})=>{
    if(data==='ready'){ready=true;return;}
    if(data==='refresh'){void load();window.dispatchEvent(new Event('chat-refresh'));return;}
    const msg=JSON.parse(data);
    acks.get(msg.key)?.(msg);acks.delete(msg.key);
  };
  socket.onclose=()=>{ready=false;if(!closed) reconnect=setTimeout(connect,5000);};
}
onMounted(()=>{
  connect();
  void load();
  window.addEventListener('keydown',escape);
});
onUnmounted(()=>{closed=true;clearTimeout(reconnect);socket?.close();request++;clearTimeout(timer);window.removeEventListener('keydown',escape);});
</script>

<template>
  <section class="inbox" :class="{'in-chat':current,expanded}" aria-label="消息窗口">
    <aside class="sidebar">
      <div class="heading">
        <h1>消息</h1><span v-if="unread" class="badge">{{unread}} 未读</span>
        <button class="refresh" aria-label="刷新会话" title="刷新会话" @click="load"><Refresh/></button>
      </div>
      <label class="search"><Search/><input v-model="search" type="search" aria-label="搜索联系人或商品" placeholder="搜索联系人或商品"></label>
      <p v-if="error" role="alert">{{error}} <button @click="load">重试</button></p>
      <p v-else-if="loading" role="status">正在加载会话…</p>
      <p v-else-if="!rows.length">从商品详情联系卖家</p>
      <p v-else-if="!filtered.length">未找到匹配的会话</p>
      <div class="threads" aria-label="会话列表">
        <button v-for="row in filtered" :key="row.id" :aria-current="current?.id===row.id?'true':undefined"
          class="thread" @click="activeId=row.id">
          <span class="avatar">{{[...row.nickname][0]}}</span>
          <span class="summary">
            <span class="top"><strong>{{row.nickname}}</strong><time>{{stamp(row.updated_epoch)}}</time></span>
            <span class="product">{{row.title}}</span>
            <span class="preview">
              <span v-if="drafts[row.id]&&current?.id!==row.id">[草稿] {{drafts[row.id]}}</span>
              <span v-else>{{row.last_msg||'暂无消息'}}</span>
              <b v-if="row.unread" class="badge">{{row.unread}}</b>
            </span>
          </span>
        </button>
      </div>
    </aside>
    <ConversationWindow v-if="current" :key="current.id" :thread="current" :me="me"
      :send-message="sendMessage" :sending="pending.has(current.id)"
      v-model:draft="drafts[current.id]" v-model:expanded="expanded"
      @back="back" @order="id=>emit('order',id)" @changed="load" @item="id=>emit('item',id)"/>
    <div v-else class="placeholder"><ChatDotRound/><strong>{{rows.length?'选择会话查看聊天记录':'暂无会话'}}</strong></div>
  </section>
</template>

<style scoped>
.inbox{display:grid;grid-template-columns:clamp(272px,29%,332px) minmax(0,1fr);height:clamp(440px,calc(100dvh - 162px),820px);background:white;border:1px solid #dae6de;border-radius:18px;overflow:hidden;box-shadow:0 6px 26px #1a523309}
.inbox.expanded{position:fixed;inset:0;z-index:1000;height:100dvh;border:none;border-radius:0}
.sidebar{display:flex;flex-direction:column;min-height:0;border-right:1px solid #e2ebe5}
.heading,.top,.preview,.thread,.search{display:flex;align-items:center;gap:8px}
.heading{padding:18px 18px 13px 22px}
h1{font-size:23px;margin:0}
button{font:inherit;color:inherit;background:none;border:none}
.refresh{display:grid;place-items:center;width:32px;height:32px;margin-left:auto;color:#60746b;border-radius:8px}
svg{width:18px;height:18px}
.search{margin:0 16px 14px;border-radius:10px;padding:10px 12px;background:#f2f6f3;color:#677e71}
.search:focus-within{outline:2px solid #42906a}
input{width:100%;min-width:0;background:none;border:none;outline:none;font-size:14px}
.threads{overflow-y:auto;overscroll-behavior:contain;padding:0 9px 10px}
.thread{border-radius:11px;width:100%;text-align:left;gap:12px;padding:15px 12px;align-items:flex-start;margin-bottom:3px}
.thread:hover,.refresh:hover{background:#f4f8f5}
.thread[aria-current]{background:#e5f2e9;color:#154e32}
.avatar{display:grid;place-items:center;border-radius:50%;flex:none;width:41px;height:41px;background:#cfdfd8;color:#286344;font-weight:650}
.thread[aria-current] .avatar{background:#28734f;color:white}
.summary{flex:1;min-width:0;display:grid;gap:4px}
.top,.preview{min-width:0;justify-content:space-between}
.summary strong,.product,.preview>span{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.summary strong{font-size:16px}
.product{color:#486756;font-size:13px}
.preview,time{font-size:13px;color:#6c7e75}
time{font-size:12px;flex:none}
.badge{padding:2px 6px;border-radius:14px;background:#d44a43;color:white;font-size:11px;font-weight:600;flex:none}
p{text-align:center;font-size:14px;padding:14px}
.placeholder{display:grid;place-content:center;justify-items:center;gap:12px;background:#f9fbfa;color:#708378}
.placeholder svg{width:44px;height:44px}
@media(max-width:700px){
  .inbox{grid-template-columns:minmax(0,1fr);height:calc(100dvh - 190px);min-height:340px}
  .inbox.in-chat{position:fixed;inset:0;z-index:1000;height:100dvh;min-height:0;border:none;border-radius:0}
  .in-chat .sidebar,.placeholder{display:none}
  .sidebar{border:none}
}
</style>

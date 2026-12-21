<script setup>
import {computed,nextTick,onMounted,onUnmounted,ref} from 'vue';
import {ElMessage} from 'element-plus';
import {ArrowLeft,ArrowDown,ArrowRight,Close,FullScreen,Goods,Promotion} from '@element-plus/icons-vue';
import api,{message} from './api';

const props=defineProps({me:Object,thread:Object,sendMessage:Function,sending:Boolean});
const emit=defineEmits(['back','changed','item','order']);
const draft=defineModel('draft',{type:String,default:''});
const expanded=defineModel('expanded',{type:Boolean,default:false});
const url='/conversations/'+props.thread.id+'/messages';
const entries=ref([]),log=ref(null),input=ref(null),brokenCover=ref(false);
const loading=ref(true),older=ref(false),hasMore=ref(false);
const syncError=ref(''),unseen=ref(0),away=ref(false);
const abort=new AbortController();
const day=new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',year:'numeric',month:'long',day:'numeric'});
const clock=new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',hour:'2-digit',minute:'2-digit',hourCycle:'h23'});
const states=['草稿','在售','已预订','已售出','已下架','待审核','审核驳回','已删除'];
const orderLabel=computed(()=>{
  const row=props.thread;
  if(row.case_id) return '仲裁中，暂停交货';
  if(row.cancel_requested_by) return '取消申请待处理';
  return ({10:'待卖家确认',20:'待面交',30:'交易已完成'})[row.order_status];
});
const peerRole=computed(()=>props.thread.seller_id===props.me.id?'买家':'卖家');
const money=new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'});
let timer,inflight;

async function read(params) {
  const result=await api.get(url,{params,signal:abort.signal});
  const rows=result.data.data.map(row=>({...row,day:day.format(row.sent_epoch*1000),time:clock.format(row.sent_epoch*1000)}));
  return {rows,more:result.headers['x-has-more']==='true'};
}
function trackScroll() {
  const el=log.value;
  if(!el) return;
  away.value=el.scrollHeight-el.scrollTop-el.clientHeight>55;
  if(!away.value) unseen.value=0;
}
function bottom() {
  if(log.value) log.value.scrollTop=log.value.scrollHeight;
  trackScroll();
}
async function earlier() {
  if(older.value||!hasMore.value) return;
  older.value=true;
  try {
    const page=await read({before:entries.value[0].id});
    if(abort.signal.aborted) return;
    const el=log.value, height=el.scrollHeight, top=el.scrollTop;
    entries.value.unshift(...page.rows);
    hasMore.value=page.more;
    await nextTick();
    el.scrollTop=top+el.scrollHeight-height;
    trackScroll();
    emit('changed');
  } catch(e) {
    if(!abort.signal.aborted) ElMessage.error(message(e));
  } finally {older.value=false;}
}
async function update() {
  try {
    let more;
    do {
      const last=entries.value.at(-1)?.id;
      const page=await read(last?{after:last}:{});
      if(abort.signal.aborted) return;
      syncError.value='';
      const follow=!last||!away.value;
      if(!last) hasMore.value=page.more;
      more=Boolean(last&&page.more);
      entries.value.push(...page.rows);
      loading.value=false;
      if(page.rows.length) {
        await nextTick();
        if(follow) bottom();
        else unseen.value+=page.rows.length;
        if(!more) emit('changed');
      }
    } while(more&&!abort.signal.aborted);
  } catch(e) {
    if(!abort.signal.aborted) syncError.value=message(e);
  } finally {loading.value=false;}
}
function sync() {
  inflight??=update().finally(()=>{inflight=null;});
  return inflight;
}
async function send() {
  const sent=await props.sendMessage(props.thread.id);
  if(abort.signal.aborted) return;
  input.value?.focus();
  if(sent) {
    if(inflight) await inflight;
    if(abort.signal.aborted) return;
    await sync();
    bottom();
  }
}
function onEnter(event) {
  if(event.isComposing||event.keyCode===229||event.shiftKey||matchMedia('(pointer:coarse)').matches) return;
  event.preventDefault();
  void send();
}
const viewport=new ResizeObserver(()=>{if(!away.value) bottom();});
onMounted(()=>{
  window.addEventListener('chat-refresh',sync);
  viewport.observe(log.value);
  void sync();
  timer=setInterval(()=>{if(!document.hidden) void sync();},4000);
});
onUnmounted(()=>{window.removeEventListener('chat-refresh',sync);abort.abort();clearInterval(timer);viewport.disconnect();});
</script>

<template>
  <section class="conversation" :aria-label="'与'+thread.nickname+'的对话'">
    <div class="titlebar">
      <button class="icon back" aria-label="返回会话列表" @click="emit('back')"><ArrowLeft/></button>
      <h2>{{thread.nickname}}</h2><span class="role">{{peerRole}}</span>
      <button class="icon resize" :aria-label="expanded?'退出全屏':'全屏聊天'" :title="expanded?'退出全屏':'全屏聊天'" @click="expanded=!expanded">
        <Close v-if="expanded"/><FullScreen v-else/>
      </button>
    </div>
    <button class="item" :disabled="thread.item_status!==1" @click="emit('item',thread.item_id)">
      <img v-if="thread.cover&&!brokenCover" :src="thread.cover" alt="" referrerpolicy="no-referrer" @error="brokenCover=true">
      <span v-else class="fallback"><Goods/></span>
      <span class="info"><strong>{{thread.title}}</strong><small>{{thread.campus||'校内面交'}} · {{states[thread.item_status]}}</small></span>
      <b>{{money.format(thread.price)}}</b><ArrowRight v-if="thread.item_status===1"/>
    </button>
    <button v-if="thread.order_id" class="meeting" @click="emit('order',thread.order_id)">
      <span>
        <strong>{{orderLabel}}</strong>
        <small v-if="thread.order_status!==30&&!thread.case_id&&!thread.cancel_requested_by">{{thread.meet_time?.replace('T',' ').slice(0,16)}}（北京时间）<br>{{thread.meet_place}}</small>
      </span>
      <span>查看订单 <ArrowRight/></span>
    </button>
    <div v-if="syncError" class="error" role="alert">{{syncError}} <button @click="sync">重试</button></div>
    <div class="messages">
      <div class="history" ref="log" tabindex="0" aria-label="聊天记录" @scroll="trackScroll">
        <p v-if="loading" role="status">正在加载消息…</p>
        <p v-else-if="!entries.length&&!syncError">还没有消息，打个招呼吧</p>
        <template v-if="entries.length">
          <div class="beginning">
            <button v-if="hasMore" :disabled="older" @click="earlier">{{older?'加载中…':'查看更早的消息'}}</button>
            <span v-else>已显示全部消息</span>
          </div>
          <template v-for="(entry,i) in entries" :key="entry.id">
            <div class="date" v-if="entry.day!==entries[i-1]?.day">{{entry.day}}</div>
            <div class="message" :class="{mine:entry.sender_id===me.id}">
              <span class="face" aria-hidden="true">{{entry.sender_id===me.id?'我':[...thread.nickname][0]}}</span>
              <div class="body">
                <div class="bubble">{{entry.content}}</div>
                <time :aria-label="(entry.sender_id===me.id?'我':thread.nickname)+' '+entry.time">{{entry.time}}</time>
              </div>
            </div>
          </template>
        </template>
      </div>
      <button v-if="away" class="jump" @click="bottom"><ArrowDown/>{{unseen?unseen+' 条新消息':'回到最新'}}</button>
    </div>
    <form class="composer" @submit.prevent="send">
      <textarea ref="input" v-model="draft" rows="2" maxlength="500" :readonly="sending" aria-label="消息内容"
        placeholder="输入消息，和对方商量面交细节…" @keydown.enter="onEnter"></textarea>
      <div class="tools">
        <small class="keys">Enter 发送，Shift + Enter 换行</small>
        <small>{{draft.length}} / 500</small>
        <el-button type="primary" native-type="submit" :loading="sending" :disabled="!draft.trim()" :icon="Promotion">发送</el-button>
      </div>
    </form>
  </section>
</template>

<style scoped>
.conversation{display:flex;flex-direction:column;min-width:0;min-height:0;background:#f6f9f7}
button,textarea{font:inherit;color:inherit;background:none;border:none}
svg{height:18px;width:18px;flex:none}
.titlebar,.item,.message,.tools,.jump{display:flex;align-items:center;gap:10px}
.titlebar{padding:12px 20px 8px 24px;background:#fff;min-height:56px}
h2,.info strong,.info small{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
h2{margin:0;font-size:18px}
.role{background:#e6f3ea;color:#27634a;font-size:12px;border-radius:5px;padding:3px 7px;flex:none}
.icon{display:grid;place-items:center;color:#597368;width:34px;height:34px;border-radius:7px;flex:none}
.icon:hover{background:#ecf4ef}.resize{margin-left:auto}.back{display:none}
.item{background:#fff;padding:6px 24px 15px;text-align:left;border-bottom:1px solid #e0ebe4}
.item:disabled{cursor:default}.item:not(:disabled):hover strong{color:#257449;text-decoration:underline}
.item img,.fallback,.face{flex:none;width:46px;height:46px;border-radius:8px;object-fit:cover;background:#e7efeb}
.fallback,.face{display:grid;place-items:center;color:#406651}
.info{min-width:0;flex:1;display:grid;gap:4px;font-size:14px}
.info small,.tools small,time{color:#687e73;font-size:12px}
.item b{color:#a14c30;font-size:16px}.item>svg{width:14px;color:#758b80}
.meeting{display:flex;align-items:center;justify-content:space-between;gap:10px;text-align:left;background:#e7f3eb;color:#225e40;padding:10px 20px;font-size:13px;border-bottom:1px solid #dae7df}
.meeting:hover{background:#dceee2}
.meeting span:first-child{min-width:0}
.meeting span:last-child{display:flex;align-items:center;gap:3px;flex:none}
.meeting small{display:block;font-size:12px;line-height:1.5;margin-top:3px;overflow-wrap:anywhere}
.meeting svg{width:14px}
.messages{flex:1;min-height:0;position:relative}
.history{position:absolute;inset:0;overflow-y:auto;overscroll-behavior:contain;overflow-anchor:none;padding:12px 24px 18px}
.history:focus-visible{outline:2px solid #79ac92;outline-offset:-2px}
.history p,.beginning,.date,.error{text-align:center;color:#74867e;font-size:13px}
.beginning{line-height:26px;font-size:12px}.beginning button,.error button{color:#20774f;text-decoration:underline}
.date{margin:10px auto 18px;font-size:12px;display:flex;align-items:center;justify-content:center;gap:12px}
.date:before,.date:after{content:'';width:40px;border-top:1px solid #dfe8e2}
.message{align-items:flex-start;margin-bottom:15px}.mine{flex-direction:row-reverse}
.face{width:34px;height:34px;border-radius:50%;font-size:14px;font-weight:600;background:#dfece4}
.mine .face{background:#286f51;color:white}
.body{max-width:76%;min-width:0}
.bubble{white-space:pre-wrap;overflow-wrap:anywhere;line-height:1.6;background:white;border:1px solid #e0eae4;border-radius:3px 14px 14px;padding:9px 14px;box-shadow:0 1px 3px #16382105;font-size:15px}
.mine .bubble{background:#d8f1df;border-color:#c9e9d2;border-radius:14px 3px 14px 14px}
time{display:block;margin-top:4px;font-size:11px}.mine time{text-align:right}
.jump{position:absolute;bottom:14px;right:22px;border-radius:22px;padding:8px 14px;font-size:13px;background:white;border:1px solid #d6e5da;box-shadow:0 3px 12px #1d60301a;color:#236841}
.error{padding:6px;background:#fff3e3;color:#965320}
.composer{flex:none;border-top:1px solid #dde9e1;padding:14px 22px 16px;background:white}
textarea{display:block;width:100%;resize:none;padding:0;outline:none;line-height:1.5;font-size:16px}
.composer:focus-within{border-color:#4d9a74}
.tools{justify-content:flex-end;gap:14px;margin-top:8px}.keys{margin-right:auto}
@media(pointer:coarse){.keys{display:none}}
@media(max-width:700px){
  .back{display:grid}.resize,.keys{display:none}.titlebar{padding:6px 10px;gap:6px;min-height:46px}
  .item{padding:6px 14px 10px;gap:8px}.item img,.fallback{width:39px;height:39px}
  .history{padding:8px 12px}.composer{padding:10px 14px max(10px,env(safe-area-inset-bottom))}
}
</style>

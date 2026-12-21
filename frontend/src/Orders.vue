<script setup>
import {onMounted,reactive,ref,watch} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import api,{data,message} from './api';
import {usePagedList} from './usePagedList';
import ListPager from './ListPager.vue';
import TradeToolbar from './TradeToolbar.vue';
import TradeCover from './TradeCover.vue';
import {Refresh,Location,Clock,ChatDotRound,Calendar} from '@element-plus/icons-vue';
import {canExport,downloadCalendar} from './meetingCalendar';
const props=defineProps({me:Object,initialId:Number,initialStatus:Number,initialItem:Object});
const emit=defineEmits(['opened','market','chat']);
const orders=usePagedList('/orders/mine',12), detail=ref(null), review=ref(null);
const filters=reactive({role:props.initialItem?'seller':'all',status:props.initialStatus??null,q:'',itemId:props.initialItem?.id,todo:false});
const busy=ref(false);
const feedback=reactive({score:5,content:''});
const states={10:'待确认',20:'待面交',30:'已完成',40:'已取消',50:'已关闭'};
const events={appeal:'转入仲裁',case_cancel:'仲裁取消订单',case_resume:'仲裁恢复交易',cancel_requested:'申请取消',cancel_rejected:'取消申请被拒绝',expire:'超时关闭'};
const date=value=>String(value??'—').replace('T',' ').slice(0,19);
function snapshot(row) {
  try {return (typeof row.item_snapshot==='string'?JSON.parse(row.item_snapshot):row.item_snapshot)??{};}
  catch {return {};}
}
function title(row){return snapshot(row).title||row.order_no;}
function nextStep(row){
  const buyer=row.buyer_id===props.me.id;
  if(row.status===10) return buyer?'等待卖家确认订单':'请核对面交安排并确认订单';
  return buyer?'面交验货后再确认收货':'交货后请买家确认收货';
}
async function safe(fn) { try {await fn();} catch(error) {ElMessage.error(message(error));} }
function filter(params={}) {Object.assign(filters,params);return orders.load(1,filters);}
async function inspect(id) { detail.value=await data(api.get('/orders/'+id)); }
async function contact(row) {
  if(busy.value) return;
  busy.value=true;
  try {
    const thread=await data(api.post('/conversations/orders/'+row.id));
    emit('chat',thread);
  } catch(e) {ElMessage.error(message(e));}
  finally {busy.value=false;}
}
async function exportMeeting(id) {
  await safe(async()=>{
    await inspect(id);
    if(detail.value?.id!==id) return;
    if(!canExport(detail.value)) {
      ElMessage.warning('面交时间已过或订单状态已变化，无法导出');
      await orders.load();
      return;
    }
    downloadCalendar(detail.value,title(detail.value));
  });
}
async function change(row,action,accept) {
  if(busy.value) return;
  busy.value=true;
  try {
    if(action==='finish'){
      await ElMessageBox.confirm('请确认已当面收到并检查「'+title(row)+'」。确认后订单将完成。','确认收货',{
        confirmButtonText:'已验货，确认完成',cancelButtonText:'暂不确认'
      });
    }
    await api.post('/orders/'+row.id+'/'+action,accept===undefined?{}:{accept});
    ElMessage.success('订单已更新');
  } catch(error) {
    if(['cancel','close'].includes(error)) return;
    ElMessage.error(message(error));
    if(error.response?.status!==409) return;
  } finally {busy.value=false;}
  await orders.load();
  if(detail.value?.id===row.id) await safe(()=>inspect(row.id));
}
async function appeal(row) {
  try {
    const {value}=await ElMessageBox.prompt('请说明纠纷和面交情况。受理后暂停交易，等待第三方管理员处理。','申请仲裁',{
      confirmButtonText:'确定',cancelButtonText:'取消',inputType:'textarea',inputValidator:text=>Boolean(text?.trim()&&text.length<=300)||'请输入 1 至 300 字'
    });
    await api.post('/orders/'+row.id+'/appeal',{reason:value});
    await orders.load();
    ElMessage.success('已提交仲裁');
  }catch(e){if(!['cancel','close'].includes(e)) ElMessage.error(message(e));}
}
async function evaluate() {
  await safe(async()=>{
    await api.post('/reviews',{orderId:review.value.id,...feedback});
    review.value=null;
    await orders.load();
    if(detail.value) await inspect(detail.value.id);
    ElMessage.success('评价已提交');
  });
}
watch(()=>props.initialId,id=>{
  if(id) safe(async()=>{try{await inspect(id);}finally{emit('opened');}});
},{immediate:true});
onMounted(()=>safe(filter));
</script>
<template>
<section class="trade-page">
  <div class="page-title">
    <div><h1>我的订单</h1><p>查看买卖进度，安排校园面交</p></div>
    <div class="actions order-actions">
      <el-checkbox :model-value="filters.todo" @change="todo=>filter({todo})">待我处理</el-checkbox>
      <el-button :icon="Refresh" :loading="orders.loading" @click="orders.load()">刷新</el-button>
    </div>
  </div>
  <TradeToolbar :list="orders" :filters="filters" :statuses="Object.entries(states).map(([id,label])=>[Number(id),label])"
    placeholder="商品名或订单号" @search="filter">
    <div class="roles" role="group" aria-label="交易角色">
      <button v-for="[role,label] in [['all','全部订单'],['buyer','我买到的'],['seller','我卖出的']]" :key="role"
        :aria-pressed="filters.role===role" @click="filter({role})">{{label}}</button>
    </div>
  </TradeToolbar>
  <p v-if="filters.itemId" class="trade-hint">关联商品 · {{initialItem.title}} <el-button link type="primary" @click="filter({itemId:null})">解除筛选</el-button></p>
  <p v-if="orders.loading" role="status">正在加载订单…</p>
  <p v-else-if="orders.error" role="alert">{{orders.error}} <el-button @click="orders.load()">重试</el-button></p>
  <el-empty v-else-if="!orders.rows.length" class="trade-empty" :description="filters.todo?'当前筛选下暂无待办订单':'暂无符合条件的订单'">
    <el-button v-if="filters.todo||filters.status||filters.role!=='all'||filters.q||filters.itemId" @click="filter({role:'all',status:null,q:'',itemId:null,todo:false})">查看全部订单</el-button>
    <el-button v-else @click="emit('market')">去集市逛逛</el-button>
  </el-empty>
  <article v-for="row in orders.rows" v-else :key="row.id" class="trade-card order">
    <div class="trade-line order-top">
      <strong>{{row.seller_id===me.id?'卖出':'买入'}}</strong>
      <small>订单号 {{row.order_no}}</small>
      <span class="trade-status" :class="row.case_id?'alert':row.status===30?'good':row.status>=40?'muted':'pending'">{{states[row.status]}}</span>
    </div>
    <div class="trade-body">
      <TradeCover :src="snapshot(row).cover"/>
      <div class="trade-info">
        <div class="trade-line"><h2>{{title(row)}}</h2><strong class="trade-price">¥{{Number(row.deal_price).toFixed(2)}}</strong></div>
        <p>{{row.seller_id===me.id?'买家 · '+row.buyer_nickname:'卖家 · '+row.seller_nickname}}</p>
        <div class="meet"><span><Location/>{{row.meet_place||'未填写地点'}}</span><span><Clock/>{{date(row.meet_time).slice(0,16)}}（北京时间）</span></div>
      </div>
    </div>
    <div class="trade-controls" :inert="busy">
      <small v-if="!row.case_id&&!row.cancel_requested_by&&row.status<=20" class="hint">{{nextStep(row)}}</small>
      <el-button @click="safe(()=>inspect(row.id))">详情</el-button>
      <el-button v-if="row.status<=30" :icon="ChatDotRound" @click="contact(row)">{{row.buyer_id===me.id?'联系卖家':'联系买家'}}</el-button>
      <el-tag v-if="row.case_id" type="warning">仲裁中 · 暂停交易</el-tag>
      <template v-else>
      <el-button v-if="row.status===20" @click="appeal(row)">申请仲裁</el-button>
      <el-button v-if="row.status===10&&row.seller_id===me.id" type="primary" @click="change(row,'confirm')">确认订单</el-button>
      <el-button v-if="row.status===20&&row.buyer_id===me.id&&!row.cancel_requested_by" type="primary" @click="change(row,'finish')">确认收货</el-button>
      <el-button v-if="row.status===10||(row.status===20&&!row.cancel_requested_by)" @click="change(row,'cancel')">{{row.status===20?'申请取消':'取消订单'}}</el-button>
      <template v-if="row.status===20&&row.cancel_requested_by">
        <small v-if="row.cancel_requested_by===me.id">等待对方处理取消请求</small>
        <template v-else><el-button @click="change(row,'cancel',true)">同意取消</el-button><el-button @click="change(row,'cancel',false)">拒绝取消</el-button></template>
      </template>
      </template>
      <el-button v-if="row.review_state==='open'" @click="review=row;feedback.score=5;feedback.content=''">评价</el-button>
      <small v-else-if="row.review_state==='reviewed'">已评价</small>
      <small v-else-if="row.review_state==='default'">评价期已过 · 默认好评</small>
    </div>
  </article>
  <ListPager :list="orders"/>
</section>
<el-dialog :model-value="Boolean(detail)" @close="detail=null" title="订单详情" width="min(500px,94vw)">
  <template v-if="detail">
    <div class="trade-line"><strong>{{title(detail)}}</strong><strong class="trade-price">¥{{detail.deal_price}}</strong></div>
    <p class="order-number">订单号 {{detail.order_no}}</p>
    <ol class="steps" v-if="detail.status<=30"><li v-for="n in [10,20,30]" :key="n" :class="{reached:detail.status>=n}">{{states[n]}}</li></ol>
    <p v-else>{{states[detail.status]}}</p>
    <p>买家 {{detail.buyer_nickname}} · 卖家 {{detail.seller_nickname}}</p>
    <p>{{detail.meet_place || '—'}} · {{date(detail.meet_time)}}</p>
    <div v-if="detail.status<=30" class="actions">
      <el-button :icon="ChatDotRound" :loading="busy" @click="contact(detail)">{{detail.buyer_id===me.id?'联系卖家':'联系买家'}}</el-button>
      <el-button v-if="canExport(detail)" :icon="Calendar" @click="exportMeeting(detail.id)">导出日历</el-button>
    </div>
    <p v-if="canExport(detail)" class="calendar-note">导入日历后预留 30 分钟，提前 30 分钟提醒。订单变更后请手动更新日历。</p>
    <div v-for="(entry,i) in detail.cases" :key="i"><p>仲裁申请 · {{entry.reason}}</p><p>{{entry.decision?(entry.decision==='cancel'?'取消订单':'恢复交易')+' · '+entry.remark:'等待管理员处理，请暂停交货'}}</p></div>
    <h3>订单动态</h3>
    <el-timeline><el-timeline-item v-for="entry in detail.timeline" :key="entry.id" :timestamp="new Date(entry.epoch*1000).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai'})">{{events[entry.event_type] ?? states[entry.to_status]}}</el-timeline-item></el-timeline>
  </template>
</el-dialog>
<el-dialog :model-value="Boolean(review)" @close="review=null" title="评价订单" width="min(450px,94vw)">
  <el-rate v-model="feedback.score"/><el-input v-model="feedback.content" type="textarea" maxlength="200" placeholder="填写评价"/>
  <template #footer><el-button type="primary" @click="evaluate">提交评价</el-button></template>
</el-dialog>
</template>
<style scoped>
.roles{display:flex;background:#f1f5f2;border-radius:10px;padding:4px;flex:none}
.roles button{flex:1;white-space:nowrap;border:none;background:none;color:#577064;padding:7px 14px;border-radius:7px;font-size:14px}
.roles button[aria-pressed=true]{background:#fff;box-shadow:0 1px 5px #224c321c;color:#155438;font-weight:600}
.order{margin:0 0 14px}
.order-actions{justify-content:flex-end}
.order-actions .el-checkbox{margin-right:0}
.page-title{flex-wrap:wrap}
.calendar-note{font-size:12px;line-height:1.6;color:#5c7267}
.order-top{margin-bottom:16px;font-size:14px}
.order-top small,.order-number{font-size:12px;overflow-wrap:anywhere}
.order-top small{flex:1}
.order-top strong{flex:none}
.meet,.meet span{display:flex;align-items:center;gap:6px}
.meet{flex-wrap:wrap;column-gap:22px;color:#466153;font-size:14px}
.meet span{min-width:0}
.meet svg{width:16px;height:16px;flex:none}
.hint{margin-right:auto}
.steps{display:flex;list-style:none;padding:0;gap:4px}
.steps li{flex:1;text-align:center;border-top:4px solid #e3ebe5;color:#75857b;padding:7px 0}
.steps .reached{border-color:#30815c;color:#246849}
@media(max-width:760px){
  .roles{width:100%;margin-bottom:5px}
  .roles button{padding:7px 4px;font-size:13px}
  .order .trade-info .trade-line{flex-wrap:wrap}
  .order-top small{font-size:11px}
  .order .hint{width:100%}
  .meet{font-size:12px}
}
</style>

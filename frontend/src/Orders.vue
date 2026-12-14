<script setup>
import {onMounted,reactive,ref} from 'vue';
import {ElMessage} from 'element-plus';
import api,{data,message} from './api';
import {usePagedList} from './usePagedList';
import ListPager from './ListPager.vue';
const props=defineProps({me:Object,initialId:Number});
const emit=defineEmits(['opened']);
const orders=usePagedList('/orders/mine',12), detail=ref(null), review=ref(null);
const filters=reactive({role:'all',status:null});
const busy=ref(false);
const feedback=reactive({score:5,content:''});
const states={10:'待确认',20:'待面交',30:'已完成',40:'已取消',50:'已关闭'};
const events={cancel_requested:'申请取消',cancel_rejected:'取消申请被拒绝',expire:'超时关闭'};
const date=value=>String(value??'—').replace('T',' ').slice(0,19);
function title(row) {
  try { return (typeof row.item_snapshot==='string'?JSON.parse(row.item_snapshot):row.item_snapshot)?.title ?? row.order_no; }
  catch { return row.order_no; }
}
async function safe(fn) { try {await fn();} catch(error) {ElMessage.error(message(error));} }
function filter() {return orders.load(1,filters);}
async function inspect(id) { detail.value=await data(api.get('/orders/'+id)); }
async function change(row,action,accept) {
  if(busy.value) return;
  busy.value=true;
  try {
    await api.post('/orders/'+row.id+'/'+action,accept===undefined?{}:{accept});
    ElMessage.success('订单已更新');
  } catch(error) {
    ElMessage.error(message(error));
    if(error.response?.status!==409) return;
  } finally {busy.value=false;}
  await orders.load();
  if(detail.value?.id===row.id) await safe(()=>inspect(row.id));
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
onMounted(()=>safe(async()=>{await filter();if(props.initialId){await inspect(props.initialId);emit('opened');}}));
</script>
<template>
<section class="panel">
  <div class="row"><h1>我的订单</h1><el-button :loading="orders.loading" @click="orders.load()">刷新</el-button></div>
  <div class="actions order-filters" role="group" aria-label="订单筛选">
    <el-button v-for="[role,label] in [['all','全部'],['buyer','我买到的'],['seller','我卖出的']]" :key="role"
      size="small" :type="filters.role===role?'primary':''" :aria-pressed="filters.role===role"
      @click="filters.role=role;filter()">{{label}}</el-button>
    <el-select v-model="filters.status" aria-label="订单状态" placeholder="全部状态" clearable @change="filter">
      <el-option v-for="(label,status) in states" :key="status" :value="Number(status)" :label="label"/>
    </el-select>
    <small v-if="!orders.loading&&!orders.error">共 {{orders.total}} 笔</small>
  </div>
  <p v-if="orders.loading" role="status">正在加载订单…</p>
  <p v-else-if="orders.error" role="alert">{{orders.error}}</p>
  <el-empty v-else-if="!orders.rows.length" description="暂无符合条件的订单"/>
  <article v-for="row in orders.rows" v-else :key="row.id" class="row">
    <div><strong>{{title(row)}}</strong><p>{{row.seller_id===me.id?'卖出':'买入'}} · {{states[row.status]}} · ¥{{row.deal_price}}</p><p>{{row.meet_place || '—'}} · {{date(row.meet_time)}}</p></div>
    <div class="actions" :inert="busy">
      <el-button @click="safe(()=>inspect(row.id))">详情</el-button>
      <el-button v-if="row.status===10&&row.seller_id===me.id" type="primary" @click="change(row,'confirm')">确认订单</el-button>
      <el-button v-if="row.status===20&&row.buyer_id===me.id&&!row.cancel_requested_by" type="primary" @click="change(row,'finish')">确认收货</el-button>
      <el-button v-if="row.status===10||(row.status===20&&!row.cancel_requested_by)" @click="change(row,'cancel')">{{row.status===20?'申请取消':'取消订单'}}</el-button>
      <template v-if="row.status===20&&row.cancel_requested_by">
        <small v-if="row.cancel_requested_by===me.id">等待对方处理取消请求</small>
        <template v-else><el-button @click="change(row,'cancel',true)">同意取消</el-button><el-button @click="change(row,'cancel',false)">拒绝取消</el-button></template>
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
    <strong>{{title(detail)}}</strong><p>{{states[detail.status]}} · ¥{{detail.deal_price}}</p>
    <p>买家 {{detail.buyer_nickname}} · 卖家 {{detail.seller_nickname}}</p>
    <p>{{detail.meet_place || '—'}} · {{date(detail.meet_time)}}</p>
    <el-timeline><el-timeline-item v-for="entry in detail.timeline" :key="entry.id" :timestamp="date(entry.created_at)">{{events[entry.event_type] ?? states[entry.to_status]}}</el-timeline-item></el-timeline>
  </template>
</el-dialog>
<el-dialog :model-value="Boolean(review)" @close="review=null" title="评价订单" width="min(450px,94vw)">
  <el-rate v-model="feedback.score"/><el-input v-model="feedback.content" type="textarea" maxlength="200" placeholder="填写评价"/>
  <template #footer><el-button type="primary" @click="evaluate">提交评价</el-button></template>
</el-dialog>
</template>
<style scoped>
.order-filters{margin:14px 0}
.order-filters .el-select{width:130px}
</style>

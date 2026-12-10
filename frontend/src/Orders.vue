<script setup>
import {onMounted,reactive,ref} from 'vue';
import {ElMessage} from 'element-plus';
import api,{data,message} from './api';
const props=defineProps({me:Object,initialId:Number});
const emit=defineEmits(['opened']);
const rows=ref([]), detail=ref(null), review=ref(null);
const feedback=reactive({score:5,content:''});
const states={10:'待确认',20:'待面交',30:'已完成',40:'已取消',50:'已关闭'};
const date=value=>String(value??'—').replace('T',' ').slice(0,19);
function title(row) {
  try { return (typeof row.item_snapshot==='string'?JSON.parse(row.item_snapshot):row.item_snapshot)?.title ?? row.order_no; }
  catch { return row.order_no; }
}
async function safe(fn) { try {await fn();} catch(error) {ElMessage.error(message(error));} }
async function load() { rows.value=await data(api.get('/orders/mine')); }
async function inspect(id) { detail.value=await data(api.get('/orders/'+id)); }
async function change(row,action,accept) {
  await safe(async()=>{
    await api.post('/orders/'+row.id+'/'+action,accept===undefined?{}:{accept});
    await load();if(detail.value?.id===row.id)await inspect(row.id);
    ElMessage.success('订单已更新');
  });
}
async function evaluate() {
  await safe(async()=>{
    await api.post('/reviews',{orderId:review.value.id,...feedback});
    review.value=null;ElMessage.success('评价已提交');
  });
}
onMounted(()=>safe(async()=>{await load();if(props.initialId){await inspect(props.initialId);emit('opened');}}));
</script>
<template>
<section class="panel">
  <h1>我的订单</h1><el-empty v-if="!rows.length" description="暂无订单"/>
  <article v-for="row in rows" :key="row.id" class="row">
    <div><strong>{{title(row)}}</strong><p>{{row.seller_id===me.id?'卖出':'买入'}} · {{states[row.status]}} · ¥{{row.deal_price}}</p><p>{{row.meet_place || '—'}} · {{date(row.meet_time)}}</p></div>
    <div class="actions">
      <el-button @click="safe(()=>inspect(row.id))">详情</el-button>
      <el-button v-if="row.status===10&&row.seller_id===me.id" type="primary" @click="change(row,'confirm')">确认订单</el-button>
      <el-button v-if="row.status===20&&row.buyer_id===me.id" type="primary" @click="change(row,'finish')">确认收货</el-button>
      <el-button v-if="row.status===10||(row.status===20&&!row.cancel_requested_by)" @click="change(row,'cancel')">{{row.status===20?'申请取消':'取消订单'}}</el-button>
      <template v-if="row.status===20&&row.cancel_requested_by">
        <small v-if="row.cancel_requested_by===me.id">等待对方处理取消请求</small>
        <template v-else><el-button @click="change(row,'cancel',true)">同意取消</el-button><el-button @click="change(row,'cancel',false)">拒绝取消</el-button></template>
      </template>
      <el-button v-if="row.status===30" @click="review=row;feedback.score=5;feedback.content=''">评价</el-button>
    </div>
  </article>
</section>
<el-dialog :model-value="Boolean(detail)" @close="detail=null" title="订单详情" width="min(500px,94vw)">
  <template v-if="detail">
    <strong>{{title(detail)}}</strong><p>{{states[detail.status]}} · ¥{{detail.deal_price}}</p>
    <p>{{detail.meet_place || '—'}} · {{date(detail.meet_time)}}</p>
    <el-timeline><el-timeline-item v-for="entry in detail.timeline" :key="entry.id" :timestamp="date(entry.created_at)">{{states[entry.to_status]}}</el-timeline-item></el-timeline>
  </template>
</el-dialog>
<el-dialog :model-value="Boolean(review)" @close="review=null" title="评价订单" width="min(450px,94vw)">
  <el-rate v-model="feedback.score"/><el-input v-model="feedback.content" type="textarea" maxlength="200" placeholder="填写评价"/>
  <template #footer><el-button type="primary" @click="evaluate">提交评价</el-button></template>
</el-dialog>
</template>

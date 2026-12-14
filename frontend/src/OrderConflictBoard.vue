<script setup>
import {onMounted,onUnmounted,ref} from 'vue';
import api,{data,message} from './api';

const ranges=[[1,'近 24 小时'],[7,'近 7 天'],[30,'近 30 天']];
const reasons={request_mismatch:'下单请求重复且信息不一致',item_unavailable:'商品当前不可购买',
  seller_unavailable:'卖家账号不可用',invalid_transition:'当前状态不支持该操作',cancel_pending:'存在待处理的取消申请',
  confirmation_expired:'确认订单时已超时',state_changed:'订单或商品状态已变化'};
const actions={create:'下单',confirm:'确认订单',finish:'确认收货',cancel:'取消订单',transition:'变更订单状态',expire:'超时关单'};
const orders={10:'待确认',20:'待面交',30:'已完成',40:'已取消',50:'已关闭'};
const items=['草稿','在售','已预订','已售','已下架','待审核','审核驳回','已删除'];
const date=new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',dateStyle:'short',timeStyle:'medium',hourCycle:'h23'});
const days=ref(7), board=ref(null), loading=ref(false), error=ref('');
let requestId=0;

async function load(range=days.value) {
  const request=++requestId;
  days.value=range;
  loading.value=true;
  error.value='';
  try {
    const result=await data(api.get('/admin/order-conflicts',{params:{days:range}}));
    if(request===requestId) board.value=result;
  } catch(e) {
    if(request===requestId) error.value=message(e);
  } finally {
    if(request===requestId) loading.value=false;
  }
}
onMounted(()=>load());
onUnmounted(()=>{requestId++;});
</script>

<template>
  <section aria-label="订单状态冲突看板">
    <h2>订单状态冲突看板</h2>
    <div class="actions" role="group" aria-label="统计时间">
      <el-button v-for="[value,label] in ranges" :key="value" size="small"
        :type="days===value?'primary':''" :aria-pressed="days===value" @click="load(value)">{{label}}</el-button>
      <el-button size="small" @click="load()">刷新</el-button>
    </div>
    <p v-if="loading" role="status">正在加载冲突数据…</p>
    <p v-else-if="error" role="alert">{{error}}</p>
    <template v-else-if="board">
      <dl class="conflict-summary">
        <div><dt>被拒绝的状态冲突</dt><dd>{{board.total}}</dd></div>
        <div><dt>当前订单与商品不一致</dt><dd>{{board.anomalyCount}}</dd></div>
      </dl>

      <h2>冲突原因</h2>
      <ul v-if="board.reasons.length" class="conflict-reasons">
        <li v-for="row in board.reasons" :key="row.reason">
          <div><span>{{reasons[row.reason] ?? row.reason}}</span><strong>{{row.total}} 次</strong></div>
          <el-progress :percentage="Math.round(100*row.total/board.total)" :show-text="false"/>
        </li>
      </ul>
      <p v-else>所选时间内暂无冲突记录。</p>

      <h2>最近冲突</h2>
      <p v-if="board.total>board.recent.length">显示最近 {{board.recent.length}} 条</p>
      <article v-for="event in board.recent" :key="event.id" class="row">
        <div>
          <strong>{{actions[event.action] ?? event.action}} · {{reasons[event.reason] ?? event.detail}}</strong>
          <p>{{event.title ?? ('商品 #' + event.item_id)}}<span v-if="event.order_id"> · 订单 {{event.order_no ?? ('#'+event.order_id)}}</span></p>
          <p v-if="event.order_status!=null">{{orders[event.order_status] ?? event.order_status}} → {{orders[event.requested_status] ?? event.requested_status}}</p>
          <p v-else-if="event.item_status!=null">当时商品状态 {{items[event.item_status] ?? event.item_status}}</p>
        </div>
        <div class="conflict-id">
          <p>{{date.format(event.occurred_epoch*1000)}}</p>
          <small v-if="event.trace_id">请求 ID {{event.trace_id}}</small>
        </div>
      </article>
      <p v-if="!board.recent.length">暂无事件明细。</p>

      <h2>当前状态异常</h2>
      <p v-if="board.anomalyCount>board.anomalies.length">显示 {{board.anomalies.length}} 条，请按商品编号核查。</p>
      <article v-for="row in board.anomalies" :key="row.item_id" class="row">
        <div>
          <strong>{{row.title ?? ('商品 #'+row.item_id)}}</strong>
          <p>商品 #{{row.item_id}} · {{row.item_status==null?'缺少商品记录':items[row.item_status]}}</p>
        </div>
        <p v-if="row.order_id">订单 {{row.order_no ?? ('#'+row.order_id)}} · {{orders[row.order_status] ?? row.order_status}}</p>
        <p v-else>已预订商品缺少有效订单</p>
      </article>
      <p v-if="!board.anomalies.length">当前未发现订单与商品状态不一致。</p>
    </template>
  </section>
</template>

<style scoped>
.conflict-summary{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:12px}
.conflict-summary div{padding:14px;border-radius:10px;background:#f0f6ef}
.conflict-summary dd{margin:4px 0 0;font-size:1.7rem;font-weight:700}
.conflict-reasons{display:grid;gap:10px;max-width:640px;padding:0;list-style:none}
.conflict-reasons li>div:first-child{display:flex;justify-content:space-between;gap:12px;margin-bottom:4px}
.conflict-id{overflow-wrap:anywhere;color:#56695f}
</style>

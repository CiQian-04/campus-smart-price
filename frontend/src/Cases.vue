<script setup>
import {ref,onMounted} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import api,{data,message} from './api';
defineProps({me:Object});
const rows=ref([]),busy=ref(false),history=ref(false);
async function load(){
  busy.value=true;
  try{rows.value=await data(api.get('/orders/cases'));}
  catch(e){ElMessage.error(message(e));}
  finally{busy.value=false;}
}
async function resolve(row,cancel){
  try{
    const {value}=await ElMessageBox.prompt(cancel?'订单将取消，商品恢复在售。请填写核实情况和理由。':'订单将恢复待面交，原取消申请将清除。请填写理由。','处理订单 '+row.order_no,{
      confirmButtonText:'确定',cancelButtonText:'取消',inputType:'textarea',inputValidator:v=>Boolean(v?.trim()&&v.length<=300)||'请填写 1 至 300 字'
    });
    await api.post('/orders/'+row.order_id+'/resolve',{caseId:row.id,cancel,remark:value,responsibleId:cancel?row.responsibleId:null});
    ElMessage.success('处理结果已发送给双方');
    await load();
  }catch(e){if(!['close','cancel'].includes(e)) ElMessage.error(message(e));}
}
onMounted(load);
</script>
<template>
<div class="actions"><el-checkbox v-model="history">包含已处理</el-checkbox><el-button :loading="busy" @click="load">刷新</el-button></div>
<p v-if="!busy&&!rows.some(row=>history||!row.decision)">暂无待处理仲裁</p>
<article v-for="row in rows.filter(r=>history||!r.decision)" :key="row.id" class="row">
  <div><strong>{{row.title}} · ¥{{row.deal_price}}</strong><p>{{row.order_no}} · 买家 {{row.buyer}} · 卖家 {{row.seller}}</p>
  <p>{{row.meet_place}} · {{row.meet_time?.replace('T',' ')}}</p>
  <p>{{!row.applicant_id?'系统转入':row.applicant_id===row.buyer_id?'买家申请':'卖家申请'}} · {{row.reason}}</p>
  <p v-if="row.decision">{{row.decision==='cancel'?'已取消':'恢复交易'}} · {{row.remark}}</p></div>
  <template v-if="!row.decision">
    <small v-if="[row.buyer_id,row.seller_id].includes(me.id)">请其他管理员处理本人的订单</small>
    <div v-else class="actions">
      <select v-model="row.responsibleId" aria-label="取消交易时判定违约方">
        <option :value="undefined">取消时不扣分</option><option :value="row.buyer_id">买家违约 −10</option><option :value="row.seller_id">卖家违约 −10</option>
      </select><el-button @click="resolve(row,false)">恢复交易</el-button><el-button type="danger" @click="resolve(row,true)">取消订单</el-button></div>
  </template>
</article>
</template>

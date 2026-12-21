<script setup>
import {ref} from 'vue';
import {ElMessage} from 'element-plus';
import api,{data,message} from './api';
import {saveReport} from './reports';
const busy=ref('');
const reports=[
  {key:'orders',name:'交易记录',note:'全部订单及锁定估价、成交反馈状态',
   columns:{id:'订单ID',item_id:'商品ID',buyer_id:'买家ID',seller_id:'卖家ID',status:'状态',deal_price:'订单金额（元）',created_at:'创建时间',finished_at:'完成时间',quote_price:'建议价（元）',quote_source:'报价来源',model_version:'模型版本',feedback_state:'反馈状态'}},
  {key:'users',name:'用户统计',note:'全部账号的角色、认证、信用和成交笔数，仅用编号标识用户',
   columns:{id:'用户ID',role:'角色',auth_status:'认证状态',status:'账号状态',credit_score:'信用分',deal_count:'成交笔数',created_at:'注册时间'}},
  {key:'quality',name:'估价效果',note:'最近一次统计的 30 天平台反馈，按品类、报价来源和版本汇总，剔除模拟反馈',
   columns:{report_day:'统计日',category:'品类',category_id:'品类ID',quote_source:'报价来源',model_version:'模型版本',valid_count:'有效笔数',missing_count:'缺报价笔数',anomaly_count:'异常笔数',mae:'MAE（元）',mape:'MAPE（比例）',picp:'覆盖率（比例）',avg_width:'平均区间宽度（元）'}}
];
function format(row,key,type){
  const value=row[key];
  if(type==='orders'&&key==='status') return ({10:'待确认',20:'待面交',30:'已完成',40:'已取消',50:'已关闭'})[value]??value;
  if(type==='users'){
    if(key==='role') return value===1?'管理员':'用户';
    if(key==='status') return value?'封禁':'正常';
    if(key==='auth_status') return ['未认证','待审核','已认证','已驳回'][value]??value;
  }
  return value;
}
async function download(report){
  busy.value=report.key;
  try{
    const rows=await data(api.get('/admin/reports/export/'+report.key));
    if(!rows.length) return ElMessage.info('暂无可导出的记录');
    const keys=Object.keys(report.columns);
    saveReport(report.name,Object.values(report.columns),rows.map(row=>keys.map(k=>format(row,k,report.key))));
  }catch(e){ElMessage.error(message(e))}
  finally{busy.value=''}
}
</script>
<template>
  <article class="row" v-for="report in reports" :key="report.key">
    <div><b>{{report.name}}</b><p>{{report.note}}</p></div>
    <el-button :disabled="!!busy" :loading="busy===report.key" @click="download(report)">导出 CSV</el-button>
  </article>
  <p>当前模型的离线测试集指标可在「估价效果 → 模型测试集」导出。</p>
</template>

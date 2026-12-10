<script setup>
import {ref,onMounted} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import api,{data,message} from './api';
const props=defineProps({me:Object});
const panels=[['dashboard','数据看板'],['verifications','认证审核'],['items/pending','商品审核'],['users','用户管理'],['reports','举报处理'],['price-alerts','价格预警'],['model-versions','模型版本']];
const counts={onSale:'在售',dealsToday:'今日成交',pendingReports:'待处理举报',pendingAuth:'待审核认证',pendingItems:'待审核商品'};
const current=ref('dashboard'), rows=ref(null);
async function load(path=current.value) {
  current.value=path;
  try { rows.value=await data(api.get('/admin/'+path)); }
  catch(error) { ElMessage.error(message(error)); }
}
async function act(path,body,reason=false) {
  try {
    if(reason) body.reason=(await ElMessageBox.prompt('请填写理由','审核意见')).value;
    await api.post('/admin/'+path,body);
    ElMessage.success('操作成功');
    await load();
  } catch(error) {
    if(!['close','cancel'].includes(error)) ElMessage.error(message(error));
  }
}
onMounted(()=>load());
</script>

<template>
<section class="panel">
  <h1>管理后台</h1>
  <div class="actions"><el-button v-for="[path,label] in panels" :key="path" :type="path===current?'primary':''" @click="load(path)">{{label}}</el-button></div>
  <div v-if="current==='dashboard' && rows" class="actions"><p v-for="(value,key) in rows" :key="key">{{counts[key]}} {{value}}</p></div>
  <el-empty v-if="Array.isArray(rows) && !rows.length" description="暂无记录"/>
  <article v-for="row in Array.isArray(rows)?rows:[]" :key="row.id ?? row.version" class="row">
    <template v-if="current==='verifications'">
      <span>{{row.real_name}} · {{row.student_no}}</span>
      <div class="actions"><el-button @click="act('verifications/'+row.id,{status:1})">通过</el-button>
        <el-button @click="act('verifications/'+row.id,{status:2},true)">驳回</el-button></div>
    </template>
    <template v-if="current==='items/pending'">
      <div><strong>{{row.title}}</strong><p>¥{{row.price}} · {{row.nickname}}</p><p>{{row.description}}</p></div>
      <div class="actions"><el-button @click="act('items/'+row.id+'/audit',{approved:true})">上架</el-button>
        <el-button @click="act('items/'+row.id+'/audit',{approved:false},true)">驳回</el-button></div>
    </template>
    <template v-if="current==='users'">
      <span>{{row.nickname}} · {{row.student_no}} · 信用 {{row.credit_score}} · {{row.status?'已封禁':'正常'}}</span>
      <el-button :disabled="row.id===props.me.id" @click="act('users/'+row.id+'/ban',{banned:!row.status})">{{row.status?'解封':'封禁'}}</el-button>
    </template>
    <template v-if="current==='reports'">
      <div>{{row.reporter}} · {{['','商品','用户','评价'][row.target_type]}} #{{row.target_id}} · {{['待处理','成立','不成立'][row.status]}}<p>{{row.description}}</p></div>
      <div v-if="row.status===0" class="actions"><el-button @click="act('reports/'+row.id+'/handle',{status:1})">成立</el-button>
        <el-button @click="act('reports/'+row.id+'/handle',{status:2})">不成立</el-button></div>
    </template>
    <template v-if="current==='price-alerts'">
      <span>{{row.title}} · 标价 ¥{{row.price}} · 建议 ¥{{row.p10}}–{{row.p90}} · 偏离 {{Math.round(row.deviation*100)}}%</span>
      <el-button @click="act('items/'+row.id+'/offline',{})">下架</el-button>
    </template>
    <template v-if="current==='model-versions'">{{row.version}} · {{row.sample_size}} 条训练样本 · {{row.first_seen}}</template>
  </article>
</section>
</template>

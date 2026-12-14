<script setup>
import {ref,onMounted,onUnmounted} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import api,{data,message} from './api';
import AdminItems from './AdminItems.vue';
import OrderConflictBoard from './OrderConflictBoard.vue';
const props=defineProps({me:Object});
const panels=[['dashboard','数据看板'],['verifications','认证审核'],['items/pending','商品审核'],['items','商品管理'],['users','用户管理'],['reports','举报处理'],['price-alerts','价格预警'],['model-versions','模型版本'],['pricing-quality','估价效果'],['order-conflicts','订单冲突'],['ops','运行监控']];
const counts={onSale:'在售',dealsToday:'今日成交',pendingReports:'待处理举报',pendingAuth:'待审核认证',pendingItems:'待审核商品'};
const current=ref('dashboard'), rows=ref(null), loading=ref(false), loadError=ref('');
const auditId=ref(''), quoteAudit=ref(null);
const advice={collect_samples:'积累样本',evaluate_candidate:'评估候选模型',review_retraining:'复核并考虑重训',monitor:'持续观察'};
const pct=value=>value==null?'—':(value*100).toFixed(1)+'%';
const amount=value=>value==null?'—':'¥'+Number(value).toFixed(2);
async function auditQuote() {
  if(!/^[1-9]\d*$/.test(auditId.value)) {ElMessage.error('请输入估价编号');return;}
  try{quoteAudit.value=await data(api.get('/admin/pricing-quotes/'+auditId.value));}
  catch(error){ElMessage.error(message(error));}
}
const photoUrl=ref(''), photoDialog=ref(false), photoLoading=ref(false);
let photoRequest=0;
let panelRequest=0;
async function load(path=current.value) {
  const request=++panelRequest;
  current.value=path;
  rows.value=null;
  loadError.value='';
  if(path==='items'||path==='order-conflicts') {
    loading.value=false;
    return;
  }
  loading.value=true;
  try {
    const result=await data(api.get('/admin/'+path));
    if(request===panelRequest) rows.value=result;
  } catch(error) {
    if(request===panelRequest) loadError.value=message(error);
  } finally {
    if(request===panelRequest) loading.value=false;
  }
}
async function act(path,body,reason=false) {
  const panel=current.value;
  try {
    if(reason) body.reason=(await ElMessageBox.prompt('请填写理由','审核意见')).value;
    await api.post('/admin/'+path,body);
    ElMessage.success('操作成功');
    if(current.value===panel) await load(panel);
  } catch(error) {
    if(!['close','cancel'].includes(error)) ElMessage.error(message(error));
  }
}
function closePhoto() {
  photoRequest++;
  photoDialog.value=false;
  photoLoading.value=false;
  if(photoUrl.value) URL.revokeObjectURL(photoUrl.value);
  photoUrl.value='';
}
async function viewCard(id) {
  closePhoto();
  const request=++photoRequest;
  photoDialog.value=true;
  photoLoading.value=true;
  try {
    const response=await api.get('/admin/verifications/'+id+'/photo',{responseType:'blob'});
    if(request===photoRequest) photoUrl.value=URL.createObjectURL(response.data);
  } catch(error) {
    if(request===photoRequest) {
      closePhoto();
      ElMessage.error(error.response?.status===404?'该申请没有待审照片':'无法查看学生证照片');
    }
  } finally {
    if(request===photoRequest) photoLoading.value=false;
  }
}
onMounted(()=>load());
onUnmounted(()=>{
  panelRequest++;
  closePhoto();
});
</script>

<template>
<section class="panel">
  <h1>管理后台</h1>
  <div class="actions"><el-button v-for="[path,label] in panels" :key="path" :type="path===current?'primary':''" @click="load(path)">{{label}}</el-button></div>
  <AdminItems v-if="current==='items'"/>
  <OrderConflictBoard v-if="current==='order-conflicts'"/>
  <p v-if="loading" role="status">正在加载…</p>
  <div v-else-if="loadError" class="actions"><p role="alert">{{loadError}}</p><el-button @click="load()">重试</el-button></div>
  <div v-if="current==='dashboard' && rows" class="actions"><p v-for="(value,key) in rows" :key="key">{{counts[key]}} {{value}}</p></div>
  <div v-if="current==='ops' && rows" class="ops-details">
    <p>请求 {{rows.httpRequests}} · 客户端错误 {{rows.httpClientErrors}} · 服务错误率 {{pct(rows.httpServerErrorRate)}}</p>
    <p>模型命中率 {{pct(rows.pricingModelRate)}} · 非模型报价 {{pct(rows.pricingFallbackRate)}} · 平均估价 {{rows.pricingAvgMs?.toFixed(1)}} 毫秒</p>
    <p>订单状态冲突 {{rows.orderConflicts}} · 商品订单不一致 {{rows.orderStateAnomalies}}</p>
    <el-button size="small" @click="load('order-conflicts')">查看订单冲突</el-button>
  </div>
  <template v-if="current==='pricing-quality'">
    <p>按品类、报价来源和模型版本统计近 30 天成交。缺报价或异常成交单独计数。</p>
    <form class="actions" @submit.prevent="auditQuote"><el-input v-model="auditId" placeholder="估价记录编号"/><el-button native-type="submit">复核估价记录</el-button></form>
  </template>
  <el-empty v-if="Array.isArray(rows) && !rows.length" description="暂无记录"/>
  <article v-for="row in Array.isArray(rows)?rows:[]" :key="row.id ?? row.version" class="row">
    <template v-if="current==='verifications'">
      <span>{{row.real_name}} · {{row.student_no}}<small v-if="!row.has_photo"> · 历史申请未上传照片</small></span>
      <div class="actions">
        <el-button v-if="row.has_photo" @click="viewCard(row.id)">查看学生证</el-button>
        <el-button @click="act('verifications/'+row.id,{status:1})">通过</el-button>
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
    <div v-if="current==='pricing-quality'">
      <strong>{{row.category_name ?? row.category_id}} · {{row.quote_source}} · {{row.model_version}} · {{advice[row.recommendation]}}</strong>
      <p>有效 {{row.valid_count}} 笔 · 缺报价 {{row.missing_count}} 笔 · 异常 {{row.anomaly_count}} 笔</p>
      <p>平均绝对误差 {{amount(row.mae)}} · MAPE {{pct(row.mape)}} · 覆盖率 {{pct(row.picp)}} · 平均区间宽度 {{amount(row.avg_width)}}</p>
    </div>
  </article>
</section>
<el-dialog v-model="photoDialog" title="学生证审核照片" width="min(720px,94vw)" @close="closePhoto">
  <p v-if="photoLoading" role="status">正在加载照片…</p>
  <img v-if="photoUrl" :src="photoUrl" class="student-card-review" alt="待审学生证照片">
</el-dialog>
<el-dialog :model-value="Boolean(quoteAudit)" title="估价记录" width="min(720px,94vw)" @close="quoteAudit=null">
  <template v-if="quoteAudit">
    <p>报价来源 {{quoteAudit.source}} · 模型版本 {{quoteAudit.model_version || '—'}} · 特征版本 {{quoteAudit.feature_version || '—'}}</p>
    <p>建议价 {{amount(quoteAudit.p50)}} · 参考区间 {{amount(quoteAudit.p10)}}–{{amount(quoteAudit.p90)}}</p>
    <pre class="quote-audit-json">{{quoteAudit.feature_json}}</pre>
  </template>
</el-dialog>
</template>

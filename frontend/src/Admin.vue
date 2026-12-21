<script setup>
import {ref,onMounted,onUnmounted} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import {DataBoard,Postcard,DocumentChecked,Goods,User,ChatDotSquare,Warning,
  Collection,TrendCharts,Switch,Monitor} from '@element-plus/icons-vue';
import api,{data,message} from './api';
import AdminDashboard from './AdminDashboard.vue';
import AdminItems from './AdminItems.vue';
import OrderConflictBoard from './OrderConflictBoard.vue';
import Maintenance from './Maintenance.vue';
import Cases from './Cases.vue';
import ModelEvaluation from './ModelEvaluation.vue';
import ReportDownloads from './ReportDownloads.vue';
import {Download} from '@element-plus/icons-vue';
const props=defineProps({me:Object});
const panels=[
  ['dashboard','数据看板',DataBoard,'工作台'],
  ['downloads','报表导出',Download],['manage','基础维护与日志',Collection],
  ['verifications','认证审核',Postcard,'社区与交易'],['items/pending','商品审核',DocumentChecked],
  ['items','商品管理',Goods],['cases','交易仲裁',Switch],['users','用户管理',User],['reports','举报处理',ChatDotSquare],
  ['price-alerts','价格预警',Warning,'智能估价'],['model-versions','模型版本',Collection],
  ['pricing-quality','估价效果',TrendCharts],['order-conflicts','订单冲突',Switch,'系统监控'],['ops','运行监控',Monitor]
];
const dashboardDays=ref(7);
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
  if(['cases','dashboard','items','order-conflicts','downloads','manage'].includes(path)) {
    loading.value=false;
    return;
  }
  loading.value=true;
  try {
    const result=await data(api.get('/admin/'+path));
    if(request===panelRequest) rows.value=path==='model-versions'?result.map(row=>{
      const meta=typeof row.metrics==='string'?JSON.parse(row.metrics):row.metrics;
      return {...row,meta};
    }):result;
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
<div class="admin-layout">
  <nav class="admin-nav" aria-label="后台功能">
    <template v-for="[path,label,icon,group] in panels" :key="path">
      <small v-if="group">{{group}}</small>
      <button :aria-current="path===current?'page':undefined" @click="load(path)">
        <component :is="icon" aria-hidden="true"/>{{label}}
      </button>
    </template>
  </nav>
  <AdminDashboard v-if="current==='dashboard'" v-model:days="dashboardDays" @open="load"/>
  <section v-else class="panel admin-detail">
  <h1 v-if="current!=='order-conflicts'">{{panels.find(p=>p[0]===current)?.[1]}}</h1>
  <Cases v-if="current==='cases'" :me="me"/>
  <AdminItems v-if="current==='items'"/>
  <Maintenance v-if="current==='manage'"/>
  <ReportDownloads v-if="current==='downloads'"/>
  <OrderConflictBoard v-if="current==='order-conflicts'"/>
  <p v-if="loading" role="status">正在加载…</p>
  <div v-else-if="loadError" class="actions"><p role="alert">{{loadError}}</p><el-button @click="load()">重试</el-button></div>
  <div v-if="current==='ops' && rows" class="ops-details">
    <p>请求 {{rows.httpRequests}} · 客户端错误 {{rows.httpClientErrors}} · 服务错误率 {{pct(rows.httpServerErrorRate)}}</p>
    <p>模型命中率 {{pct(rows.pricingModelRate)}} · 非模型报价 {{pct(rows.pricingFallbackRate)}} · 平均估价 {{rows.pricingAvgMs?.toFixed(1)}} 毫秒</p>
    <p>订单状态冲突 {{rows.orderConflicts}} · 商品订单不一致 {{rows.orderStateAnomalies}}</p>
    <el-button size="small" @click="load('order-conflicts')">查看订单冲突</el-button>
  </div>
  <template v-if="current==='pricing-quality'">
    <ModelEvaluation/>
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
      <div>{{row.reporter}} · {{['','商品','用户','评价'][row.target_type]}} #{{row.target_id}} · {{['待处理','成立','不成立'][row.status]}} · {{['','虚假信息','违规商品','欺诈','骚扰辱骂','其他'][row.reason_type]}}<p>{{row.description}}</p></div>
      <div v-if="row.status===0" class="actions"><el-button @click="act('reports/'+row.id+'/handle',{status:1})">成立</el-button>
        <el-button @click="act('reports/'+row.id+'/handle',{status:2})">不成立</el-button></div>
    </template>
    <template v-if="current==='price-alerts'">
      <span>{{row.title}} · 标价 ¥{{row.price}} · 建议 ¥{{row.p10}}–{{row.p90}} · 偏离 {{Math.round(row.deviation*100)}}% · 7 天改价 {{row.changes7}} 次 {{row.status===5?"待审核":""}}</span>
      <el-button v-if="row.status===1" @click="act('items/'+row.id+'/offline',{})">下架</el-button>
    </template>
    <template v-if="current==='model-versions'"><div><strong>{{row.version}}</strong> · {{row.sample_size}} 条训练样本
      <p>{{row.meta.trained_at?'训练时间 '+row.meta.trained_at:'首次记录 '+row.first_seen}} · {{row.meta.passed?'已通过生产门槛':'未确认生产资格'}}</p>
      <p v-if="row.meta.summary">MAPE {{pct(row.meta.summary.mape)}} · PICP {{pct(row.meta.summary.picp)}} · MAE ¥{{row.meta.summary.mae?.toFixed(2)}}</p>
      </div></template>
    <div v-if="current==='pricing-quality'">
      <strong>{{row.category_name ?? row.category_id}} · {{row.quote_source}} · {{row.model_version}} · {{advice[row.recommendation]}}</strong>
      <p>有效 {{row.valid_count}} 笔 · 缺报价 {{row.missing_count}} 笔 · 异常 {{row.anomaly_count}} 笔</p>
      <p>平均绝对误差 {{amount(row.mae)}} · MAPE {{pct(row.mape)}} · 覆盖率 {{pct(row.picp)}} · 平均区间宽度 {{amount(row.avg_width)}}</p>
    </div>
  </article>
</section>
</div>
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
<style scoped>
.admin-layout{display:grid;grid-template-columns:174px minmax(0,1fr);gap:26px;align-items:start}
.admin-nav{width:100%;display:flex;flex-direction:column;gap:3px;padding:12px;margin:0;background:white;border:1px solid #dfe9e3;border-radius:15px}
.admin-nav small{font-size:12px;font-weight:600;color:#6c8177;padding:15px 13px 7px}
.admin-nav small:first-child{padding-top:5px}
.admin-nav button{display:flex;gap:11px;align-items:center;padding:11px 14px;font-size:14px;border-radius:9px;color:#455c51}
.admin-nav svg{width:18px;height:18px}
.admin-nav button:hover{background:#f2f7f4}
.admin-nav button[aria-current]{background:#e1f2e9;color:#116242;font-weight:700}
.admin-detail{min-width:0;overflow-wrap:anywhere}
@media(max-width:1000px){
  .admin-layout{grid-template-columns:minmax(0,1fr);gap:16px}
  .admin-nav{display:grid;grid-template-columns:repeat(6,minmax(0,1fr));padding:6px}
  .admin-nav small,.admin-nav svg{display:none}
  .admin-nav button{padding:8px 0;justify-content:center;font-size:13px}
}
@media(max-width:640px){.admin-nav{grid-template-columns:repeat(4,minmax(0,1fr))}}
</style>

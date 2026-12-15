<script setup>
import {computed,onMounted,onUnmounted,ref} from 'vue';
import api,{data,message} from './api';
const props=defineProps({categories:Array,labels:Array});
const emit=defineEmits(['close','reuse']);
const rows=ref([]),loading=ref(true),pending=ref(null),error=ref(''),category=ref('');
const abort=new AbortController();
onUnmounted(()=>abort.abort());
const filtered=computed(()=>rows.value.filter(q=>!category.value||q.category===category.value));
const categoryNames=computed(()=>[...new Set(rows.value.map(q=>q.category).filter(Boolean))]);
const money=new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'});
const time=t=>new Date(t*1000).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai'});
async function load(){
  error.value='';loading.value=true;
  try{rows.value=await data(api.get('/users/me/quotes',{signal:abort.signal}));}
  catch(e){error.value=message(e);}
  finally{loading.value=false;}
}
async function reuse(row){
  if(pending.value) return;
  pending.value=row.id;error.value='';
  try{
    const record=await data(api.get('/price/quotes/'+row.id,{signal:abort.signal}));
    if(abort.signal.aborted) return;
    const f=typeof record.feature_json==='string'?JSON.parse(record.feature_json):record.feature_json;
    if(!f||!props.categories.some(c=>c.id===Number(f.category_id))||
        !props.labels[f.condition_lvl]||!(Number(row.p50)>0))
      throw new Error('该记录的品类或成色已失效，请选择其他记录');
    const form={categoryId:Number(f.category_id),conditionLvl:Number(f.condition_lvl),
      usedMonths:Number(f.used_months??0),originalPrice:Number(f.original_price)||undefined,
      accessories:Number(f.accessories??2),inWarranty:f.in_warranty===true};
    emit('reuse',{form,base:{...row,date:time(row.epoch),extra:Boolean(f.title||f.description||f.has_photo||f.brand||f.campus)}});
  }catch(e){error.value=message(e);}
  finally{pending.value=null;}
}
onMounted(load);
</script>
<template>
<el-dialog :model-value="true" @close="emit('close')" title="估价记录" width="min(620px,94vw)" top="8vh">
  <p v-if="loading">正在加载…</p>
  <p v-if="error" role="alert">{{error}} <el-button text @click="load">重试</el-button></p>
  <template v-if="rows.length">
    <div class="history-head">
      <small>最近 50 次估价 · 包含发布时的报价</small>
      <el-select v-model="category" clearable placeholder="全部品类" aria-label="筛选估价品类">
        <el-option v-for="name in categoryNames" :key="name" :label="name" :value="name"/>
      </el-select>
    </div>
    <div class="records">
      <article v-for="q in filtered" :key="q.id">
        <div class="line"><strong>{{q.category||'历史商品'}} · {{money.format(q.p50)}}</strong>
          <small>{{({model:'模型',baseline:'规则基线',similar:'相似商品'})[q.source]||q.source}}</small>
        </div>
        <p>原价 {{Number(q.original)>0?money.format(q.original):'未填写'}} · {{q.months??'—'}} 个月 · {{labels[q.grade]||'未标注成色'}}</p>
        <p>参考区间 {{money.format(q.p10)}}–{{money.format(q.p90)}} <span v-if="Number(q.original)>0"> · 保值率 {{(100*q.p50/q.original).toFixed(1)}}%</span></p>
        <div class="line"><small>{{time(q.epoch)}}</small>
          <el-button :loading="pending===q.id" :disabled="!!pending" @click="reuse(q)">带入对比</el-button>
        </div>
      </article>
    </div>
    <small>带入会替换当前估价表单，不会修改已发布的商品。</small>
  </template>
  <el-empty v-else-if="!loading&&!error" description="暂无估价记录"/>
</el-dialog>
</template>
<style scoped>
.history-head,.line{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.history-head .el-select{width:135px}
.records{overflow:auto;max-height:53dvh;margin:12px 0}
article{padding:16px 8px;border-top:1px solid #e0ebe4}
strong{font-size:17px;color:#1b6646}
small{color:#5c746a}
p{line-height:1.6}
[role=alert]{color:#aa4828}
</style>

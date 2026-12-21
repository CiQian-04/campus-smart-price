<script setup>
import {computed,onMounted,ref,watch} from 'vue';
import {ElRadioGroup,ElRadioButton} from 'element-plus';
import api,{data,message} from './api';
import ValueCurve from './ValueCurve.vue';
import {saveReport} from './reports';
const result=ref(null),error=ref(''),mode=ref('test'),page=ref(1),category=ref('');
const model=computed(()=>result.value?.model);
const names=computed(()=>Object.fromEntries(result.value.categories.map(c=>[c.id,c.name])));
const offline=computed(()=>mode.value==='test');
const deals=computed(()=>result.value.deals.filter(d=>d.state===mode.value));
const stats=computed(()=>{
  if(offline.value) return model.value?.categories??{};
  const groups={};
  for(const row of deals.value){
    const g=groups[row.category]??={count:0,sum:0,absolute:0,eligible:0};
    const delta=Math.abs(row.actual-row.predicted);
    g.count++;
    if(row.actual>=5){g.sum+=delta/row.actual;g.eligible++;}
    g.absolute+=delta;
    g.mape=g.eligible?g.sum/g.eligible:null;
    g.mae=g.absolute/g.count;
  }
  return groups;
});
const samples=computed(()=>(offline.value?model.value?.examples??[]:deals.value)
  .filter(d=>!category.value||String(d.category)===category.value));
const visible=computed(()=>samples.value.slice((page.value-1)*6,page.value*6));
const maximum=computed(()=>Math.max(1,...samples.value.flatMap(d=>[d.actual,d.predicted])));
const histogram=computed(()=>{
  const residuals=samples.value.map(r=>r.predicted-r.actual);
  const step=Math.max(1,Math.ceil(Math.max(0,...residuals.map(Math.abs))/5));
  const bins=Array.from({length:10},(_,i)=>({start:(i-5)*step,end:(i-4)*step,count:0}));
  for(const delta of residuals) bins[Math.min(9,5+Math.floor(delta/step))].count++;
  const max=Math.max(1,...bins.map(b=>b.count));
  return bins.map(b=>({...b,height:b.count/max*94}));
});
const errorScale=computed(()=>Math.max(.2,...Object.values(stats.value).map(g=>g.mape??0)));
const summary=computed(()=>category.value?stats.value[category.value]:model.value?.metrics);
const sources={baseline:'规则基线',similar:'相似商品',model:'LightGBM'};
const pct=v=>v==null?'—':(v*100).toFixed(2)+'%';
const money=v=>'¥'+Number(v).toFixed(2);
watch(mode,()=>{category.value='';page.value=1});
watch(category,()=>{page.value=1});
async function load(){
  error.value='';
  try{
    result.value=await data(api.get('/admin/evaluation'));
    if(!model.value?.available) mode.value='valid';
  }catch(e){error.value=message(e)}
}
onMounted(load);
function download(){
  const entries=Object.entries(stats.value).filter(([id])=>!category.value||category.value===id);
  saveReport('模型测试集评估',['模型版本','全测试集来源','品类','样本量','MAE（元）','MAPE','区间覆盖率','基线MAPE'],
    entries.map(([id,g])=>[model.value.version,JSON.stringify(model.value.sources),names.value[id]??id,g.count,g.mae,g.mape,g.picp,g.baseline_mape]));
}
</script>
<template>
  <p v-if="error" role="alert">{{error}} <el-button @click="load">重试</el-button></p>
  <p v-else-if="!result">正在读取评估数据…</p>
  <div v-else class="evaluation">
    <p v-for="w in result.warnings" :key="w.kind+String(w.category)" role="alert" style="color:#ae3524">
      真实交易预警 · {{({coverage:'近 7 天覆盖率低于 70%',bias:'连续两周平均偏差超过 10%',category:'近 30 天品类偏差超过 25%'})[w.kind]}}
      {{names[w.category]}} · {{pct(w.metric)}}（{{w.samples}} 笔）</p>
    <div class="actions">
      <el-radio-group v-model="mode" size="small">
        <el-radio-button value="test">模型测试集</el-radio-button>
        <el-radio-button value="valid">平台成交</el-radio-button>
        <el-radio-button value="synthetic">模拟成交</el-radio-button>
      </el-radio-group>
      <select v-if="Object.keys(stats).length" v-model="category" aria-label="筛选评估品类">
        <option value="">全部品类</option>
        <option v-for="id in Object.keys(stats)" :key="id" :value="id">{{names[id]??id}}</option>
      </select>
      <el-button v-if="offline&&model?.available" size="small" @click="download">导出{{category?'当前品类':'测试集'}}指标</el-button>
    </div>
    <template v-if="offline&&model?.available">
      <p>{{model.demo?'合成数据 · 演示模型':'已加载模型'}} · {{model.version}}</p>
      <details v-if="model.experiments"><summary>特征对比实验与最终模型</summary>
        <p v-for="(title,i) in ['规则基线','结构化特征','加入文本降维','加入图像评分','加入市场与时间','最终分位数模型']" :key="i">
          E{{i+1}} · {{title}}　{{model.experiments['E'+(i+1)].skipped||'MAPE '+pct(model.experiments['E'+(i+1)].mape)}}
        </p>
        <small>E2–E5 使用相同的点预测训练流程，缺失的特征组跳过。E6 使用服务模型的训练配置。E7 各品类结果见下方。MAPE 仅统计成交价不低于 5 元的样本。</small>
      </details>
      <p>测试集来源　<span v-for="(n,k) in model.sources" :key="k">{{({real:'真实',synthetic:'合成',survey:'调研'})[k]??k}} {{n}} 条　</span></p>
      <div class="metrics" v-if="summary">
        <span>测试样本<b>{{summary.count}} 笔</b></span>
        <span>模型 MAPE<b>{{pct(summary.mape)}}</b></span>
        <span>基线 MAPE<b>{{pct(summary.baseline_mape)}}</b></span>
        <span>平均绝对误差<b>{{money(summary.mae)}}</b></span>
        <span v-if="summary.width_ratio!=null">平均区间宽度 / 平均建议价<b>{{pct(summary.width_ratio)}}</b></span>
        <span>区间覆盖率<b>{{pct(summary.picp)}}</b></span>
      </div>
    </template>
    <p v-else-if="offline">暂无可用的模型评估数据，请确认定价服务已加载模型。</p>
    <p v-else>近 30 天最新 1,000 条有效及模拟反馈中，当前筛选共 {{samples.length}} 条，含不同报价方式。</p>
    <p v-if="!offline&&!deals.length">暂无可对比的{{mode==='valid'?'平台':'模拟'}}成交记录。仅统计含有效报价的已完成订单。</p>
    <template v-if="Object.keys(stats).length">
      <div class="columns">
        <section>
          <h3>各品类平均绝对百分比误差</h3>
          <div v-for="(g,id) in stats" :key="id" class="group" :class="{muted:category&&category!==id}">
            <div>{{names[id]??id}} · {{g.count}} 笔 <b>{{pct(g.mape)}}</b></div>
            <div class="track"><i :style="{width:g.mape/errorScale*100+'%'}"></i></div>
            <small>平均相差 {{money(g.mae)}}</small>
          </div>
        </section>
        <section v-if="offline">
          <h3>训练趋势</h3>
          <template v-if="model.curve?.loss?.length">
            <ValueCurve :values="model.curve.loss" :marker="model.curve.best-1" :offset="1" label="验证集损失" unit="轮"/>
            <p>橙点为最佳轮次（第 {{model.curve.best}} 轮）。损失为点预测模型在对数目标上的加权均方误差，越低越好。</p>
          </template>
          <p v-else>该版本未记录逐轮损失，重新训练后可查看。</p>
        </section>
      </div>
      <h3>预测价与{{offline&&model.demo||mode==='synthetic'?'模拟成交价':'成交价'}}对比</h3>
      <div class="actions">
        <small>{{offline?'等距抽取测试样本':'按成交时间倒序'}} · {{samples.length}} 条</small>
      </div>
      <div class="columns" v-if="samples.length">
        <section><h3>成交价与预测价散点图</h3>
          <svg viewBox="0 0 300 164" width="100%" role="img" aria-label="横轴成交价，纵轴预测价，虚线代表完全相符">
            <path d="M20 6V144H292" stroke="#87978e" fill="none"/>
            <path d="M20 144L292 6" stroke="#b27832" stroke-dasharray="4"/>
            <circle v-for="(s,i) in samples" :key="i" :cx="20+272*s.actual/maximum" :cy="144-138*s.predicted/maximum" r="2.8" fill="#087355" opacity=".65">
              <title>成交 {{money(s.actual)}} · 预测 {{money(s.predicted)}}</title></circle>
          </svg><small>横轴成交价，纵轴预测价，范围 0 – {{money(maximum)}}。越接近虚线，误差越小。</small>
        </section>
        <section><h3>残差分布 · 预测价减成交价</h3>
          <svg viewBox="0 0 300 164" width="100%" role="img" aria-label="左侧低估，右侧高估">
            <g v-for="(b,i) in histogram" :key="i">
              <rect :x="i*30+1" :y="128-b.height" width="28" :height="b.height" :fill="i<5?'#357da1':'#b67729'">
                <title>{{b.start}} 至 {{b.end}} 元 · {{b.count}} 笔</title></rect>
              <text :x="i*30+15" :y="122-b.height" font-size="10" text-anchor="middle">{{b.count}}</text>
            </g>
            <text y="148" font-size="10">{{histogram[0].start}}</text><text x="150" y="148" font-size="10">0</text>
            <text x="300" y="148" font-size="10" text-anchor="end">{{histogram[9].end}}</text>
          </svg><small>蓝色为低估，橙色为持平或高估。每组跨度 {{histogram[5].end}} 元。</small>
        </section>
      </div>
      <article v-for="(row,i) in visible" :key="i">
        <b>{{names[row.category]??row.category}} · #{{(page-1)*6+i+1}}</b> {{sources[row.source]??row.source}} {{row.version}}
        <small> · 误差 {{pct(Math.abs(row.predicted-row.actual)/row.actual)}}</small>
        <div v-for="field in ['predicted','actual']" :key="field" class="pair">
          {{field==='actual'?'成交':'预测'}}<i :style="{width:row[field]/maximum*100+'%'}"></i>{{money(row[field])}}
        </div>
      </article>
      <el-pagination v-if="samples.length" small layout="prev, pager, next" :pager-count="5" :total="samples.length" :page-size="6" v-model:current-page="page"/>
      <p v-else>暂无可展示的样本对。</p>
    </template>
    <h3>平台成交汇总</h3>
  </div>
</template>
<style scoped>
.metrics,.columns{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:14px;margin:16px 0}
.metrics{grid-template-columns:repeat(auto-fit,minmax(135px,1fr))}
.metrics span,section{background:#f3f8f5;border-radius:12px;padding:16px;min-width:0}
.metrics b{display:block;color:#13664b;font-size:22px;margin-top:6px}
h3{margin:18px 0 10px;font-size:16px}
section h3{margin-top:0}
.group,article{margin:12px 0;font-size:14px}
.group b{float:right}
.group.muted{opacity:.6}
i,.track{display:block;height:9px;border-radius:5px;background:#208261}
.track{background:#dce9e2;margin:5px 0}
.pair{display:grid;grid-template-columns:34px 1fr 102px;gap:8px;align-items:center;font-variant-numeric:tabular-nums;margin:4px 0}
.pair:last-child i{background:#cf8039}
select{font:inherit;padding:5px;border:1px solid #cadbd2;border-radius:6px}
</style>

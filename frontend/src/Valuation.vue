<script setup>
import {computed,ref,nextTick,watch} from 'vue';
import {RefreshRight,TrendCharts,PriceTag,Clock} from '@element-plus/icons-vue';
import ItemFields from './ItemFields.vue';
import QuoteResult from './QuoteResult.vue';
const props=defineProps({form:Object,categories:Array,quote:Object,loading:Boolean,verified:Boolean,comparison:Object});
const emit=defineEmits(['reset','estimate','publish','profile','history','unlink']);
const result=ref(null);
const money=new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'});
const difference=computed(()=>Math.round(100*(props.quote.p50-props.comparison.p50))/100);
const bars=computed(()=>{
  const max=Math.max(props.comparison.p50,props.quote.p50);
  return [['历史',props.comparison.p50],['本次',props.quote.p50]].map(([label,price])=>({label,price,width:100*price/max+'%'}));
});
const position=computed(()=>{
  const {p10,p50,p90}=props.quote;
  return p90>p10?(p50-p10)/(p90-p10)*100:50;
});
watch(()=>props.quote,async quote=>{
  if(quote&&matchMedia('(max-width:800px)').matches){
    await nextTick();
    result.value?.scrollIntoView({block:'start'});
  }
});
</script>
<template>
  <section class="trade-page">
    <div class="page-title">
      <div><h1>智能估价</h1><p>结合商品情况和同类行情，估算二手售价</p></div>
      <div class="actions">
        <el-button :icon="Clock" @click="emit('history')">估价记录</el-button>
        <el-button :icon="RefreshRight" @click="emit('reset')">重置</el-button>
      </div>
    </div>
    <div v-if="comparison" class="reference">
      <div>
        <strong>对比基准 · {{comparison.category}} {{money.format(comparison.p50)}}</strong>
        <p>{{comparison.date}} · 已带入商品参数，可调整后点击「获取估价」。</p>
        <p v-if="comparison.extra">仅带入当前表单中的六项参数，历史报价可能使用了其他商品信息。</p>
      </div>
      <el-button text @click="emit('unlink')">退出对比</el-button>
    </div>
    <div class="valuation" :class="{idle:!quote}">
      <el-form class="panel inputs" label-position="top" novalidate @submit.prevent="emit('estimate')">
        <h2><PriceTag/>商品信息</h2>
        <ItemFields :form="form" :categories="categories"/>
        <div class="advice"><strong>如何选择成色？</strong>
          <p>{{['','商品未使用，包装与配件完好。','仅短期试用，外观接近新品且功能正常。','少量划痕或磨损，不影响日常使用。','有明显划痕、褪色或磨损，仍可正常使用。','功能正常，但有破损、污渍等明显外观缺陷。'][form.conditionLvl]}}</p>
        </div>
        <el-button class="estimate-btn" type="primary" native-type="submit" :icon="TrendCharts" :loading="loading">获取估价</el-button>
      </el-form>
      <aside ref="result" class="panel output" aria-live="polite" :aria-busy="loading">
        <template v-if="quote">
          <div class="summary">
            <div class="amount"><div>建议售价</div><strong>{{money.format(quote.p50)}}</strong></div>
            <div class="bar-label">参考区间</div>
            <div class="scale"><i :style="{left:position+'%'}"></i></div>
            <div class="trade-line"><span>{{money.format(quote.p10)}}</span><span>{{money.format(quote.p90)}}</span></div>
            <div v-if="form.originalPrice>0" class="metrics">
              <div>保值率<b>{{(100*quote.p50/form.originalPrice).toFixed(1)}}%</b></div>
              <div>折旧金额<b>{{money.format(form.originalPrice-quote.p50)}}</b></div>
            </div>
          </div>
          <div class="explain">
            <section v-if="comparison" class="compare">
              <strong>与历史报价相比，{{difference===0?'价格相同':(difference>0?'高 ':'低 ')+money.format(Math.abs(difference))}}</strong>
              <div v-for="bar in bars" :key="bar.label" class="compare-row">
                <span>{{bar.label}}</span><div><i :style="{width:bar.width}"></i></div>
                <b>{{money.format(bar.price)}}</b>
              </div>
              <small>差额同时受商品参数、行情和估价来源影响。</small>
            </section>
            <el-button v-if="verified" type="primary" :disabled="quote.p50>99999" @click="emit('publish')">按建议价发布</el-button>
            <el-button v-else @click="emit('profile')">完成校园认证后发布</el-button>
            <h2>估价依据</h2>
            <QuoteResult :quote="quote" details-only/>
          </div>
        </template>
        <div v-else class="waiting">
          <svg viewBox="0 0 240 162" fill="none" aria-hidden="true">
            <ellipse cx="120" cy="144" rx="86" ry="8" fill="#d6e9dc"/>
            <circle cx="120" cy="80" r="73" fill="#deefe3"/>
            <g stroke="#307457" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
              <path d="M57 115h116l14 12-14 14H57c-16 0-16-26 0-26Z" fill="#fff"/>
              <path d="M164 91H75c-14 0-14 24 0 24h98" fill="#a6d4b9"/>
              <path d="M58 128h92M46 71l50-45 37-1 6 37-49 50Z" fill="#f8d998"/>
              <circle cx="119" cy="43" r="5" fill="white"/>
              <path d="M119 43c10-33 50-32 43-10-4 10-16 15-23 14"/>
              <path d="m71 69 15 1 2-15M86 70l14 15M80 80l14-14m-9 20 14-14" stroke-width="4"/>
              <circle cx="163" cy="81" r="32" fill="#fbfffa"/>
              <path d="m144 90 13-12 10 6 13-15m-9 0h9v9m6 26 22 24" stroke-width="4"/>
              <path d="M45 35h13m-6-7v14m147 5h10m-5-5v10"/>
            </g>
          </svg>
          <h2>{{loading?'正在计算建议售价…':'等待估价'}}</h2>
          <p>填写商品信息，点击「获取估价」<br>查看建议售价、参考区间和折旧金额。</p>
        </div>
      </aside>
    </div>
  </section>
</template>
<style scoped>
.page-title{flex-wrap:wrap}
.reference,.compare{background:#e6f2e8;border-radius:12px;margin-bottom:16px;padding:14px 18px;font-size:14px}
.reference{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.reference p{margin:5px 0 0;font-size:13px;line-height:1.5}
.compare{background:#f3f7f3;padding:14px}
.compare-row{display:grid;grid-template-columns:auto 1fr 105px;align-items:center;gap:8px;margin:12px 0;font-size:13px}
.compare-row b{text-align:right;font-variant-numeric:tabular-nums}
.compare-row div,.compare-row i{display:block;height:9px;border-radius:6px;background:#e0e9e1}
.compare-row i{background:#93b3a1}
.compare-row:last-of-type i{background:#28734f}
.compare small{color:#51685c}
.valuation{display:grid;grid-template-columns:1.15fr 1fr;gap:20px;align-items:start}
.panel{min-width:0;margin:0;box-shadow:0 4px 16px #23472a04}
h2{margin:0;font-size:18px}
.inputs h2{display:flex;align-items:center;gap:9px;margin-bottom:22px}
h2 svg{width:21px;color:#28734f}
.inputs :deep(.fields){display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:18px}
.inputs :deep(.fields .el-form-item){margin:0;min-width:0}
.inputs :deep(.el-input__wrapper),.inputs :deep(.el-select__wrapper){min-height:38px}
.inputs :deep(.el-input-number){height:38px}
.inputs :deep(.el-input-number__increase),.inputs :deep(.el-input-number__decrease){line-height:36px}
.advice{margin:20px 0;padding:13px 15px;border-radius:11px;background:#f3f7f1;font-size:13px;line-height:1.65}
.advice p{margin:2px 0 0}
.estimate-btn,.explain>.el-button{width:100%;height:42px}
.output{padding:0;overflow:hidden;scroll-margin-top:15px}
.waiting{min-height:490px;display:flex;align-items:center;justify-content:center;flex-direction:column;text-align:center;background:linear-gradient(150deg,#eff8f0,#fff)}
.waiting svg{width:210px;margin-bottom:22px}
.waiting p{font-size:14px;line-height:1.85;margin:10px 0}
.summary{padding:24px 28px;background:radial-gradient(circle at top right,#377e61,transparent 66%),#164f3e;color:#e7f6ea;font-size:14px}
.amount strong{font-size:clamp(28px,4vw,38px);display:block;margin-top:4px;overflow-wrap:anywhere;color:#ffdda0}
.bar-label{margin:18px 0 12px;font-size:13px}
.scale{height:6px;border-radius:10px;background:#abd6b5;position:relative;margin-bottom:10px}
.scale i{position:absolute;top:50%;transform:translate(-50%,-50%);width:16px;height:16px;border-radius:50%;background:#ffda8f;border:3px solid white}
.metrics{border-top:1px solid #ffffff40;margin-top:18px;padding-top:14px;display:flex;gap:18%;font-size:13px}
.metrics b{display:block;color:white;font-size:19px;margin-top:4px}
.explain{padding:18px 24px}
.explain h2{margin:20px 0 8px;font-size:16px}
.explain :deep(.estimate){font-size:14px;padding:0;margin:0;background:none;line-height:1.65;overflow-wrap:anywhere}
.explain :deep(ul){padding-left:18px}
@media(min-width:801px){.idle .output{align-self:stretch;display:grid}}
@media(max-width:800px){
  .valuation{grid-template-columns:minmax(0,1fr);gap:14px}
  .waiting{min-height:205px}.waiting svg{display:none}
  .inputs :deep(.fields){gap:14px 9px}
  .inputs :deep(.el-input-number__increase),.inputs :deep(.el-input-number__decrease){width:22px}
  .inputs :deep(.el-input-number .el-input__wrapper){padding:0 24px}
  .summary,.explain{padding:18px}
}
</style>

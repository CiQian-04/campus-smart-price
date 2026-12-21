<script setup>
import {computed,ref} from 'vue';
import ValueCurve from './ValueCurve.vue';
const props=defineProps({quote:Object});
const open=ref(false);
const report=computed(()=>props.quote.report);
const money=v=>'¥'+Number(v).toFixed(2);
const method={model:'LightGBM 点预测与中位数预测取平均，再按使用月数折算并校正价格区间。',similar:'将相似商品换算到当前成色和使用月数，再按相似度取加权中位数。',baseline:'采用折旧规则基线，按原价限制报价上限。'};
const curve=computed(()=>{
  const r=report.value;
  return Array.from({length:Math.max(36,r.months+12)+1},(_,m)=>
    Math.max(.01,r.anchor*r.conditionFactor*r.seasonFactor*Math.exp(-r.annualDecay*(m-r.referenceMonths)/12)));
});
</script>
<template>
  <el-button type="primary" plain @click="open=true">查看智能估价报告</el-button>
  <el-dialog v-model="open" append-to-body title="智能估价报告" width="min(610px,94vw)" destroy-on-close>
    <section class="report">
      <strong>{{money(quote.p50)}}</strong>　参考区间 {{money(quote.p10)}} – {{money(quote.p90)}}
      <p v-if="quote.demoModel||quote.demoMarket">演示环境 · 含模拟数据</p>
      <h3>价格形成过程</h3>
      <p>{{report.hasOriginal?'商品原价':'品类成交中位数'}} {{money(report.anchor)}} × 成色系数 {{report.conditionFactor}} × 学期系数 {{report.seasonFactor.toFixed(2)}} × 时长系数 {{Math.exp(-report.annualDecay*(report.months-report.referenceMonths)/12).toFixed(3)}}</p>
      <p>规则基线 {{money(report.baseline)}} · 最终建议价较基线{{quote.p50>=report.baseline?'高':'低'}} {{money(Math.abs(quote.p50-report.baseline))}}</p>
      <p>{{method[quote.source]}} {{quote.originalPriceCapApplied?'已触发价格上限。':''}}</p>
      <h3>折旧曲线</h3>
      <p>固定成色和学期，橙点标出当前使用时长。拖动滑块查看其他月份的规则基线。</p>
      <ValueCurve :values="curve" :marker="report.months" label="折旧参考价" unit="个月" money/>
      <h3>相似商品对比</h3>
      <p v-if="!quote.similarItems?.length">当前品类暂无可比商品。</p>
      <div v-for="row in quote.similarItems" :key="row.itemId">
        <b>{{row.title}}</b>
        <p>{{row.status===3?'成交价':row.status===1?'在售价':'参考价'}} {{money(row.price)}} · {{['','全新','几乎全新','轻微使用痕迹','明显使用痕迹','有缺陷'][row.conditionLevel]}} · {{row.usedMonths??'未知'}} 个月</p>
        <p>较建议价{{row.price>=quote.p50?'高':'低'}} {{money(Math.abs(row.price-quote.p50))}}</p>
      </div>
    </section>
  </el-dialog>
</template>
<style scoped>
.report{overflow-wrap:anywhere;line-height:1.65}
strong{font-size:26px;color:#126646}
h3{margin:20px 0 6px;color:#193d31}
.report>div{border-top:1px solid #ddeae3;padding:10px 0}
</style>

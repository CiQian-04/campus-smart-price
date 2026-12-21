<script setup>
import PriceReport from './PriceReport.vue';
defineProps({quote:Object,detailsOnly:Boolean});
const sources={model:'LightGBM',similar:'相似商品',baseline:'规则基线'};
const percent=value=>new Intl.NumberFormat('zh-CN',{style:'percent',maximumFractionDigits:1}).format(value);
</script>
<template>
  <div v-if="quote" class="estimate">
    <PriceReport v-if="quote.report" :quote="quote"/>
    <div v-if="!detailsOnly"><strong>建议价 ¥{{quote.p50}}</strong> · 参考区间 ¥{{quote.p10}}–{{quote.p90}}</div>
    <p>{{sources[quote.source] ?? quote.source}} <span v-if="quote.fallbackReason"> · {{quote.fallbackReason}}</span></p>
    <p v-if="quote.categoryDeals30d!=null">同品类近 30 天成交 {{quote.categoryDeals30d}} 笔{{quote.demoMarket?'（演示行情）':''}} · 区间宽度 ¥{{(quote.p90-quote.p10).toFixed(2)}}</p>
    <p v-if="quote.categoryDeals30d===0">暂无近期成交可对照，建议结合商品实际情况调整标价。</p>
    <p v-if="quote.demoModel">演示模型使用合成数据，估价仅供演示。</p>
    <p v-if="quote.originalPriceCapApplied">{{quote.source==='model' ? '已按原价和使用时长限制估价上限。' : '已按填写的原价限制估价上限。'}}</p>
    <ul v-if="quote.factors?.length"><li v-for="factor in quote.factors" :key="factor.name">{{factor.name}} {{factor.impact}}</li></ul>
    <template v-if="quote.pricingContext">
      <p>
        已使用 {{quote.pricingContext.usedMonths}} 个月，
        <span v-if="quote.pricingContext.usageReferenceMonths">以同品类成交商品的 {{quote.pricingContext.usageReferenceMonths}} 个月为参考</span>
        <span v-else>以未使用为参考</span>，时长{{quote.pricingContext.usageAdjustment > 0 ? '上调' : '折旧'}}
        {{percent(Math.abs(quote.pricingContext.usageAdjustment))}}
      </p>
      <p v-if="quote.pricingContext.categoryP25!=null && quote.pricingContext.categoryP75!=null">
        同品类近期成交价的中间一半为 ¥{{quote.pricingContext.categoryP25}}–{{quote.pricingContext.categoryP75}}
      </p>
    </template>
    <p v-if="quote.source==='similar'">建议价已按成色和使用时长折算。下方为相似商品的原始价格。</p>
    <details v-if="quote.similarItems?.length" :open="quote.source==='similar'">
      <summary>相似商品参考（{{quote.similarItems.length}}）</summary>
      <div v-for="item in quote.similarItems" :key="item.itemId"><span>{{item.title}}</span><b>¥{{item.price}}</b></div>
    </details>
  </div>
</template>
<style scoped>
summary{cursor:pointer;color:#206544;font-weight:600;margin:12px 0 6px}
details div{display:flex;justify-content:space-between;gap:12px;padding:7px 0;border-top:1px solid #dce8dd;overflow-wrap:anywhere}
details b{flex:none}
</style>

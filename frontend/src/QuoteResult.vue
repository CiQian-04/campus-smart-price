<script setup>
defineProps({quote:Object});
const sources={model:'LightGBM',similar:'相似商品',baseline:'规则基线'};
const percent=value=>new Intl.NumberFormat('zh-CN',{style:'percent',maximumFractionDigits:1}).format(value);
</script>
<template>
  <div v-if="quote" class="estimate">
    <strong>建议价 ¥{{quote.p50}}</strong> · 参考区间 ¥{{quote.p10}}–{{quote.p90}}
    <p>{{sources[quote.source] ?? quote.source}} <span v-if="quote.fallbackReason"> · {{quote.fallbackReason}}</span></p>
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
    <div v-for="item in quote.similarItems" :key="item.itemId">{{item.title}} · ¥{{item.price}}</div>
  </div>
</template>

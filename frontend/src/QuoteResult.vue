<script setup>
defineProps({quote:Object});
const sources={model:'LightGBM',similar:'相似商品',baseline:'规则基线'};
</script>
<template>
  <div v-if="quote" class="estimate">
    <strong>建议价 ¥{{quote.p50}}</strong> · 参考区间 ¥{{quote.p10}}–{{quote.p90}}
    <p>{{sources[quote.source] ?? quote.source}} <span v-if="quote.fallback_reason"> · {{quote.fallback_reason}}</span></p>
    <ul v-if="quote.factors?.length"><li v-for="factor in quote.factors" :key="factor.name">{{factor.name}} {{factor.impact}}</li></ul>
    <div v-for="item in quote.similarItems" :key="item.itemId">{{item.title}} · ¥{{item.price}}</div>
  </div>
</template>

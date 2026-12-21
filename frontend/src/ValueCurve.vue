<script setup>
import {computed,ref,watch} from 'vue';
const props=defineProps({values:Array,marker:Number,label:String,unit:String,offset:{type:Number,default:0},money:Boolean});
const selected=ref(0);
watch(()=>[props.values,props.marker],()=>{selected.value=props.marker},{immediate:true});
const max=computed(()=>Math.max(...props.values,0.000001));
const x=i=>12+336*i/Math.max(1,props.values.length-1);
const y=v=>108-96*v/max.value;
const points=computed(()=>props.values.map((v,i)=>x(i)+','+y(v)).join(' '));
const format=v=>props.money?'¥'+v.toFixed(2):v.toPrecision(4);
</script>
<template>
  <figure v-if="values.length">
    <figcaption>{{label}} · {{selected+offset}} {{unit}} <b>{{format(values[selected])}}</b></figcaption>
    <svg viewBox="0 0 360 120" role="img" :aria-label="label">
      <path d="M12 12H348 M12 60H348 M12 108H348" stroke="#dce6e1" fill="none"/>
      <polygon :points="'12,108 '+points+' 348,108'" fill="#e0f2e9" opacity=".78"/>
      <polyline :points="points" stroke="#147452" stroke-width="2.5" fill="none"/>
      <circle :cx="x(marker)" :cy="y(values[marker])" r="5" fill="#bd6024"/>
      <circle :cx="x(selected)" :cy="y(values[selected])" r="3" fill="#123c30"/>
    </svg>
    <input type="range" v-model.number="selected" min="0" :max="values.length-1" :aria-label="label+'，选择'+unit">
    <div><span>{{offset}} {{unit}}</span><span>{{values.length-1+offset}} {{unit}}</span></div>
  </figure>
</template>
<style scoped>
figure{margin:12px 0;color:#526b61;font-size:13px}
svg,input{display:block;width:100%;accent-color:#147452}
div,figcaption{display:flex;justify-content:space-between;gap:6px}
b{color:#116242;font-variant-numeric:tabular-nums}
</style>

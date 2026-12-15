<script setup>
import {computed,ref,watch} from 'vue';
const props=defineProps({rows:Array,metric:Object});
const emit=defineEmits(['details']);
const focus=ref(null);
watch(()=>[props.rows,props.metric],()=>{focus.value=null;});
const short=date=>date.slice(5).replace('-','/');
const scale=computed(()=>{
  const key=props.metric.key;
  const max=Math.max(...props.rows.flatMap(row=>[row.values[key],row.previous[key]]));
  if(!max) return 4;
  const unit=10**Math.floor(Math.log10(max/4));
  const step=[1,2,2.5,5,10].find(n=>n*unit>=max/4)*unit;
  return (key==='amount'?step:Math.ceil(step))*4;
});
const axis=new Intl.NumberFormat('zh-CN',{notation:'compact',maximumFractionDigits:3});
const points=computed(()=>props.rows.map((row,i)=>({
  x:i*100/(props.rows.length-1),
  y:100-row.values[props.metric.key]*100/scale.value,
  last:100-row.previous[props.metric.key]*100/scale.value,
  label:short(row.date),lastLabel:short(row.previousDate),
  value:props.metric.format(row.values[props.metric.key]),
  comparison:props.metric.format(row.previous[props.metric.key])
})));
const line=field=>points.value.map(p=>p.x+','+p[field]).join(' ');
const chosen=computed(()=>points.value[focus.value]);
function locate(e) {
  const rect=e.currentTarget.getBoundingClientRect();
  focus.value=Math.round(Math.min(1,Math.max(0,(e.clientX-rect.left)/rect.width))*(points.value.length-1));
}
function move(delta) {
  focus.value=Math.max(0,Math.min(points.value.length-1,(focus.value??0)+delta));
}
</script>

<template>
  <section class="trend" :aria-label="metric.label+'趋势'">
    <div class="trend-head">
      <h2>{{metric.label}}趋势 <small>（{{metric.unit}}）</small></h2>
      <button @click="emit('details')">每日明细 ↗</button>
    </div>
    <div class="legend"><span>本期</span><span>上期</span></div>
    <div class="plot" tabindex="0" role="group" aria-label="左右方向键查看每天的数据"
      @pointermove="locate" @pointerdown="locate" @pointerleave="e=>{if(e.pointerType==='mouse')focus=null}"
      @keydown.left.prevent="move(-1)" @keydown.right.prevent="move(1)" @keydown.esc="focus=null" @blur="focus=null">
      <div v-for="n in [0,1,2,3,4]" :key="n" class="gridline" :style="{bottom:n*25+'%'}">
        <span>{{axis.format(n*scale/4)}}</span>
      </div>
      <svg viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
        <defs><linearGradient id="trend-fill" x1="0" x2="0" y1="0" y2="1">
          <stop offset="0%" stop-color="currentColor" stop-opacity=".23"/>
          <stop offset="100%" stop-color="currentColor" stop-opacity=".02"/>
        </linearGradient></defs>
        <polygon :points="'0,100 '+line('y')+' 100,100'" fill="url(#trend-fill)"/>
        <polyline :points="line('last')" stroke="#9bafbf" stroke-width="2" stroke-dasharray="5 5"/>
        <polyline :points="line('y')" stroke="currentColor" stroke-width="2.6"/>
      </svg>
      <template v-for="(p,i) in points" :key="i">
        <i v-if="points.length<=7||focus===i||p.y<100" :style="{left:p.x+'%',top:p.y+'%'}"/>
        <small v-if="points.length===7||i===points.length-1||(i%Math.ceil(points.length/6)===0&&i<points.length-2)"
          :style="{left:p.x+'%'}">{{p.label}}</small>
      </template>
      <div v-if="chosen" class="guide" :style="{left:chosen.x+'%'}"></div>
      <div v-if="chosen" role="status" class="hint" :style="{left:'clamp(78px,'+chosen.x+'%,100% - 78px)'}">
        <div>{{chosen.label}} <b>{{chosen.value}}</b></div>
        <div>{{chosen.lastLabel}} <b>{{chosen.comparison}}</b></div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.trend{display:flex;flex-direction:column;min-width:0}
.trend-head,.legend,.hint div{display:flex;align-items:center;justify-content:space-between}
h2{font-size:17px;margin:0}h2 small{font-weight:400;font-size:12px;color:#697e75}
button{border:none;background:none;color:#167451;font-size:13px;padding:4px 0}
.legend{justify-content:flex-start;gap:20px;font-size:12px;color:#5e716c;margin:12px 0 20px}
.legend span:before{content:'';display:inline-block;width:17px;border-top:3px solid var(--accent);margin-right:7px;vertical-align:middle}
.legend span+span:before{border-top:2px dashed #9bafbf}
.plot{flex:1;position:relative;color:var(--accent);margin:0 17px 26px 46px;min-height:156px;cursor:crosshair;touch-action:pan-y}
.gridline,.plot svg{position:absolute;width:100%;left:0}
.gridline{border-bottom:1px dashed #e1eae6}
.gridline span,.plot>small{position:absolute;white-space:nowrap;color:#697e75;font-size:11px}
.gridline span{right:calc(100% + 10px);transform:translateY(-50%)}
.plot>small{top:calc(100% + 10px);transform:translateX(-50%)}
.plot svg{height:100%;overflow:visible}
polyline{vector-effect:non-scaling-stroke;fill:none;stroke-linejoin:round}
.plot i{position:absolute;width:8px;height:8px;border:2px solid currentColor;border-radius:50%;background:#fff;transform:translate(-50%,-50%)}
.guide{position:absolute;inset-block:0;border-left:1px dashed currentColor;opacity:.6}
.hint{position:absolute;top:4px;transform:translateX(-50%);background:#17362df2;border-radius:9px;padding:10px 12px;width:156px;font-size:12px;color:white;pointer-events:none}
.hint div+div{margin-top:6px;color:#c4d8d0}
@media(max-width:520px){.plot>small:nth-of-type(even):not(:last-of-type){display:none}}
</style>

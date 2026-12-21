<script setup>
import {computed,ref,watch} from 'vue';
import {Wallet,ShoppingBag,User,DataAnalysis,ArrowRight,Refresh,Postcard,
  DocumentChecked,ChatDotSquare,Warning} from '@element-plus/icons-vue';
import api,{data,message} from './api';
import DashboardTrend from './DashboardTrend.vue';

const days=defineModel('days',{type:Number,default:7});
const emit=defineEmits(['open']);
const report=ref(null),error=ref(''),loading=ref(false),details=ref(false);
const count=value=>value.toLocaleString('zh-CN');
const cash=value=>'¥'+value.toLocaleString('zh-CN',{minimumFractionDigits:2,maximumFractionDigits:2});
const time=new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',month:'2-digit',day:'2-digit',
  hour:'2-digit',minute:'2-digit',second:'2-digit',hourCycle:'h23'});
const metrics=[
  {key:'amount',label:'成交金额',unit:'元',icon:Wallet,color:'#137657',format:cash},
  {key:'deals',label:'成交订单',unit:'笔',icon:ShoppingBag,color:'#3669b8',format:count},
  {key:'registrations',label:'新增用户',unit:'人',icon:User,color:'#966010',format:count},
  {key:'quotes',label:'估价次数',unit:'次',icon:DataAnalysis,color:'#7056b5',format:count}
];
const selected=ref(0);
const tasks=[
  ['pendingAuth','校园认证','verifications',Postcard,'#4877bf'],
  ['pendingItems','商品审核','items/pending',DocumentChecked,'#167858'],
  ['pendingReports','举报处理','reports',ChatDotSquare,'#b66a1c'],
  ['anomalies','订单状态异常','order-conflicts',Warning,'#bd4e4b']
];
const states=[[10,'待确认','#e5a449'],[20,'待面交','#4279bf'],[30,'已完成','#218566'],
  [40,'已取消','#a3afbc'],[50,'已关闭','#596778']];
const orders=computed(()=>states.map(([code,label,color])=>({
  label,color,total:report.value.orderStates.find(row=>row.status===code)?.total??0
})));
const allOrders=computed(()=>orders.value.reduce((sum,row)=>sum+row.total,0));
const sources=computed(()=>{
  const groups=[
    {label:'模型估价',key:'model',color:'#197c60',total:0},
    {label:'相似商品',key:'similar',color:'#5595cd',total:0},
    {label:'规则基线',key:'baseline',color:'#efb860',total:0},
    {label:'其他来源',color:'#9aa9b7',total:0}
  ];
  for(const row of report.value.sources) (groups.find(g=>g.key===row.source)??groups[3]).total+=row.total;
  return groups.filter(g=>g.key||g.total);
});
const ring=computed(()=>{
  const total=report.value.current.quotes;
  if(!total) return '#e9efed';
  let start=0;
  const stops=sources.value.map(row=>{
    const end=start+row.total/total*100;
    const stop=row.color+' '+start+'% '+end+'%';
    start=end;
    return stop;
  });
  return 'conic-gradient('+stops.join(',')+')';
});
function difference(metric) {
  const delta=report.value.current[metric.key]-report.value.previous[metric.key];
  return Math.abs(delta)<0.005?'持平':(delta>0?'+':'−')+metric.format(Math.abs(delta));
}
async function load(signal) {
  loading.value=true;
  error.value='';
  try {
    const result=await data(api.get('/admin/dashboard',{params:{days:days.value},signal}));
    if(!signal?.aborted) report.value=result;
  } catch(e) {
    if(!signal?.aborted) error.value=message(e);
  } finally {if(!signal?.aborted) loading.value=false;}
}
const alerts=ref([]);
async function loadAlerts(signal){
  try{
    const result=await data(api.get('/admin/evaluation',{signal}));
    if(!signal.aborted) alerts.value=result.warnings??[];
  }catch{if(!signal.aborted) alerts.value=null;}
}
const refresh=ref(0);
watch([days,refresh],(_,__,cleanup)=>{
  const controller=new AbortController();
  cleanup(()=>controller.abort());
  void load(controller.signal);
  void loadAlerts(controller.signal);
},{immediate:true});
</script>

<template>
  <div class="dashboard">
    <div class="board-head">
      <div>
        <h1>数据看板</h1>
        <small v-if="report&&!error">北京时间 {{time.format(report.updatedAt*1000)}} 更新</small>
        <small v-if="report?.simulatedDeals&&!loading&&!error" class="simulation">本期含 {{report.simulatedDeals}} 笔模拟成交，已从估价效果统计中排除</small>
      </div>
      <div class="controls">
        <div class="ranges" role="group" aria-label="统计周期">
          <button v-for="n in [7,14,30]" :key="n" :aria-pressed="days===n" @click="days=n">近 {{n}} 天</button>
        </div>
        <el-button :icon="Refresh" :loading="loading" @click="refresh++">刷新</el-button>
      </div>
    </div>
    <p v-if="alerts===null">估价预警暂不可用</p>
    <div v-else-if="alerts.length" role="alert" class="box" style="color:#ad3030">
      真实成交触发 {{alerts.length}} 项估价预警
      <el-button text @click="emit('open','pricing-quality')">查看覆盖率和偏差</el-button>
    </div>
    <div v-if="error" role="alert" class="box">{{error}} <el-button @click="refresh++">重试</el-button></div>
    <div v-else-if="loading||!report" role="status" class="box">正在加载看板…</div>
    <template v-else>
      <div class="metrics" role="group" aria-label="选择趋势指标">
        <button v-for="(m,i) in metrics" :key="m.key" class="box metric" :aria-pressed="selected===i"
          :style="{'--accent':m.color}" @click="selected=i">
          <span>{{m.label}}<component :is="m.icon" aria-hidden="true"/></span>
          <strong>{{m.format(report.current[m.key])}}</strong>
          <small>较前 {{days}} 天 <b>{{difference(m)}}</b></small>
        </button>
      </div>

      <div class="split">
        <DashboardTrend class="box" :style="{'--accent':metrics[selected].color}" :rows="report.trend"
          :metric="metrics[selected]" @details="details=true"/>
        <section class="box">
          <div class="head"><h2>待办事项</h2><small>当前</small></div>
          <button v-for="[key,label,path,icon,color] in tasks" :key="key" class="task" @click="emit('open',path)">
            <component :is="icon" :style="{'--accent':color}" aria-hidden="true"/>
            {{label}}<b :class="{attention:report[key]}">{{report[key]}}</b><ArrowRight aria-hidden="true"/>
          </button>
        </section>
      </div>

      <div class="pair">
        <section class="box">
          <div class="head"><h2>品类成交排行</h2><small>近 {{days}} 天 · 按金额</small></div>
          <p v-if="!report.categories.length" class="empty">所选时间内暂无成交</p>
          <div v-else class="ranking">
            <div v-for="(row,i) in report.categories" :key="i" class="category">
              <span>{{row.name}}</span>
              <div class="track"><div :style="{width:(report.categories[0].amount?row.amount/report.categories[0].amount*100:0)+'%'}"></div></div>
              <small>{{row.deals}} 笔</small><b>{{cash(row.amount)}}</b>
            </div>
          </div>
        </section>
        <section class="box">
          <div class="head"><h2>估价来源</h2><button class="link" @click="emit('open','pricing-quality')">查看估价效果 ↗</button></div>
          <div class="distribution">
            <div class="ring" :style="{background:ring}"><div><b>{{count(report.current.quotes)}}</b><small>近 {{days}} 天</small></div></div>
            <div class="legend">
              <div v-for="row in sources" :key="row.label">
                <i :style="{background:row.color}"></i>{{row.label}}<b>{{row.total}}</b>
                <small>{{report.current.quotes?(100*row.total/report.current.quotes).toFixed(1)+'%':'—'}}</small>
              </div>
            </div>
          </div>
        </section>
      </div>

      <section class="box">
        <div class="head"><h2>平台概况</h2><small>截至当前 · 不受周期筛选影响</small></div>
        <div class="snapshot">
          <div v-for="[key,label] in [['users','注册用户'],['verified','已认证用户'],['onSale','当前在售'],['dealsToday','今日成交']]" :key="key">
            <small>{{label}}</small><b>{{count(report[key])}}</b>
          </div>
        </div>
        <div class="head"><strong>累计订单 {{count(allOrders)}} 笔</strong>
          <button class="link" @click="emit('open','order-conflicts')">查看订单冲突 ↗</button>
        </div>
        <div class="order-strip" aria-hidden="true">
          <i v-for="row in orders" :key="row.label" :style="{width:(allOrders?100*row.total/allOrders:0)+'%',background:row.color}"></i>
        </div>
        <div class="state-list">
          <span v-for="row in orders" :key="row.label"><i :style="{background:row.color}"></i>{{row.label}} <b>{{row.total}}</b></span>
        </div>
      </section>
      <el-dialog v-model="details" title="每日明细" width="min(680px,94vw)">
        <div class="daily">
          <table>
            <thead><tr><th>日期</th><th v-for="m in metrics" :key="m.key">{{m.label}}</th></tr></thead>
            <tbody><tr v-for="row in report.trend" :key="row.date"><td>{{row.date}}</td>
              <td v-for="m in metrics" :key="m.key">{{m.format(row.values[m.key])}}</td>
            </tr></tbody>
          </table>
        </div>
        <p>按北京时间自然日统计，包含今天。成交金额仅计算已完成订单，估价次数包含商品发布和编辑时保存的报价。</p>
      </el-dialog>
    </template>
  </div>
</template>

<style scoped>
.dashboard{display:grid;grid-template-columns:minmax(0,1fr);gap:16px;font-size:14px;color:#1b372f;font-variant-numeric:tabular-nums}
h1,h2{margin:0}h1{font-size:26px;margin-bottom:4px}h2{font-size:17px}
small{color:#697e75;font-size:12px}
.simulation{display:block;color:#94621a;margin-top:3px}
.board-head,.head,.controls,.metric span,.task,.distribution,.legend>div,.state-list,.state-list span{display:flex;align-items:center}
.board-head,.head,.metric span{justify-content:space-between;gap:8px}
.board-head{flex-wrap:wrap;margin:0 0 2px}
.controls{gap:10px}.ranges{display:flex;gap:2px;padding:3px;background:#e4ece7;border-radius:9px}
.ranges button,.link,.task{background:none;border:0;color:#50675d}
.ranges button{border-radius:6px;padding:7px 13px;font-size:13px}
.ranges button[aria-pressed=true]{font-weight:600;background:white;color:#116242;box-shadow:0 1px 4px #193c2c1c}
.controls .el-button{border-radius:8px;height:36px}
.box{background:#fff;border:1px solid #dfe9e3;box-shadow:0 3px 8px #143b2905;border-radius:15px;padding:20px;min-width:0}
.metrics,.split,.pair,.snapshot{display:grid;gap:16px;grid-template-columns:repeat(4,minmax(0,1fr))}
.split{grid-template-columns:minmax(0,1.95fr) minmax(255px,1fr)}
.pair{grid-template-columns:repeat(2,minmax(0,1fr))}
.metric{color:#243d33;text-align:left;padding:16px 18px;transition:box-shadow .18s,background .18s;overflow-wrap:anywhere}
.metric[aria-pressed=true]{color:white;background:var(--accent);border-color:var(--accent);box-shadow:0 5px 12px #1946341a}
.metric[aria-pressed=true] small{color:#ffffffdf}
.metric:hover{border-color:var(--accent)}
.metric strong{display:block;font-size:clamp(23px,2.2vw,31px);letter-spacing:-.025em;margin:5px 0}
.metric b{margin-left:4px}
.metric svg,.task svg:first-child{width:32px;height:32px;color:var(--accent);background:color-mix(in srgb,var(--accent) 10%,white);border-radius:10px;padding:7px}
.metric[aria-pressed=true] svg{color:white;background:#ffffff21}
.task{width:100%;padding:12px 0;gap:12px;min-height:56px;text-align:left;color:#365048}
.task+.task{border-top:1px solid #eef1ef}.task:nth-child(2){margin-top:9px}
.task:hover,.link:hover{color:#17654b;text-decoration:underline}
.task b{margin-left:auto;color:#72857d;font-size:16px}
.task .attention{color:#9a4b12;background:#fff1d9;border-radius:7px;padding:2px 9px}
.task svg:last-child{width:14px;color:#81968c}
.link{color:#167451;padding:3px 0;font-size:13px}
.ranking{margin-top:14px;max-height:210px;overflow:auto}
.category{display:grid;grid-template-columns:minmax(60px,1fr) minmax(45px,2fr) auto minmax(76px,auto);align-items:center;gap:12px;padding:11px 0}
.category span{overflow-wrap:anywhere}.category b{text-align:right}
.track,.order-strip{background:#eef3f1;height:9px;border-radius:9px;overflow:hidden}
.track div{background:#319371;height:100%;border-radius:9px}
.empty{padding:35px 0;text-align:center}
.distribution{justify-content:space-around;gap:22px;margin:18px 0 2px}
.ring,.ring>div{display:grid;place-content:center;border-radius:50%;text-align:center}
.ring{width:128px;height:128px;flex-shrink:0}.ring>div{width:96px;height:96px;background:white}
.ring b,.snapshot b{font-size:24px}
.legend{flex:1}.legend>div{gap:8px;padding:9px 0;white-space:nowrap}
.legend i,.state-list i{width:9px;height:9px;border-radius:3px}
.legend b{margin-left:auto}.legend small{width:46px;text-align:right}
.snapshot{margin:20px 0;padding-bottom:20px;border-bottom:1px solid #eef1ef}
.snapshot>div{display:grid;gap:6px;text-align:center}
.snapshot>div+div{border-left:1px solid #e9efed}
.order-strip{display:flex;margin:14px 0}.state-list{gap:12px 24px;flex-wrap:wrap}
.state-list span{gap:7px;font-size:13px;color:#476156}
.daily{overflow:auto;max-height:55vh}
table{border-collapse:collapse;width:100%;white-space:nowrap}
td,th{text-align:right;padding:11px;border-bottom:1px solid #e6eeea}
th{position:sticky;top:0;background:#f1f6f3}
td:first-child,th:first-child{text-align:left}
@media(max-width:1120px){.metrics,.pair,.split{gap:12px}.box{padding:15px}.distribution{gap:12px}.ring{width:108px;height:108px}.ring>div{width:82px;height:82px}}
@media(max-width:780px){.split,.pair{grid-template-columns:minmax(0,1fr)}.metrics{grid-template-columns:repeat(2,minmax(0,1fr))}.board-head{gap:12px}.task{min-height:48px;padding:8px 0}.dashboard{gap:12px}}
@media(max-width:520px){
  .box{padding:13px}.ranges button{padding:7px 9px}.controls{width:100%;justify-content:space-between;gap:4px}
  .metric span{font-size:13px}.metric svg{width:25px;height:25px;padding:5px}.metric strong{font-size:21px}
  .metric small{font-size:11px}.metric b{margin-left:0}
  .snapshot{gap:3px}.snapshot b{font-size:20px}.snapshot small{font-size:11px}
  .distribution{gap:10px}.legend>div{font-size:13px;gap:5px}.category{gap:8px;font-size:13px}
}
@media(max-width:360px){.distribution{flex-wrap:wrap}.legend{flex-basis:100%}.metric svg{display:none}.controls .el-button{padding:0 8px}}
</style>

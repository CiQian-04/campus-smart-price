<script setup>
import {ref,reactive,onMounted} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import {Star,ChatDotRound,Clock,TrendCharts,Lock,ArrowRight} from '@element-plus/icons-vue';
import api,{data,message} from './api';
const props=defineProps({uid:Number,openFavorites:Boolean});
const emit=defineEmits(['item','changed','history','report']);
const tools=[
  ['我的收藏',Star,'saved?favorites=true'],['浏览足迹',Clock,'saved?favorites=false'],
  ['估价记录',TrendCharts],['修改密码',Lock],['收到的评价',ChatDotRound]
];
const active=ref(null),rows=ref([]),loading=ref(false),saving=ref(false),error=ref('');
const fields=reactive({current:'',replacement:'',again:''});
const time=t=>new Date(t*1000).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai'});
let request=0;
onMounted(()=>{if(props.openFavorites) open(0);});
async function open(index){
  if(index===2) return emit('history');
  const key=++request;
  active.value=index;
  rows.value=[];
  error.value='';
  if(index===3) return;
  loading.value=true;
  try{
    const result=await data(api.get(index===4?'/users/'+props.uid+'/reviews':'/users/me/'+tools[index][2]));
    if(key===request) rows.value=result;
  }catch(e){if(key===request) error.value=message(e);}
  finally{if(key===request) loading.value=false;}
}
function close(){
  request++;
  active.value=null;
  Object.assign(fields,{current:'',replacement:'',again:''});
}
async function clear(){
  try{
    await ElMessageBox.confirm('清空所有浏览足迹？已收藏的商品会保留。','清空足迹',{confirmButtonText:'确定',cancelButtonText:'取消'});
    await api.delete('/users/me/visits');
    if(active.value===1) rows.value=[];
  }catch(e){if(!['cancel','close'].includes(e)) ElMessage.error(message(e));}
}
async function remove(row){
  try{
    await api.post('/users/me/saved/'+row.item_id+'?favorite=false');
    if(active.value===0) rows.value=rows.value.filter(r=>r!==row);
  }catch(e){ElMessage.error(message(e));}
}
async function password(){
  if(saving.value) return;
  if(fields.replacement!==fields.again) return ElMessage.error('两次输入的新密码不一致');
  saving.value=true;
  try{
    await api.put('/users/me/password',{current:fields.current,replacement:fields.replacement});
    close();
    emit('changed');
    ElMessage.success('密码已修改，请重新登录');
  }catch(e){ElMessage.error(message(e));}
  finally{saving.value=false;}
}
</script>
<template>
<div class="shortcuts">
  <button v-for="([label,icon],index) in tools" :key="label" @click="open(index)"><component :is="icon"/>{{label}}<ArrowRight/></button>
</div>
<el-dialog :model-value="active!==null" @close="close" :title="tools[active]?.[0]" width="min(580px,94vw)">
  <el-form v-if="active===3" label-position="top" @submit.prevent="password">
    <el-form-item label="当前密码"><el-input v-model="fields.current" type="password" autocomplete="current-password" show-password/></el-form-item>
    <el-form-item label="新密码"><el-input v-model="fields.replacement" type="password" autocomplete="new-password" placeholder="至少 8 位，最多 72 字节" show-password/></el-form-item>
    <el-form-item label="确认新密码"><el-input v-model="fields.again" type="password" autocomplete="new-password" show-password/></el-form-item>
    <p>修改成功后，所有设备都需要重新登录。</p>
    <el-button native-type="submit" type="primary" :loading="saving" :disabled="!fields.current||!fields.again||fields.replacement.length<8">确认修改</el-button>
  </el-form>
  <p v-else-if="loading">加载中…</p>
  <p v-else-if="error" role="alert">{{error}}</p>
  <p v-else-if="!rows.length">暂无记录</p>
  <div v-else class="records">
    <el-button v-if="active===1" @click="clear">清空足迹</el-button>
    <template v-if="active===4">
      <article v-for="row in rows" :key="row.id" class="row">
        <div><el-rate :model-value="row.score" disabled/><p>{{row.is_default?'系统默认好评':row.content||'未填写文字评价'}}</p><small>{{time(row.epoch)}}</small><el-button v-if="!row.is_default" text @click="emit('report',row.id)">举报评价</el-button></div>
      </article>
    </template>
    <template v-else>
      <p v-if="active===0">降价和售出提醒会显示在系统通知中。取消收藏即可停止提醒。</p>
      <small>最近 100 件商品</small>
      <article v-for="row in rows" :key="row.item_id" class="row">
        <div class="saved-info">
          <strong>{{row.title}} <span v-if="row.price!=null">· ¥{{Number(row.price).toFixed(2)}}</span></strong>
          <p v-if="active===0&&row.saved_price!=null">收藏时 ¥{{Number(row.saved_price).toFixed(2)}}
            <b v-if="row.available&&Number(row.saved_price)>Number(row.price)"> 已降 ¥{{(row.saved_price-row.price).toFixed(2)}}</b>
          </p>
          <small>{{active===0?'收藏于':'浏览于'}} {{time(row.epoch)}}</small>
        </div>
        <div class="actions">
          <el-button v-if="row.available" @click="close();emit('item',row.item_id)">查看商品</el-button>
          <span v-else>{{row.status===3?'已售出':'暂不可售'}}</span>
          <el-button v-if="active===0" @click="remove(row)">取消收藏</el-button>
        </div>
      </article>
    </template>
  </div>
</el-dialog>
</template>
<style scoped>
.shortcuts{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px;border-top:1px solid #e2ebe5;padding-top:14px;margin-top:18px}
button:not(.el-button){background:none;color:#315c48;display:flex;gap:4px;align-items:center;border:none;border-radius:8px;padding:7px 3px;font-size:14px}
button:hover{background:#f1f7f3}
svg{width:18px;height:18px}svg:last-child{width:12px;margin-left:auto}
.saved-info{flex:1;min-width:0;overflow-wrap:anywhere}
.saved-info b{color:#b74424}
.saved-info small{color:#617569}
.records{max-height:58dvh;overflow:auto}
</style>

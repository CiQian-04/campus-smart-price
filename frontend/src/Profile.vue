<script setup>
import {computed,onMounted,ref} from 'vue';
import {ElMessage} from 'element-plus';
import {EditPen,View,Hide,Goods,Clock,Location,ChatDotRound,Refresh,School,ArrowRight} from '@element-plus/icons-vue';
import api,{data,message} from './api';

import PersonalTools from './PersonalTools.vue';
const props=defineProps({me:Object,showReports:Boolean,openFavorites:Boolean});
const emit=defineEmits(['refresh','go','item','changed','history','report']);
const overview=ref({}),logs=ref([]),reports=ref([]),busy=ref(false),error=ref('');
const contact=ref(""),avatar=ref(),stamp=ref(0);
const visible=ref(false),editing=ref(false),saving=ref(false),nickname=ref(''),campus=ref('');
const section=ref(props.showReports?'report':'credit'),limit=ref(5),pendingOnly=ref(false);
const records=computed(()=>section.value==='credit'?logs.value:
  reports.value.filter(row=>!pendingOnly.value||row.status===0));
const links=[
  ['selling','在售商品',Goods,'mine'],['pending','待确认',Clock,'orders',10],
  ['meeting','待面交',Location,'orders',20],['unread','未读消息',ChatDotRound,'chat']
];
const campuses=['马尾校区','连江校区'];
const clock=new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hourCycle:'h23'});
const date=epoch=>epoch?clock.format(epoch*1000):'—';
const auth=computed(()=>['未认证','审核中','已认证','已驳回'][props.me.auth_status]);
function edit(){
  contact.value=props.me.contact||"";avatar.value=null;
  nickname.value=props.me.nickname;
  campus.value=campuses.includes(props.me.campus)?props.me.campus:'';
  editing.value=true;
}
async function save(){
  if(saving.value) return;
  saving.value=true;
  try{
    if(avatar.value?.size>2097152) throw new Error('头像不能超过 2 MB');
    await api.put('/users/me/profile',{nickname:nickname.value.trim(),campus:campus.value,contact:contact.value});
    if(avatar.value){
      const body=new FormData();body.append('photo',avatar.value);
      await api.post('/users/me/avatar',body);stamp.value++;
    }
    editing.value=false;
    emit('refresh');
    ElMessage.success('个人资料已保存');
  }catch(e){ElMessage.error(message(e));}
  finally{saving.value=false;}
}
async function load(){
  if(busy.value) return;
  busy.value=true;
  error.value='';
  try{
    [overview.value,logs.value,reports.value]=await Promise.all([
      data(api.get('/users/me/overview')),data(api.get('/users/me/credit-logs')),data(api.get('/reports/mine'))
    ]);
  }catch(e){error.value=message(e);}
  finally{busy.value=false;}
}
onMounted(load);
</script>

<template>
<div class="profile">
  <section class="identity">
    <img v-if="me.has_avatar" class="avatar" style="object-fit:cover" :src="'/api/v1/users/'+me.id+'/avatar?v='+stamp" alt="我的头像"/>
    <div v-else class="avatar">{{[...me.nickname][0]}}</div>
    <div class="identity-text">
      <div class="line"><h1>{{me.nickname}}</h1><span class="pill">{{auth}}</span></div>
      <div class="campus"><School/>{{me.campus||'未设置常用校区'}}</div>
    </div>
    <div class="metric"><b>{{me.credit_score}}</b>信用分</div>
    <div class="metric"><b>{{me.deal_count}}</b>已成交（笔）</div>
    <button class="edit" @click="edit"><EditPen/>编辑资料</button>
  </section>
  <div class="layout">
    <aside>
      <section class="box">
        <div class="line"><h2>账号信息</h2>
          <button class="icon" :aria-label="visible?'隐藏账号信息':'显示账号信息'" @click="visible=!visible"><Hide v-if="visible"/><View v-else/></button>
        </div>
        <dl>
          <dt>学号</dt><dd>{{visible?me.student_no:'****'+(me.student_no.length>4?me.student_no.slice(-4):'')}}</dd>
          <dt>邮箱</dt><dd>{{!me.email?'未设置':visible?me.email:'****@'+me.email.split('@').pop()}}</dd>
        </dl>
        <PersonalTools @report="id=>emit('report',id)" :open-favorites="openFavorites" @history="emit('history')" :uid="me.id" @item="id=>emit('item',id)" @changed="emit('changed')"/>
      </section>
      <section class="box">
        <div class="line"><h2>校园认证</h2><span class="state" :class="{warn:me.auth_status===3}">{{auth}}</span></div>
        <p v-if="me.auth_status===2">你已通过校园认证，可以发布闲置商品。</p>
        <p v-else-if="me.auth_status===1">学生证已提交，等待管理员审核。点击刷新查看最新进度。</p>
        <p v-else-if="me.auth_status===3" class="warn">审核意见：{{me.reject_reason||'请重新提交清晰的学生证照片'}}</p>
        <p v-else>上传学生证，通过审核后即可发布闲置商品。</p>
        <slot/>
      </section>
    </aside>
    <div class="primary">
      <section class="box">
        <div class="line"><h2>交易概览</h2><button class="refresh" :disabled="busy" @click="emit('refresh');load()"><Refresh/>刷新</button></div>
        <p v-if="error" role="alert" class="warn">{{error}}，请刷新重试</p>
        <div class="links">
          <button v-for="[key,label,icon,target,status] in links" :key="key" @click="emit('go',target,status)">
            <component :is="icon"/><b>{{overview[key]??'—'}}</b><span>{{label}}<ArrowRight/></span>
          </button>
        </div>
      </section>
      <section class="box">
        <div class="tabs">
          <button v-for="[key,label] in [['credit','信用流水'],['report','我的举报']]" :key="key"
            :aria-pressed="section===key" @click="section=key;limit=5">{{label}}</button>
          <el-checkbox v-if="section==='report'" v-model="pendingOnly" @change="limit=5">仅待处理</el-checkbox>
        </div>
        <p v-if="busy" class="empty">正在加载…</p>
        <p v-else-if="error" class="empty">记录加载失败</p>
        <p v-else-if="!records.length" class="empty">{{section==='credit'?'暂无信用变动':pendingOnly?'暂无待处理的举报':'暂无举报记录'}}</p>
        <article v-for="(row,i) in records.slice(0,limit)" :key="section+i">
          <template v-if="section==='credit'">
            <div class="line"><strong>{{row.reason}}</strong><b :class="{warn:row.change_val<0}">{{row.change_val>0?'+':''}}{{row.change_val}}</b></div>
            <small>{{date(row.created_epoch)}} · 变动后 {{row.after_val}} 分</small>
          </template>
          <template v-else>
            <div class="line"><strong>举报 #{{row.id}}</strong><span class="state">{{['待处理','成立','不成立'][row.status]}}</span></div>
            <p>{{row.description}}</p><p v-if="row.handle_remark">处理意见：{{row.handle_remark}}</p>
            <small>{{date(row.created_epoch)}}</small>
          </template>
        </article>
        <button v-if="records.length>limit" class="more" @click="limit+=5">查看更多</button>
      </section>
    </div>
  </div>
  <el-dialog v-model="editing" title="编辑资料" width="min(420px,94vw)" :close-on-click-modal="false">
    <el-form label-position="top" @submit.prevent="save">
      <el-form-item label="头像 · JPG / PNG，最多 2 MB"><input type="file" accept="image/png,image/jpeg" @change="avatar=$event.target.files[0]"></el-form-item>
      <el-form-item label="联系方式（仅自己可见）"><el-input v-model="contact" maxlength="80"/></el-form-item>
      <el-form-item label="昵称"><el-input v-model="nickname" maxlength="12" show-word-limit placeholder="2–12 个字符"/></el-form-item>
      <el-form-item label="常用校区">
        <el-select v-model="campus" clearable placeholder="暂不设置"><el-option v-for="name in campuses" :key="name" :value="name" :label="name"/></el-select>
        <small>新发布的商品会默认使用此校区，已有商品保持不变。</small>
      </el-form-item>
      <div class="actions"><el-button @click="editing=false">取消</el-button><el-button native-type="submit" type="primary" :loading="saving" :disabled="nickname.trim().length<2">保存资料</el-button></div>
    </el-form>
  </el-dialog>
</div>
</template>

<style scoped>
.profile{--green:#216a4d;--line:#e2ebe5;overflow-wrap:anywhere}
button:not(.el-button){font:inherit;display:flex;align-items:center;justify-content:center;gap:6px;color:var(--green);border:none;background:none;padding:0}
svg{width:18px;height:18px;flex:none}
.identity,.line,.campus,.tabs{display:flex;align-items:center;gap:12px}
.identity{background:radial-gradient(circle at 85% -100%,#428564,transparent 54%),#18503f;color:white;border-radius:18px;padding:32px;gap:20px}
.avatar{width:74px;height:74px;border-radius:50%;display:grid;place-items:center;background:#e2f2de;color:#205741;font-size:32px;font-weight:bold;flex:none}
.identity-text{flex:1;min-width:0}
h1,h2,dl,dd{margin:0}
h1{font-size:26px}
.campus{gap:5px;font-size:14px;color:#d1e6d9;margin-top:8px}
.pill,.state{font-size:12px;padding:4px 9px;border-radius:20px;background:#e4f3e9;color:#20684a;white-space:nowrap}
.metric{min-width:100px;border-left:1px solid #ffffff35;text-align:center;color:#d1e6d9;font-size:13px;padding-left:16px}
.metric b{display:block;font-size:26px;color:white;margin-bottom:4px}
.identity .edit{background:#ffffff15;border:1px solid #ffffff73;color:white;padding:9px 15px;border-radius:10px;font-size:14px}
.identity .edit:hover{background:#ffffff30}
.layout,aside,.primary{display:grid;gap:18px;align-content:start;min-width:0}
.layout{grid-template-columns:minmax(322px,34%) minmax(0,1fr);margin-top:18px}
.box{padding:22px;background:white;border:1px solid #dce8df;border-radius:16px;min-width:0}
.box .line{justify-content:space-between}
h2{font-size:18px}
.box p,small,dl{font-size:14px;line-height:1.7}
small,dt{color:#657c71}
dl{display:grid;grid-template-columns:auto 1fr;gap:12px 20px;margin-top:16px}
dd{text-align:right}
.box .refresh,.box .icon{font-size:14px;padding:5px}
.links{display:grid;grid-template-columns:repeat(4,1fr);gap:10px;margin-top:18px}
.links button{display:grid;grid-template-columns:1fr auto;padding:16px;background:#f2f7f3;border-radius:12px;justify-items:start}
.links button:hover{background:#e4f1e9}
.links svg{width:21px;height:21px}
.links b{font-size:23px;color:#203d31}
.links span{grid-column:span 2;font-size:14px;color:#476354;display:flex;align-items:center}
.links span svg{width:12px;margin-left:3px}
.tabs{gap:20px;border-bottom:1px solid var(--line)}
.tabs button{font-weight:600;color:#617169;padding:0 0 12px;border-bottom:3px solid transparent}
.tabs button[aria-pressed=true]{color:var(--green);border-color:var(--green)}
.tabs .el-checkbox{margin:-10px 0 0 auto}
article{padding:15px 0;border-bottom:1px solid var(--line);font-size:15px}
article small{display:block;margin-top:5px;font-size:13px}
article b{color:var(--green)}
.box .warn{color:#a84429}
.box .empty{padding:34px 0;text-align:center;color:#657c71}
.box .more{margin:16px auto 0;font-size:14px}
@media(max-width:920px){
  .layout{grid-template-columns:1fr}
  aside{grid-template-columns:repeat(2,minmax(0,1fr))}
  .metric{min-width:70px}
  .identity{padding:22px;gap:12px}
}
@media(max-width:700px){
  .identity{display:grid;grid-template-columns:52px 1fr auto;padding:18px 15px}
  .avatar{height:52px;width:52px;font-size:23px}
  h1{font-size:18px}
  .identity-text .line{gap:5px;flex-wrap:wrap}
  h1{max-width:100%;overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
  .identity .edit{grid-area:1/3;padding:7px;font-size:13px}
  .metric{grid-row:2;display:flex;align-items:center;gap:8px;border:0;padding:0;justify-content:center}
  .metric:nth-child(3){grid-column:1/3}
  .metric b{font-size:20px;margin:0}
  .layout,aside,.primary{gap:12px}
  aside{display:contents}
  .primary{display:contents}
  .primary .box:first-child{order:-1}
  .box{padding:15px}
  .links{gap:5px;margin-top:12px}
  .links button{display:flex;flex-direction:column;padding:12px 0;gap:4px}
  .links span{font-size:12px}
  .links span svg{display:none}
  .tabs{gap:12px;font-size:14px}
}
</style>

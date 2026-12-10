<script setup>
import {computed,onMounted,onUnmounted,reactive,ref} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import api,{clearSession,data,message,setSession} from './api';
import Admin from './Admin.vue';
import ItemFields from './ItemFields.vue';
import QuoteResult from './QuoteResult.vue';
import Orders from './Orders.vue';
import Inbox from './Inbox.vue';

const tab=ref('market'), me=ref(null), login=ref(''), categories=ref([]), items=ref([]), mine=ref([]);
const selected=ref(null), related=ref([]), dialog=ref(false), editing=ref(null), quote=ref(null), preview=ref(null);
const initialChat=ref(null), orderId=ref(null), logs=ref([]), reports=ref([]), realName=ref('');
const credentials=reactive({studentNo:'',password:'',nickname:'',campusEmail:''});
const filters=reactive({q:'',categoryId:null,conditionLevel:null,campus:'',minPrice:undefined,maxPrice:undefined});
const meet=reactive({meetPlace:'',meetTime:''}), urls=ref('');
const form=reactive(blank()), quoteForm=reactive({...blank(),originalPrice:100});
const labels=['','全新','几乎全新','轻微使用痕迹','明显使用痕迹','功能完好但有缺陷'];
const statuses=['草稿','在售','已预订','已售出','已下架','待审核','审核驳回'];
const nav=computed(()=>[['market','商品集市'],['quote','智能估价'],['mine','我的商品'],['orders','我的订单'],
  ['chat','消息'],['profile','个人中心'],...(me.value?.role===1?[['admin','后台管理']]:[])]);
const verified=computed(()=>me.value?.auth_status===2);
const categoryName=id=>categories.value.find(c=>c.id===id)?.name ?? '其他';

function blank() {
  return {categoryId:1,title:'',description:'',brand:'',originalPrice:undefined,price:undefined,
    conditionLvl:3,usedMonths:0,accessories:2,inWarranty:false,campus:''};
}
async function run(work,toast) {
  try { const result=await work(); if(toast) ElMessage.success(toast); return result; }
  catch(error) { if(!['cancel','close'].includes(error)) ElMessage.error(message(error)); }
}
async function refreshMe() { me.value=await data(api.get('/users/me')); }
async function market() { items.value=await data(api.get('/search/items',{params:filters})); }
async function myItems() { mine.value=await data(api.get('/items/mine')); }
async function go(next) {
  if(next!=='market'&&!me.value) {login.value='login';return;}
  tab.value=next;
  await run(async()=>{
    if(next==='market') await market();
    if(next==='mine') { await refreshMe(); await myItems(); }
    if(next==='profile') {
      await refreshMe();
      [logs.value,reports.value]=await Promise.all([data(api.get('/users/me/credit-logs')),data(api.get('/reports/mine'))]);
    }
  });
}
function expire() {
  me.value=null; tab.value='market'; initialChat.value=null; orderId.value=null; login.value='login'; dialog.value=false;
  quote.value=null; preview.value=null; reports.value=[]; logs.value=[]; mine.value=[];
}
async function submitAccount() {
  await run(async()=>{
    if(login.value==='register') {
      await api.post('/auth/register',credentials);
      login.value='login'; ElMessage.success('注册成功，请登录'); return;
    }
    setSession(await data(api.post('/auth/login',credentials)));
    await refreshMe(); credentials.password=''; login.value='';
  });
}
async function logout() {
  await run(()=>api.post('/auth/logout'));
  clearSession();expire();login.value='';
}
async function apply() {
  await run(async()=>{await api.post('/users/auth-apply',{realName:realName.value});realName.value='';await refreshMe();},'认证申请已提交');
}
async function detail(id) {
  await run(async()=>{
    [selected.value,related.value]=await Promise.all([data(api.get('/items/'+id)),data(api.get('/items/'+id+'/similar'))]);
    meet.meetPlace=meet.meetTime='';
  });
}
function edit(item=null) {
  editing.value=item;
  Object.assign(form,item?{categoryId:item.category_id,title:item.title,description:item.description??'',brand:item.brand??'',
    originalPrice:Number(item.original_price),price:Number(item.price),conditionLvl:item.condition_lvl,usedMonths:item.used_months,
    accessories:item.accessories,inWarranty:Boolean(item.in_warranty),campus:item.campus??''}:blank());
  preview.value=null;urls.value='';dialog.value=true;
}
const images=()=>urls.value.split(/\r?\n/).map(text=>text.trim()).filter(Boolean);
async function estimate(fromForm=false) {
  await run(async()=>{
    const input=fromForm?{...form,has_photo:images().length>0}:quoteForm;
    const response=await data(api.post('/price/estimate',{...input,conditionLevel:input.conditionLvl}));
    if(fromForm) preview.value=response; else quote.value=response;
  });
}
async function save(draft=false) {
  await run(async()=>{
    const body={...form};
    if(!editing.value||urls.value.trim()) body.images=images();
    if(editing.value) await api.put('/items/'+editing.value.id,body);
    else await api.post(draft?'/items/draft':'/items/publish',body);
    dialog.value=false;await go('mine');
  },draft?'草稿已保存':'商品已保存');
}
async function act(item,action) {
  await run(async()=>{
    if(action==='publish') await api.post('/items/publish',{draftId:item.id,price:item.price});
    else if(action==='delete') {
      await ElMessageBox.confirm('确认删除此商品？','删除商品');
      await api.delete('/items/'+item.id);
    } else await api.post('/items/'+item.id+'/'+action);
    await myItems();
  },'操作成功');
}
async function buy() {
  if(!me.value) {login.value='login';return;}
  await run(async()=>{
    const response=await data(api.post('/orders',{itemId:selected.value.id,...meet,requestId:crypto.randomUUID()}));
    selected.value=null;orderId.value=response.id;await go('orders');
  },'下单成功');
}
async function chat() {
  if(!me.value) {login.value='login';return;}
  await run(async()=>{
    initialChat.value=await data(api.post('/conversations',{itemId:selected.value.id}));
    selected.value=null;await go('chat');
  });
}
async function report() {
  await run(async()=>{
    const {value}=await ElMessageBox.prompt('请说明举报原因','举报商品',{inputPattern:/^.{1,300}$/,inputErrorMessage:'请输入 1 至 300 字'});
    await api.post('/reports',{targetType:1,targetId:selected.value.id,reasonType:5,description:value});
  },'举报已提交');
}
onMounted(async()=>{
  window.addEventListener('session-expired',expire);
  if(localStorage.getItem('token')) await run(refreshMe);
  await run(async()=>{[categories.value,items.value]=await Promise.all([data(api.get('/categories/tree')),data(api.get('/search/items'))]);});
});
onUnmounted(()=>window.removeEventListener('session-expired',expire));
</script>

<template>
  <header><div class="bar">
    <button class="brand" @click="go('market')">拾集 · 校园集市</button>
    <el-button v-if="!me" @click="login='login'">登录 / 注册</el-button><el-button v-else text @click="logout">退出登录</el-button>
  </div><nav aria-label="主导航"><button v-for="[key,label] in nav" :key="key" :class="{active:key===tab}" @click="go(key)">{{label}}</button></nav></header>

  <main class="wrap">
    <section v-if="tab==='market'">
      <div class="row"><div><h1>商品集市</h1><p>找教材、数码和校园闲置，约在校内面交。</p></div>
        <div><el-button type="primary" :disabled="!verified" @click="edit()">发布闲置</el-button><small v-if="!verified"> 需先完成校园认证</small></div></div>
      <form class="panel filters" @submit.prevent="run(market)">
        <el-input v-model="filters.q" placeholder="搜索标题和描述" clearable/>
        <el-select v-model="filters.categoryId" placeholder="全部品类" clearable><el-option v-for="c in categories" :key="c.id" :value="c.id" :label="c.name"/></el-select>
        <el-select v-model="filters.conditionLevel" placeholder="全部成色" clearable><el-option v-for="n in 5" :key="n" :value="n" :label="labels[n]"/></el-select>
        <el-input v-model="filters.campus" placeholder="校区"/><el-input-number v-model="filters.minPrice" :min="0" placeholder="最低价"/><el-input-number v-model="filters.maxPrice" :min="0" placeholder="最高价"/>
        <el-button native-type="submit" type="primary">搜索</el-button>
      </form>
      <el-empty v-if="!items.length" description="暂无符合条件的商品"/>
      <div v-else class="cards"><button v-for="item in items" :key="item.id" class="card" @click="detail(item.id)">
        <img v-if="item.cover" :src="item.cover" :alt="item.title" loading="lazy"><div v-else class="empty-cover">暂无图片</div>
        <div class="card-text"><small>{{categoryName(item.category_id)}} · {{labels[item.condition_lvl]}}</small>
          <h2>{{item.title}}</h2><strong class="price">¥{{item.price}}</strong><p>{{item.campus || '校内面交'}}</p></div>
      </button></div>
    </section>

    <section v-if="tab==='quote'" class="panel">
      <h1>智能估价</h1><el-form label-position="top" @submit.prevent="estimate()">
        <ItemFields :form="quoteForm" :categories="categories"/>
        <el-button type="primary" native-type="submit">获取估价</el-button>
      </el-form><QuoteResult :quote="quote"/>
    </section>

    <section v-if="tab==='mine'" class="panel">
      <div class="row"><h1>我的商品</h1><el-button :disabled="!verified" @click="edit()">新建商品</el-button></div>
      <p v-if="!verified">需先完成校园认证</p><el-empty v-if="!mine.length" description="暂无商品"/>
      <article v-for="item in mine.filter(i=>i.status!==7)" :key="item.id" class="row">
        <div><strong>{{item.title}}</strong><p>{{categoryName(item.category_id)}} · ¥{{item.price}} · {{statuses[item.status]}}</p><p v-if="item.reject_reason">{{item.reject_reason}}</p></div>
        <div class="actions">
          <el-button v-if="[0,1,4,5,6].includes(item.status)" :disabled="!verified" @click="edit(item)">编辑</el-button>
          <el-button v-if="item.status===0" @click="act(item,'publish')">提交审核</el-button>
          <el-button v-if="item.status===1" @click="act(item,'offline')">下架</el-button>
          <el-button v-if="item.status===4" @click="act(item,'relist')">重新上架</el-button>
          <el-button v-if="[0,4,6].includes(item.status)" @click="act(item,'delete')">删除</el-button>
        </div>
      </article>
    </section>

    <Orders v-if="tab==='orders' && me" :me="me" :initial-id="orderId" @opened="orderId=null"/>
    <Inbox v-if="tab==='chat' && me" :me="me" :initial-chat="initialChat"/>
    <Admin v-if="tab==='admin' && me?.role===1" :me="me"/>

    <section v-if="tab==='profile' && me" class="panel">
      <h1>{{me.nickname}}</h1><p>{{['未认证','审核中','已认证','已驳回'][me.auth_status]}} · 信用 {{me.credit_score}} · 已成交 {{me.deal_count}} 笔</p>
      <p v-if="me.reject_reason">审核意见：{{me.reject_reason}}</p>
      <form v-if="[0,3].includes(me.auth_status)" class="actions" @submit.prevent="apply">
        <el-input v-model="realName" placeholder="学生证上的姓名" maxlength="32"/><el-button type="primary" native-type="submit" :disabled="!realName.trim()">申请校园认证</el-button>
      </form>
      <h2>信用流水</h2><p v-if="!logs.length">暂无信用变动</p>
      <p v-for="(entry,index) in logs" :key="index">{{entry.reason}} · {{entry.change_val>0?'+':''}}{{entry.change_val}} · {{entry.created_at}}</p>
      <h2>我的举报</h2><p v-if="!reports.length">暂无举报</p>
      <p v-for="entry in reports" :key="entry.id">#{{entry.id}} · {{['待处理','成立','不成立'][entry.status]}} · {{entry.handle_remark || entry.description}}</p>
    </section>
  </main>

  <el-dialog :model-value="Boolean(login)" @close="login=''" :title="login==='register'?'注册':'登录'" width="min(440px,94vw)">
    <el-form label-position="top" @submit.prevent="submitAccount">
      <el-form-item label="学号"><el-input v-model="credentials.studentNo"/></el-form-item>
      <el-form-item label="密码"><el-input v-model="credentials.password" type="password" show-password/></el-form-item>
      <template v-if="login==='register'"><el-form-item label="昵称"><el-input v-model="credentials.nickname"/></el-form-item>
        <el-form-item label="校园邮箱"><el-input v-model="credentials.campusEmail"/></el-form-item></template>
      <el-button native-type="submit" type="primary">{{login==='register'?'注册':'登录'}}</el-button>
      <el-button text @click="login=login==='register'?'login':'register'">{{login==='register'?'已有账号，去登录':'创建账号'}}</el-button>
    </el-form>
  </el-dialog>
  <el-dialog v-model="dialog" :title="editing?'编辑商品':'发布闲置'" width="min(660px,94vw)">
    <el-form label-position="top" @submit.prevent="save()">
      <ItemFields :form="form" :categories="categories" full/>
      <el-form-item :label="editing?'新图片地址（留空保留原图）':'图片地址（每行一张）'"><el-input v-model="urls" type="textarea"/></el-form-item>
      <QuoteResult :quote="preview"/>
      <div class="actions"><el-button @click="estimate(true)">获取估价</el-button>
        <el-button v-if="!editing" @click="save(true)">保存草稿</el-button>
        <el-button native-type="submit" type="primary">{{editing?'保存修改':'提交审核'}}</el-button></div>
    </el-form>
  </el-dialog>
  <el-dialog :model-value="Boolean(selected)" @close="selected=null" :title="selected?.title" width="min(660px,94vw)">
    <template v-if="selected">
      <div v-if="selected.images?.length" class="photos"><img v-for="url in selected.images" :key="url" :src="url" :alt="selected.title"></div>
      <p class="price">¥{{selected.price}}</p><p>{{categoryName(selected.category_id)}} · {{labels[selected.condition_lvl]}} · {{selected.campus || '校内面交'}}</p>
      <p>{{selected.description || '卖家尚未添加描述'}}</p><p>卖家 {{selected.seller_nickname}} · 信用 {{selected.credit_score}}</p>
      <template v-if="selected.seller_id!==me?.id">
        <div class="actions"><el-button @click="chat">联系卖家</el-button><el-button v-if="me" @click="report">举报商品</el-button></div>
        <el-form label-position="top" @submit.prevent="buy">
          <el-form-item label="面交地点"><el-input v-model="meet.meetPlace" maxlength="100"/></el-form-item>
          <el-form-item label="面交时间"><input v-model="meet.meetTime" type="datetime-local" required></el-form-item>
          <el-button type="primary" native-type="submit" :disabled="!meet.meetPlace.trim() || !meet.meetTime">确认下单</el-button>
        </el-form>
      </template>
      <template v-if="related.length"><h3>相似商品</h3><el-button v-for="item in related" :key="item.id" text @click="detail(item.id)">{{item.title}}</el-button></template>
    </template>
  </el-dialog>
</template>

<style src="./style.css"></style>

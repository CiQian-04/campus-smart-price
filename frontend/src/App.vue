<script setup>
import {computed,defineAsyncComponent,onMounted,onUnmounted,reactive,ref,watch} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import {WarningFilled,Plus} from '@element-plus/icons-vue';
import api,{clearSession,data,hasSession,message,setSession} from './api';
import TradeToolbar from './TradeToolbar.vue';
import TradeCover from './TradeCover.vue';
import './trade.css';
import ItemFields from './ItemFields.vue';
import QuoteResult from './QuoteResult.vue';
import Recommendations from './Recommendations.vue';
import {usePagedList} from './usePagedList';
import ListPager from './ListPager.vue';
import StudentCardField from './StudentCardField.vue';
import {prepareJpeg} from './images';

import Notices from './Notices.vue';
const QuoteHistory=defineAsyncComponent(()=>import('./QuoteHistory.vue'));
const showHistory=ref(false),comparison=ref(null),favoriteRoute=ref(0);
function resetQuote(){
  clearQuote();
  comparison.value=null;
  Object.assign(quoteForm,blankQuote());
}
function reuseQuote({form,base}){
  showHistory.value=false;
  resetQuote();
  Object.assign(quoteForm,form);
  comparison.value=base;
  go('quote');
}
const favorite=ref(false),savingFavorite=ref(false),profileReports=ref(false);
function openNotice(row) {
  if(row.target==='favorites'){
    favoriteRoute.value++;
    profileReports.value=false;
    return go('profile');
  }
  favoriteRoute.value=0;
  if(row.target==='meeting') row={...row,target:'orders'};
  if(row.target==='orders') orderId.value=row.order_id;
  if(row.target==='profile') profileReports.value=row.content.startsWith('举报');
  go(row.target);
}
async function toggleFavorite(){
  const id=selected.value.id;
  savingFavorite.value=true;
  await run(async()=>{
    const saved=await data(api.post('/users/me/saved/'+id,null,{params:{favorite:!favorite.value}}));
    if(selected.value?.id===id) favorite.value=saved;
  });
  savingFavorite.value=false;
}
function publishQuote(){
  edit();
  Object.assign(form,quoteForm,{price:quote.value.p50});
}
const Valuation=defineAsyncComponent(()=>import('./Valuation.vue'));
const Orders=defineAsyncComponent(()=>import('./Orders.vue'));
const Profile=defineAsyncComponent(()=>import('./Profile.vue'));
const Inbox=defineAsyncComponent(()=>import('./Inbox.vue'));
const tab=ref('market'), me=ref(null), login=ref(''), categories=ref([]);
const catalog=usePagedList('/search/items',20), mine=usePagedList('/items/mine',12);
const selected=ref(null), related=ref([]), dialog=ref(false), editing=ref(null), quote=ref(null), preview=ref(null);
const chatUnread=ref(0),chatState=ref({drafts:{},pending:new Set()});
function openConversation(thread){
  initialChat.value=thread;
  go('chat');
}
function openChatOrder(id){
  orderId.value=id;
  go('orders');
}
const initialChat=ref(null), orderId=ref(null), orderStatus=ref(null), realName=ref('');
const includeVerification=ref(false), registerName=ref(''), registerPhoto=ref(null), profilePhoto=ref(null);
const accountSubmitting=ref(false), verificationSubmitting=ref(false);
const credentials=reactive({studentNo:'',password:'',nickname:'',email:'',emailCode:''});
const defaults={days:null,q:'',categoryId:null,conditionLevel:null,campus:'',minPrice:undefined,maxPrice:undefined,sort:'latest'};
const filters=reactive({...defaults});
const meet=reactive({meetPlace:'',meetTime:''}), urls=ref('');
const buying=ref(false);
let pendingOrderRequest=null;
const listingFields=ref(null),linkPanel=ref(null);
const places=ref([]), itemPicker=ref(null), itemPhotos=ref([]), photosLoading=ref(false), itemSaving=ref(false);
const meetCampus=ref('');
const meetCampuses=computed(()=>[...new Set(places.value.map(place=>place.campus))]);
const campusPlaces=computed(()=>places.value.filter(place=>place.campus===meetCampus.value).slice(0,3));
let photoSelection=0;
const form=reactive(blank()), quoteForm=reactive(blankQuote());
const labels=['','全新','几乎全新','轻微使用痕迹','明显使用痕迹','功能完好但有缺陷'];
const mineFilters=reactive({q:'',status:null}),saleItem=ref(null);
function searchMine(params={q:'',status:null}){
  Object.assign(mineFilters,params);
  return mine.load(1,mineFilters);
}
function showSales(item){
  saleItem.value={id:item.id,title:item.title};
  go('orders');
}
const statuses=['草稿','在售','已预订','已售出','已下架','待审核','审核驳回'];
const nav=[['market','商品集市'],['quote','智能估价'],['mine','我的商品'],['orders','我的订单'],
  ['chat','消息'],['profile','个人中心']];
const verified=computed(()=>me.value?.auth_status===2);
const categoryName=id=>categories.value.find(c=>c.id===id)?.name ?? '其他';
const categoryOptions=computed(()=>{
  const ordered=[];
  const visited=new Set();
  function addChildren(parent,depth) {
    if(depth>3) return;
    for(const c of categories.value.filter(row=>row.parent_id===parent)) {
      if(visited.has(c.id)) continue;
      visited.add(c.id);
      ordered.push({...c,label:'　'.repeat(depth-1)+c.name+(categories.value.some(child=>child.parent_id===c.id)?'':' ('+c.item_count+')')});
      addChildren(c.id,depth+1);
    }
  }
  addChildren(0,1);
  return ordered;
});
const estimating=ref(false), previewing=ref(false);
let quoteRequest=0, previewRequest=0;
function clearPreview() {previewRequest++;preview.value=null;previewing.value=false;}
function clearQuote() {quoteRequest++;quote.value=null;estimating.value=false;}
watch(quoteForm,clearQuote);
const estimateFields=Object.keys(form).filter(key=>key!=='price').map(key=>()=>form[key]);
watch([...estimateFields,urls,()=>itemPhotos.value.length,dialog],(_,old,cleanup)=>{
  clearPreview();
  if(!dialog.value||!form.categoryId||!(form.originalPrice>0)||!form.conditionLvl) return;
  const timer=setTimeout(()=>estimate(true,true),550);
  cleanup(()=>clearTimeout(timer));
});
const unusuallyPriced=computed(()=>preview.value&&form.price>0&&
  (form.price<preview.value.p10*.5||form.price>preview.value.p90*1.5));
const dismissed=ref(false);
watch([preview,()=>form.price],()=>dismissed.value=false);
const batch=ref([]);
watch(()=>mine.rows,()=>batch.value=[]);
async function offlineBatch(){
  const ids=[...batch.value];
  await ElMessageBox.confirm('确认下架所选 '+ids.length+' 件商品？','批量下架');
  await api.post('/items/batch-offline',ids);
  await mine.load();
}
async function history(item){
  const changes=await data(api.get('/items/'+item.id+'/changes'));
  await ElMessageBox.alert(changes.map(r=>r.created_at+'　¥'+r.old_price+' → ¥'+r.new_price).join('\n')||'暂无改价记录','改价历史');
}

function blankQuote() {
  return {categoryId:1,originalPrice:100,conditionLvl:3,usedMonths:0,accessories:2,inWarranty:false};
}
function blank() {
  return {...blankQuote(),originalPrice:undefined,title:'',description:'',brand:'',price:undefined,campus:''};
}
async function run(work,toast) {
  try { const result=await work(); if(toast) ElMessage.success(toast); return result; }
  catch(error) { if(!['cancel','close'].includes(error)) ElMessage.error(message(error)); }
}
async function refreshMe() { me.value=await data(api.get('/users/me')); }
const recent=ref([]);
watch(()=>me.value?.id,id=>{
  recent.value=[];
  if(id) try {recent.value=JSON.parse(localStorage.getItem('recent:'+id)||'[]');} catch {}
},{immediate:true});
function remember(terms){
  recent.value=terms;
  try {localStorage.setItem('recent:'+me.value.id,JSON.stringify(terms));}catch {}
}
function market() {
  const term=filters.q.trim();
  if(me.value&&term) remember([term,...recent.value.filter(t=>t!==term)].slice(0,8));
  return catalog.load(1,filters);
}
watch(()=>[filters.minPrice,filters.maxPrice,filters.campus,filters.conditionLevel],(_,old,cleanup)=>{
  const timer=setTimeout(()=>catalog.load(1,filters),400);
  cleanup(()=>clearTimeout(timer));
});
function resetFilters() {Object.assign(filters,defaults);return market();}
function quickCategory(id) {
  filters.categoryId=id;
  return run(market);
}
async function suggestions(text,callback) {
  try {
    const terms=await data(api.get('/search/suggest',{params:{q:text}}));
    callback([...new Set([...recent.value.filter(t=>t.toLowerCase().includes(text.toLowerCase())),...terms])].slice(0,8).map(value=>({value})));
  } catch { callback([]); }
}
async function go(next,status=null) {
  if(next!=='profile') {profileReports.value=false;favoriteRoute.value=0;}
  if(next!=='orders') saleItem.value=null;
  if(next!=='chat') initialChat.value=null;
  orderStatus.value=status;
  if(next!=='market'&&!me.value) {login.value='login';return;}
  tab.value=next;
  await run(async()=>{
    if(next==='market') await market();
    if(next==='mine') { await refreshMe(); await searchMine(); }
    if(next==='profile') await refreshMe();
  });
}
function expire() {
  complaint.value=null;seller.value=null;
  chatUnread.value=0;chatState.value={drafts:{},pending:new Set()};
  selected.value=null; profileReports.value=false;
  me.value=null; tab.value='market'; initialChat.value=null; orderId.value=null; login.value='login'; dialog.value=false;
  showHistory.value=false; favoriteRoute.value=0;resetQuote(); clearPreview(); orderStatus.value=null; saleItem.value=null; mine.reset();
  realName.value=''; profilePhoto.value=null; resetRegisterPhoto();
}
function resetRegisterPhoto() {
  includeVerification.value=false;
  registerName.value='';
  registerPhoto.value=null;
}
function closeAccount() {login.value='';resetRegisterPhoto();}
function toggleAccount() {
  login.value=login.value==='register'?'login':'register';
  resetRegisterPhoto();
}
function verificationForm(name,photo) {
  const form=new FormData();
  form.append('realName',name.trim());
  form.append('photo',photo,'student-card.jpg');
  return form;
}
const emailPolicy=ref({}),sendingCode=ref(false);
watch(login,async value=>{
  if(value==='register') await run(async()=>{emailPolicy.value=await data(api.get('/auth/email-policy'));});
});
async function sendCode(){
  sendingCode.value=true;
  try{await api.post('/auth/email-code',{email:credentials.email});ElMessage.success('已发送，验证码 5 分钟内有效');}
  finally{sendingCode.value=false;}
}
async function submitAccount() {
  if(accountSubmitting.value) return;
  accountSubmitting.value=true;
  try {
    await run(async()=>{
      if(login.value==='register') {
        let body={...credentials};
        if(includeVerification.value) {
          if(!registerName.value.trim()||!registerPhoto.value) throw new Error('请填写学生证姓名并上传照片。');
          body=verificationForm(registerName.value,registerPhoto.value);
          body.append('account',new Blob([JSON.stringify(credentials)],{type:'application/json'}));
        }
        const result=await data(api.post('/auth/register',body));
        resetRegisterPhoto();
        login.value='login';
        ElMessage.success(result.verificationSubmitted?'注册成功，认证申请已提交。请登录查看进度。':'注册成功，请登录');
        return;
      }
      const {studentNo,password}=credentials;
      setSession(await data(api.post('/auth/login',{studentNo,password})));
      await refreshMe(); credentials.password=''; closeAccount();
    });
  } finally {accountSubmitting.value=false;}
}
async function logout() {
  await run(()=>api.post('/auth/logout'));
  clearSession();expire();closeAccount();
}
async function apply() {
  if(verificationSubmitting.value||!realName.value.trim()||!profilePhoto.value) return;
  verificationSubmitting.value=true;
  try {
    await run(async()=>{
      await api.post('/users/auth-apply',verificationForm(realName.value,profilePhoto.value));
      realName.value=''; profilePhoto.value=null; await refreshMe();
    },'认证申请已提交');
  } finally {verificationSubmitting.value=false;}
}
async function detail(id) {
  await run(async()=>{
    const uid=me.value?.id;
    const [item,similar]=await Promise.all([data(api.get('/items/'+id)),data(api.get('/items/'+id+'/similar'))]);
    favorite.value=false;
    if(uid && uid===me.value?.id) {
      try { favorite.value=await data(api.post('/users/me/saved/'+id)); }
      catch(e) { ElMessage.warning('未能同步浏览记录，请重新打开商品'); }
    }
    if(uid!==me.value?.id) return;
    selected.value=item;
    related.value=similar;
    meet.meetPlace=meet.meetTime='';
    pendingOrderRequest=null;
    places.value=[];
    meetCampus.value='';
    const {campus}=selected.value;
    try {
      const nearby=await data(api.get('/meet-places',{params:{campus,buyerCampus:me.value?.campus}}));
      if(selected.value?.id===id) {
        places.value=nearby;
        meetCampus.value=nearby[0]?.campus ?? '';
      }
    } catch { /* A manually entered location remains available. */ }
  });
}
const listingStep=ref(1);
const roughPrice=computed(()=>{
  if(!(form.originalPrice>0)||!form.conditionLvl) return null;
  const month=new Date().getMonth()+1;
  const season=[2,3,9,10].includes(month)?1.05:[1,6,12].includes(month)?.98:[5,7].includes(month)?.92:1;
  const decay=({1:.55,2:.70,3:.60,4:.50,5:.40})[form.categoryId]??.55;
  const price=form.originalPrice*Math.exp(-decay*(form.usedMonths||0)/12)*[0,.85,.72,.58,.42,.30][form.conditionLvl]*season;
  return [Math.max(.01,price*.7).toFixed(2),Math.max(.01,Math.min(form.originalPrice,price*1.3)).toFixed(2)];
});
const priceCeiling=computed(()=>Math.min(99999,Math.max(1,Math.ceil((preview.value?.p90||0)*1.8))));
async function advance(){
  if(listingStep.value===1&&!await listingFields.value.validate()) return;
  if(listingStep.value===3) return save();
  listingStep.value++;
}
function edit(item=null) {
  listingStep.value=1;
  editing.value=item;
  Object.assign(form,item?{categoryId:item.category_id,title:item.title,description:item.description??'',brand:item.brand??'',
    originalPrice:Number(item.original_price),price:Number(item.price),conditionLvl:item.condition_lvl,usedMonths:item.used_months,
    accessories:item.accessories,inWarranty:Boolean(item.in_warranty),campus:item.campus??''}:{...blank(),campus:me.value.campus||''});
  preview.value=null;urls.value='';dialog.value=true;
  resetItemPhotos();
  itemPhotos.value=(item?.images||[]).map(url=>({preview:url,url}));
}
const images=()=>urls.value.split(/\r?\n/).map(text=>text.trim()).filter(Boolean);
function resetItemPhotos() {
  photoSelection++;
  for(const entry of itemPhotos.value) URL.revokeObjectURL(entry.preview);
  itemPhotos.value=[];
  photosLoading.value=false;
}
onUnmounted(resetItemPhotos);
async function selectItemPhotos(event) {
  const files=Array.from(event.dataTransfer?.files??event.target.files??[]);
  if(photosLoading.value||itemSaving.value) return;
  if(!event.dataTransfer) event.target.value='';
  if(!files.length) return;
  if(files.length+itemPhotos.value.length+images().length>6) {
    ElMessage.error('商品照片与图片链接合计最多 6 张');
    return;
  }
  const request=++photoSelection;
  photosLoading.value=true;
  try {
    await run(async()=>{
      for(const file of files) {
        const blob=await prepareJpeg(file);
        if(request!==photoSelection) return;
        itemPhotos.value.push({blob,preview:URL.createObjectURL(blob),url:null});
      }
    });
  } finally {if(request===photoSelection) photosLoading.value=false;}
}
function removeItemPhoto(index) {
  const [entry]=itemPhotos.value.splice(index,1);
  URL.revokeObjectURL(entry.preview);
}
async function uploadedImages() {
  const links=images();
  if(links.length+itemPhotos.value.length>6) throw new Error('商品照片与图片链接合计最多 6 张');
  const invalid=links.findIndex(url=>url.length>255||!/^(https?:\/\/[^/\s]+.*|\/(?!\/).+)$/.test(url));
  if(invalid>=0){
    linkPanel.value.open=true;
    linkPanel.value.querySelector('textarea')?.focus();
    throw new Error('第 '+(invalid+1)+' 个图片链接无效，请填写有效地址，最多 255 个字符');
  }
  for(const entry of itemPhotos.value) {
    if(!entry.url) {
      const body=new FormData();
      body.append('photo',entry.blob,'item.jpg');
      entry.url=(await data(api.post('/item-photos',body))).url;
    }
  }
  return [...itemPhotos.value.map(entry=>entry.url),...links];
}
async function estimate(fromForm=false,automatic=false) {
  const loading=fromForm?previewing:estimating;
  if(loading.value) return;
  const request=fromForm?++previewRequest:++quoteRequest;
  const current=()=>request===(fromForm?previewRequest:quoteRequest);
  loading.value=true;
  try {
      if(fromForm&&Array.from(form.title.trim()).length>80) throw new Error('商品标题最多 80 个字符，首尾空白不计');
      const input=fromForm?{...form,title:form.title.trim(),itemId:editing.value?.id,hasPhoto:images().length>0||itemPhotos.value.length>0}:quoteForm;
    const response=await data(api.post('/price/estimate',{...input,conditionLevel:input.conditionLvl}));
    if(!current()) return;
    if(fromForm) preview.value=response; else quote.value=response;
  } catch(error) {
    if(current()&&!automatic) ElMessage.error(message(error));
  } finally {if(current()) loading.value=false;}
}
async function save(draft=false) {
  if(itemSaving.value||photosLoading.value) return;
  itemSaving.value=true;
  try {
    if(!await listingFields.value.validate()) return;
    await run(async()=>{
      const body={...form,title:form.title.trim()};
      body.images=await uploadedImages();
      if(editing.value) await api.put('/items/'+editing.value.id,body);
      else await api.post(draft?'/items/draft':'/items/publish',body);
      dialog.value=false;await go('mine');
    },draft||editing.value?.status===0?'草稿已保存':editing.value?.status===4?'修改已保存，商品仍处于下架状态':'已提交审核，通过后将在集市展示');
  } finally {itemSaving.value=false;}
}
async function act(item,action) {
  await run(async()=>{
    if(action==='publish') await api.post('/items/publish',{draftId:item.id,price:item.price});
    else if(action==='delete') {
      await ElMessageBox.confirm('确定删除「'+item.title+'」吗？删除后无法恢复。','删除商品',{confirmButtonText:'删除',cancelButtonText:'取消',type:'warning'});
      await api.delete('/items/'+item.id);
    } else await api.post('/items/'+item.id+'/'+action);
    await mine.load();
  },{publish:'草稿已提交审核',delete:'商品已删除',offline:'商品已下架',relist:'重新上架申请已提交审核'}[action]);
}
async function buy() {
  if(!me.value) {login.value='login';return;}
  if(buying.value||!selected.value||!meet.meetPlace.trim()||!meet.meetTime) return;
  const order={itemId:selected.value.id,...meet};
  const signature=JSON.stringify(order);
  if(pendingOrderRequest?.signature!==signature) {
    const requestId=Array.from(crypto.getRandomValues(new Uint8Array(16)),byte=>byte.toString(16).padStart(2,'0')).join('');
    pendingOrderRequest={signature,requestId};
  }
  buying.value=true;
  try {
    await run(async()=>{
      const response=await data(api.post('/orders',{...order,requestId:pendingOrderRequest.requestId}));
      selected.value=null;orderId.value=response.id;await go('orders');
    },'下单成功');
  } finally {buying.value=false;}
}
async function chat() {
  if(!me.value) {login.value='login';return;}
  await run(async()=>{
    initialChat.value=await data(api.post('/conversations',{itemId:selected.value.id}));
    selected.value=null;await go('chat');
  });
}
const complaint=ref(null),seller=ref(null);
function report(type,id) {
  complaint.value={targetType:type,targetId:id,reasonType:1,description:''};
}
async function submitReport(){
  await api.post('/reports',complaint.value);
  complaint.value=null;
  ElMessage.success('举报已提交');
}
async function showSeller(id){
  const [profile,reviews]=await Promise.all([data(api.get('/users/'+id+'/public')),data(api.get('/users/'+id+'/reviews'))]);
  seller.value={...profile,reviews};
}
onMounted(async()=>{
  window.addEventListener('session-expired',expire);
  if(hasSession()) await run(refreshMe);
  await Promise.all([market(),run(async()=>{categories.value=await data(api.get('/categories/tree'));})]);
});
onUnmounted(()=>{
  window.removeEventListener('session-expired',expire);
});
</script>

<template>
  <header><div class="bar">
    <button class="brand" @click="go('market')">拾集 · 校园集市</button>
    <Notices @unread="count=>{if(tab!=='chat') chatUnread=count}" v-if="me" :key="me.id" @open="openNotice"/>
    <el-button v-if="!me" @click="login='login'">登录 / 注册</el-button><el-button v-else text @click="logout">退出登录</el-button>
  </div><nav aria-label="主导航">
    <button v-for="[key,label] in nav" :key="key" :class="{active:key===tab}" @click="go(key)">{{label}}<span v-if="key==='chat'&&chatUnread" class="chat-count" aria-hidden="true">{{chatUnread>99?'99+':chatUnread}}</span></button>
    <a v-if="me?.role===1" href="/admin" target="_blank" rel="noopener">管理后台</a>
  </nav></header>

  <main class="wrap">
    <section v-if="tab==='market'">
      <section class="market-head">
        <div><small>马尾校区　/　连江校区</small><h1>校园闲置，好物再相遇</h1>
        <div class="actions"><button :disabled="!verified" :title="verified?'发布闲置':'请先在个人中心完成校园认证'" @click="edit()">发布闲置</button>
          <button @click="go('quote')">试试智能估价</button></div></div>
        <div class="campus-art" aria-hidden="true">
          <svg viewBox="0 0 300 126" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linejoin="round">
            <circle cx="233" cy="48" r="34" fill="#f5d492" stroke="none"/>
            <path d="M0 120h296M40 120V66h54v54m107 0V66h55v54M91 51l56-35 57 35H91Zm7 5h99v64H98zM109 64h77m-77 48h77M116 65v47m11-47v47m42-47v47m11-47v47M139 112V88a9 9 0 0 1 18 0v24M52 77h30m-30 13h30m-30 13h30m131-26h30m-30 13h30m-30 13h30"/>
            <circle cx="147" cy="38" r="7"/><path d="M20 120V88m0 13C-15 97 21 38 24 65s19 32-4 36Zm257 19V92m0 12c-28-4-9-43 0-43s29 41 0 43ZM64 30l9 5 10-7m-41-7 8 4 7-5"/>
          </svg>
        </div>
      </section>
      <Recommendations v-if="me" :key="me.id" :selected-id="selected?.id" @open="detail"/>
      <div class="panel quick-categories" role="group" aria-label="按商品分类快速查询">
        <strong>商品分类</strong>
        <el-button round :type="filters.categoryId==null?'primary':''" :aria-pressed="filters.categoryId==null" @click="quickCategory(null)">全部</el-button>
        <el-button v-for="c in categories.filter(row=>row.parent_id===0)" :key="c.id" round :type="filters.categoryId===c.id?'primary':''"
          :aria-pressed="filters.categoryId===c.id" @click="quickCategory(c.id)">{{c.name}}</el-button>
      </div>
      <form class="panel filters" novalidate @submit.prevent="run(market)">
        <el-autocomplete v-model="filters.q" placeholder="搜索标题和描述" clearable :fetch-suggestions="suggestions"
          :trigger-on-focus="false" @select="run(market)"/>
        <el-select v-model="filters.categoryId" placeholder="全部品类" clearable @change="run(market)"><el-option v-for="c in categoryOptions" :key="c.id" :value="c.id" :label="c.label"/></el-select>
        <el-select v-model="filters.days" placeholder="发布时间" clearable @change="market"><el-option v-for="d in [1,7,30]" :key="d" :value="d" :label="'近 '+d+' 天'"/></el-select>
        <el-select v-model="filters.conditionLevel" placeholder="全部成色" clearable><el-option v-for="n in 5" :key="n" :value="n" :label="labels[n]"/></el-select>
        <el-input v-model="filters.campus" placeholder="校区"/><el-input-number v-model="filters.minPrice" :min="0" :step=".01" :precision="2" placeholder="最低价"/><el-input-number v-model="filters.maxPrice" :min="0" :step=".01" :precision="2" placeholder="最高价"/>
        <div class="actions"><el-button native-type="submit" type="primary">搜索</el-button><el-button text @click="resetFilters">重置</el-button></div>
      </form>
      <div v-if="recent.length" class="actions">最近搜索
        <el-button v-for="t in recent" :key="t" text @click="filters.q=t;market()">{{t}}</el-button>
        <el-button text @click="remember([])">清空</el-button>
      </div>
      <div class="market-sort actions" role="group" aria-label="商品排序">
        <el-button v-for="[key,label] in [['latest','最新发布'],['priceAsc','价格从低到高'],['priceDesc','价格从高到低']]" :key="key"
          size="small" :type="filters.sort===key?'primary':''" :aria-pressed="filters.sort===key"
          @click="filters.sort=key;market()">{{label}}</el-button>
        <el-button v-if="me?.campus" size="small" :type="filters.campus===me.campus?'primary':''"
          @click="filters.campus=filters.campus===me.campus?'':me.campus;market()">同校区</el-button>
        <small v-if="!catalog.loading&&!catalog.error">共 {{catalog.total}} 件商品</small>
      </div>
      <p v-if="catalog.loading" role="status">正在加载商品…</p>
      <p v-else-if="catalog.error" role="alert">{{catalog.error}} <el-button text @click="market">重试</el-button></p>
      <el-empty v-else-if="!catalog.rows.length" description="暂无符合条件的商品"/>
      <div v-else class="cards"><button v-for="item in catalog.rows" :key="item.id" class="card" @click="detail(item.id)">
        <span v-if="item.cover?.startsWith('/demo-goods/')" class="sample-label">演示</span>
        <img v-if="item.cover" :src="item.cover" :alt="item.title" loading="lazy"><div v-else class="empty-cover">暂无图片</div>
        <div class="card-text"><small>{{categoryName(item.category_id)}} · {{labels[item.condition_lvl]}}</small>
          <h2>{{item.title}}</h2><strong class="price">¥{{item.price}}</strong><p>{{item.campus || '校内面交'}}</p></div>
      </button></div>
      <ListPager :list="catalog"/>
    </section>

    <QuoteHistory v-if="showHistory&&me" :categories="categoryOptions" :labels="labels" @close="showHistory=false" @reuse="reuseQuote"/>
    <Valuation :comparison="comparison" @history="showHistory=true" @unlink="comparison=null" v-if="tab==='quote'" :form="quoteForm" :categories="categoryOptions" :quote="quote"
      :verified="verified" :loading="estimating" @publish="publishQuote" @profile="go('profile')"
      @reset="resetQuote" @estimate="estimate()"/>

    <section v-if="tab==='mine'" class="trade-page">
      <div class="page-title">
        <div><h1>我的商品</h1><p>管理闲置、草稿与审核进度</p></div>
        <el-button v-if="verified" type="primary" :icon="Plus" @click="edit()">新建商品</el-button>
        <el-button v-else type="primary" @click="go('profile')">{{me?.auth_status===1?'查看认证进度':'去认证'}}</el-button>
      </div>
      <p v-if="!verified">通过校园认证后即可发布商品。</p>
      <div v-if="mine.rows.some(r=>r.status===1)" class="actions">
        <el-button @click="batch=mine.rows.filter(r=>r.status===1).map(r=>r.id)">全选本页在售商品</el-button>
        <el-button :disabled="!batch.length" @click="run(offlineBatch)">批量下架（{{batch.length}}）</el-button>
      </div>
      <TradeToolbar :filters="mineFilters" :list="mine" :statuses="[1,2,3,5,6,4,0].map(n=>[n,statuses[n]])"
        placeholder="搜索我的商品标题" @search="searchMine"/>
      <p v-if="mine.loading" role="status">正在加载商品…</p>
      <p v-else-if="mine.error" role="alert">{{mine.error}} <el-button text @click="mine.load()">重试</el-button></p>
      <el-empty v-else-if="!mine.rows.length" class="trade-empty" :description="mineFilters.q||mineFilters.status!=null?'没有符合条件的商品':'还没有发布过商品'">
        <el-button v-if="mineFilters.q||mineFilters.status!=null" @click="searchMine()">查看全部商品</el-button>
        <el-button v-else @click="go('quote')">先估个价</el-button>
      </el-empty>
      <div v-else class="inventory">
        <article v-for="item in mine.rows" :key="item.id" class="trade-card">
          <div class="trade-body">
            <TradeCover :src="item.cover"/>
            <div class="trade-info">
              <div class="trade-line">
                <h2>{{item.title||'未命名草稿'}}</h2>
                <span class="trade-status" :class="['muted','good','pending','muted','muted','pending','alert'][item.status]">{{statuses[item.status]}}</span>
              </div>
              <p>{{[categoryName(item.category_id),labels[item.condition_lvl],item.campus].filter(Boolean).join(' · ')}}</p>
              <div class="trade-line">
                <strong class="trade-price">{{item.price==null?'待定价':'¥'+Number(item.price).toFixed(2)}}</strong>
                <small>浏览 {{item.view_count||0}} 次</small>
              </div>
            </div>
          </div>
          <p v-if="item.status===6" class="trade-hint caution">审核意见 · {{item.reject_reason||'请修改后重新提交审核'}}</p>
          <div class="trade-controls">
            <label v-if="item.status===1"><input type="checkbox" v-model="batch" :value="item.id">选择</label>
            <el-button text @click="run(()=>history(item))">改价记录</el-button>
            <el-button v-if="item.status===1" text @click="detail(item.id)">查看详情</el-button>
            <el-button v-if="[2,3].includes(item.status)" @click="showSales(item)">查看关联订单</el-button>
            <el-button v-if="[0,4,6].includes(item.status)" text type="danger" @click="act(item,'delete')">删除</el-button>
            <el-button v-if="item.status===1" @click="act(item,'offline')">下架</el-button>
            <el-button v-if="[0,1,4,5,6].includes(item.status)" :disabled="!verified" :type="[1,6].includes(item.status)?'primary':''" @click="edit(item)">编辑</el-button>
            <el-button v-if="item.status===0" type="primary" @click="act(item,'publish')">提交审核</el-button>
            <el-button v-if="item.status===4" type="primary" @click="act(item,'relist')">重新上架</el-button>
          </div>
        </article>
      </div>
      <ListPager :list="mine"/>
    </section>

    <Orders @chat="openConversation" @market="go('market')" :initial-item="saleItem" v-if="tab==='orders' && me" :me="me" :initial-id="orderId" :initial-status="orderStatus" @opened="orderId=null"/>
    <Inbox :state="chatState" @order="openChatOrder" @unread="chatUnread=$event" v-if="tab==='chat' && me" :me="me" :initial-chat="initialChat"
      @opened="initialChat=null" @item="detail"/>

    <Profile @report="id=>report(3,id)" :key="favoriteRoute+'-'+profileReports" :open-favorites="favoriteRoute>0" @history="showHistory=true" :show-reports="profileReports" @item="detail" @changed="clearSession();expire()" v-if="tab==='profile' && me" :me="me" @go="go" @refresh="run(refreshMe)">
      <el-form v-if="[0,3].includes(me.auth_status)" label-position="top" @submit.prevent="apply">
        <StudentCardField v-model:name="realName" v-model:photo="profilePhoto"/>
        <el-button type="primary" native-type="submit" :loading="verificationSubmitting" :disabled="!realName.trim()||!profilePhoto">{{me.auth_status===3?'重新提交认证':'申请校园认证'}}</el-button>
      </el-form>
    </Profile>
  </main>

  <el-dialog :model-value="!!seller" title="用户主页" @close="seller=null" width="min(500px,94vw)">
    <template v-if="seller">
      <img v-if="seller.has_avatar" width="64" height="64" style="border-radius:50%;object-fit:cover" :src="'/api/v1/users/'+seller.id+'/avatar'" alt="头像">
      <h3>{{seller.nickname}} · {{seller.verified?'已认证':'未认证'}}</h3>
      <p>信用 {{seller.credit_score}} · 成交 {{seller.deal_count}} 笔</p>
      <el-button v-if="me&&me.id!==seller.id" text @click="report(2,seller.id)">举报用户</el-button>
      <h4>收到的评价（{{seller.reviews.length}}）</h4>
      <p v-for="r in seller.reviews" :key="r.id">{{r.score}} 星 · {{r.content||'无文字评价'}}
        <el-button v-if="me&&!r.is_default" text @click="report(3,r.id)">举报评价</el-button></p>
    </template>
  </el-dialog>
  <el-dialog :model-value="!!complaint" title="提交举报" @close="complaint=null" width="min(420px,94vw)">
    <el-form v-if="complaint" @submit.prevent="run(submitReport)">
      <el-select v-model="complaint.reasonType"><el-option v-for="(name,index) in ['虚假信息','违规商品','欺诈','骚扰辱骂','其他']" :key="name" :value="index+1" :label="name"/></el-select>
      <el-input v-model="complaint.description" type="textarea" :rows="4" maxlength="300" placeholder="请描述具体情况"/>
      <el-button type="primary" native-type="submit" :disabled="!complaint.description.trim()">提交</el-button>
    </el-form>
  </el-dialog>
  <el-dialog :model-value="Boolean(login)" @close="closeAccount" :title="login==='register'?'注册':'登录'" width="min(440px,94vw)">
    <el-form label-position="top" @submit.prevent="submitAccount">
      <el-form-item label="学号">
        <el-input v-model="credentials.studentNo" autocomplete="username" :aria-describedby="login==='register'?'register-student-hint':undefined"/>
        <small v-if="login==='register'" id="register-student-hint" class="register-hint">2–20 位，限英文字母、数字、下划线或短横线。</small>
      </el-form-item>
      <el-form-item label="密码">
        <el-input v-model="credentials.password" type="password" show-password :autocomplete="login==='register'?'new-password':'current-password'" :aria-describedby="login==='register'?'register-password-hint':undefined"/>
        <small v-if="login==='register'" id="register-password-hint" class="register-hint">至少 8 位，最多 72 字节。仅用英文字母、数字或英文符号时为 8–72 位。</small>
      </el-form-item>
      <template v-if="login==='register'">
        <el-form-item label="昵称">
          <el-input v-model="credentials.nickname" autocomplete="nickname" aria-describedby="register-nickname-hint"/>
          <small id="register-nickname-hint" class="register-hint">2–12 个字符，首尾空格不计。</small>
        </el-form-item>
        <el-form-item label="邮箱">
          <el-input v-model="credentials.email" type="email" autocomplete="email" placeholder="例如 name@qq.com" aria-describedby="register-email-hint"/>
          <small id="register-email-hint" class="register-hint">{{emailPolicy.required&&emailPolicy.domain?'请使用 @'+emailPolicy.domain+' 邮箱':'最多 64 个字符，支持常用邮箱。'}}</small>
        </el-form-item>
        <el-form-item v-if="emailPolicy.required" label="邮箱验证码">
          <el-input v-model="credentials.emailCode" maxlength="6" inputmode="numeric"/>
          <el-button :loading="sendingCode" @click="run(sendCode)">发送验证码</el-button>
        </el-form-item>
        <el-checkbox v-model="includeVerification">同时申请校园认证</el-checkbox>
        <StudentCardField v-if="includeVerification" v-model:name="registerName" v-model:photo="registerPhoto"/>
        <p v-else class="register-hint">也可以注册后在个人中心拍照申请。</p>
      </template>
      <el-button native-type="submit" type="primary" :loading="accountSubmitting"
        :disabled="login==='register'&&includeVerification&&(!registerName.trim()||!registerPhoto)">{{login==='register'?'注册':'登录'}}</el-button>
      <el-button text :disabled="accountSubmitting" @click="toggleAccount">{{login==='register'?'已有账号，去登录':'创建账号'}}</el-button>
    </el-form>
  </el-dialog>
  <el-dialog destroy-on-close v-model="dialog" :title="editing?'编辑商品':'发布闲置'" width="min(1080px,96vw)"
    :show-close="!itemSaving" :close-on-click-modal="!itemSaving" :close-on-press-escape="!itemSaving" @closed="resetItemPhotos">
    <div class="actions" style="margin-bottom:20px"><el-tag v-for="(label,i) in ['基础信息','描述与图片','确认标价']" :key="label" :type="listingStep===i+1?'success':'info'" :effect="listingStep===i+1?'dark':'plain'">{{i+1}} · {{label}}</el-tag></div>
    <el-form label-position="top" class="publish-layout" novalidate @submit.prevent="advance">
      <div>
      <ItemFields :step="listingStep" ref="listingFields" :form="form" :categories="categoryOptions" full/>
      <div v-show="listingStep===2" @dragover.prevent @drop.prevent="selectItemPhotos($event)">
      <el-form-item label="商品图片 · 可拖入照片">
        <input ref="itemPicker" type="file" accept="image/*" multiple hidden @change="selectItemPhotos">
        <el-button :disabled="photosLoading||itemSaving" @click="itemPicker.click()">选择商品照片</el-button>
        <small class="register-hint">照片与链接合计 {{itemPhotos.length+images().length}} / 6 张，第一张作为封面。移除封面后将顺延。</small>
        <div v-if="itemPhotos.length" class="item-photo-previews">
          <div v-for="(entry,index) in itemPhotos" :key="entry.preview">
            <TradeCover :src="entry.preview"/>
            <el-button v-if="index" text :disabled="itemSaving" @click="itemPhotos.splice(index-1,0,...itemPhotos.splice(index,1))">前移</el-button>
            <el-button v-if="index" text :disabled="itemSaving" @click="itemPhotos.unshift(...itemPhotos.splice(index,1))">设为封面</el-button>
            <el-button text :disabled="itemSaving" @click="removeItemPhoto(index)">移除</el-button>
          </div>
        </div>
      </el-form-item>
      <details ref="linkPanel" class="image-links"><summary>使用图片链接</summary>
        <el-input v-model="urls" type="textarea" placeholder="每行一个地址"/>
      </details>
      </div>
      <section v-if="listingStep===3">
        <h3>{{form.title}}</h3>
        <p>{{categoryName(form.categoryId)}} · {{labels[form.conditionLvl]}} · {{itemPhotos.length+images().length}} 张图片</p>
        <template v-if="preview">
          <div class="price-band">
            <span :style="{left:preview.p10/priceCeiling*100+'%',width:(preview.p90-preview.p10)/priceCeiling*100+'%'}"></span>
            <i :style="{left:preview.p50/priceCeiling*100+'%'}"></i>
            <input aria-label="拖动调整标价" type="range" min="0.01" :max="priceCeiling" step="0.01" :value="form.price??preview.p50" @input="form.price=Number($event.target.value)">
          </div>
          <small>绿色为建议区间，深色竖线为建议价。可拖动调价或直接输入金额。</small>
          <p v-if="form.price>preview.p90&&!unusuallyPriced&&!dismissed">高于同类参考区间，可能延长成交周期。<el-button text @click="dismissed=true">关闭</el-button></p>
        </template>
      </section>
      <div class="actions" style="margin-top:20px">
        <el-button v-if="listingStep>1" :disabled="itemSaving" @click="listingStep--">上一步</el-button>
        <el-button v-if="listingStep<3" type="primary" :disabled="photosLoading" @click="advance">下一步</el-button>
        <template v-else>
          <el-button v-if="!editing" :disabled="itemSaving||photosLoading" @click="save(true)">保存草稿</el-button>
          <el-button native-type="submit" type="primary" :loading="itemSaving" :disabled="photosLoading">{{editing?'保存修改':'提交审核'}}</el-button>
        </template>
      </div>
      </div><aside aria-label="实时估价">
      <p v-if="!preview&&roughPrice">本地预估区间 ¥{{roughPrice[0]}} – ¥{{roughPrice[1]}}，仅供参考</p>
      <p v-else-if="!preview&&!previewing">填写原价和成色后自动估价，也可手动获取。</p>
      <p v-if="previewing" role="status">正在估价…</p>
      <QuoteResult :quote="preview"/>
      <p v-if="unusuallyPriced&&!dismissed" role="alert" style="color:#a34515">标价偏离建议区间超过 50%，请核对金额。仍可提交。<el-button text @click="dismissed=true">关闭提醒</el-button></p>
      <div class="actions"><el-button :loading="previewing" :disabled="photosLoading||itemSaving" @click="estimate(true)">获取估价</el-button>
        <el-button v-if="preview" :disabled="preview.p50>99999||itemSaving" @click="form.price=preview.p50">采用建议价</el-button>
        <small v-if="form.price">当前标价 ¥{{form.price}}</small>
</div></aside>
    </el-form>
  </el-dialog>
  <el-dialog :model-value="Boolean(selected)" @close="selected=null" width="min(660px,94vw)">
    <template #header="{titleId,titleClass}">
      <button v-if="selected && me && selected.seller_id!==me.id" type="button" class="report-item"
        aria-label="举报商品" title="举报商品" @click="report(1,selected.id)">
        <WarningFilled aria-hidden="true"/>
      </button>
      <span :id="titleId" :class="titleClass" class="item-detail-title" role="heading" aria-level="2">{{selected?.title}}</span>
    </template>
    <template v-if="selected">
      <div v-if="selected.images?.length" class="photos"><img v-for="url in selected.images" :key="url" :src="url" :alt="selected.title"></div>
      <el-button v-if="me&&me.id!==selected.seller_id" :loading="savingFavorite" @click="toggleFavorite">{{favorite?'取消收藏':'收藏商品'}}</el-button>
      <p class="price">¥{{selected.price}} <del v-if="Number(selected.original_price)>Number(selected.price)">原价 ¥{{selected.original_price}}</del></p><p>{{categoryName(selected.category_id)}} · {{labels[selected.condition_lvl]}} · {{selected.campus || '校内面交'}}</p>
      <p v-if="selected.reference" style="background:#f3f6f4;padding:12px;border-radius:10px">同类参考区间 ¥{{selected.reference.p10}} – ¥{{selected.reference.p90}}
        <small v-if="selected.price>selected.reference.p90&&selected.reference.p90>0"> · 标价比区间上限高 {{Math.round(100*(selected.price/selected.reference.p90-1))}}%</small></p>
      <p>{{selected.description || '卖家尚未添加描述'}}</p><p>卖家 <el-button text @click="run(()=>showSeller(selected.seller_id))">{{selected.seller_nickname}} · 查看主页</el-button> · 信用 {{selected.credit_score}}</p>
      <template v-if="selected.seller_id!==me?.id">
        <div class="actions"><el-button @click="chat">联系卖家</el-button></div>
        <el-form label-position="top" @submit.prevent="buy">
          <el-form-item label="面交地点">
            <el-input v-model="meet.meetPlace" maxlength="100" placeholder="选择推荐地点或自行填写"/>
            <div v-if="places.length" class="meet-place-options">
              <div class="actions" role="group" aria-label="推荐校区">
                <el-button v-for="campus in meetCampuses" :key="campus" size="small"
                  :type="meetCampus===campus?'primary':''" :aria-pressed="meetCampus===campus" @click="meetCampus=campus">{{campus}}</el-button>
              </div>
              <div class="actions meet-place-options" role="group" aria-label="推荐地点">
                <el-button v-for="place in campusPlaces" :key="place.id" size="small"
                  :type="meet.meetPlace===place.address?'primary':''" :aria-pressed="meet.meetPlace===place.address"
                  @click="meet.meetPlace=place.address">{{place.name}}</el-button>
              </div>
            </div>
          </el-form-item>
          <el-form-item label="面交时间（北京时间）"><input v-model="meet.meetTime" type="datetime-local" required></el-form-item>
          <el-button type="primary" native-type="submit" :loading="buying" :disabled="!meet.meetPlace.trim() || !meet.meetTime">确认下单</el-button>
        </el-form>
      </template>
      <template v-if="related.length"><h3>相似商品</h3><el-button v-for="item in related" :key="item.id" text @click="detail(item.id)">{{item.title}}</el-button></template>
    </template>
  </el-dialog>
</template>

<style scoped>
.chat-count{display:inline-block;vertical-align:middle;background:#bd3b2e;border-radius:14px;margin-left:5px;padding:1px 5px;font-size:11px;font-weight:bold;color:white}
.item-detail-title{display:block;overflow-wrap:anywhere}
.price-band{position:relative;height:24px;overflow:hidden;background:#e7efea;border-radius:8px}
.price-band span,.price-band i{position:absolute;height:100%;background:#8bd4ad}
.price-band i{width:3px;background:#16583e}
.price-band input{position:absolute;inset:0;width:100%;margin:0;background:transparent;appearance:none;cursor:pointer;accent-color:#d27b2e}
.price-band input::-webkit-slider-thumb{appearance:none;border:2px solid white;background:#c4661a;width:20px;height:20px;border-radius:50%}
@media(min-width:900px){
.publish-layout{display:grid;grid-template-columns:minmax(0,1.1fr) minmax(0,1fr);gap:28px;align-items:start}
.publish-layout aside{position:sticky;top:12px;max-height:82vh;overflow:auto;padding:12px;background:#f5f9f6;border-radius:14px}
}
.report-item{position:absolute;top:2px;right:48px;display:grid;place-items:center;width:44px;height:44px;padding:0;border:0;border-radius:50%;background:transparent;color:#dc343c}
.report-item svg{width:23px;height:23px;fill:currentColor}
.report-item:hover{background:#fff1f1;color:#ba1f2a}
.report-item:focus-visible{outline:2px solid currentColor;outline-offset:-4px}
.report-item+.item-detail-title{padding-right:44px}
</style>

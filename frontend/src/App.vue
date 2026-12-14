<script setup>
import {computed,defineAsyncComponent,onMounted,onUnmounted,reactive,ref,watch} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import api,{clearSession,data,message,setSession} from './api';
import ItemFields from './ItemFields.vue';
import QuoteResult from './QuoteResult.vue';
import {usePagedList} from './usePagedList';
import ListPager from './ListPager.vue';
import StudentCardField from './StudentCardField.vue';
import {prepareJpeg} from './images';

const Orders=defineAsyncComponent(()=>import('./Orders.vue'));
const Inbox=defineAsyncComponent(()=>import('./Inbox.vue'));
const tab=ref('market'), me=ref(null), login=ref(''), categories=ref([]);
const catalog=usePagedList('/search/items',20), mine=usePagedList('/items/mine',12);
const selected=ref(null), related=ref([]), dialog=ref(false), editing=ref(null), quote=ref(null), preview=ref(null);
const initialChat=ref(null), orderId=ref(null), logs=ref([]), reports=ref([]), realName=ref('');
const includeVerification=ref(false), registerName=ref(''), registerPhoto=ref(null), profilePhoto=ref(null);
const accountSubmitting=ref(false), verificationSubmitting=ref(false);
const credentials=reactive({studentNo:'',password:'',nickname:'',email:''});
const defaults={q:'',categoryId:null,conditionLevel:null,campus:'',minPrice:undefined,maxPrice:undefined,sort:'latest'};
const filters=reactive({...defaults});
const meet=reactive({meetPlace:'',meetTime:''}), urls=ref('');
const buying=ref(false);
let pendingOrderRequest=null;
const places=ref([]), itemPicker=ref(null), itemPhotos=ref([]), photosLoading=ref(false), itemSaving=ref(false);
const meetCampus=ref('');
const meetCampuses=computed(()=>[...new Set(places.value.map(place=>place.campus))]);
const campusPlaces=computed(()=>places.value.filter(place=>place.campus===meetCampus.value));
let photoSelection=0;
const form=reactive(blank()), quoteForm=reactive({...blank(),originalPrice:100});
const labels=['','全新','几乎全新','轻微使用痕迹','明显使用痕迹','功能完好但有缺陷'];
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
      ordered.push({...c,label:'　'.repeat(depth-1)+c.name});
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
watch([...estimateFields,urls,()=>itemPhotos.value.length,dialog],clearPreview);

function blank() {
  return {categoryId:1,title:'',description:'',brand:'',originalPrice:undefined,price:undefined,
    conditionLvl:3,usedMonths:0,accessories:2,inWarranty:false,campus:''};
}
async function run(work,toast) {
  try { const result=await work(); if(toast) ElMessage.success(toast); return result; }
  catch(error) { if(!['cancel','close'].includes(error)) ElMessage.error(message(error)); }
}
async function refreshMe() { me.value=await data(api.get('/users/me')); }
function market() {return catalog.load(1,filters);}
function resetFilters() {Object.assign(filters,defaults);return market();}
function quickCategory(id) {
  filters.categoryId=id;
  return run(market);
}
async function suggestions(text,callback) {
  try {
    const terms=await data(api.get('/search/suggest',{params:{q:text}}));
    callback(terms.map(value=>({value})));
  } catch { callback([]); }
}
async function go(next) {
  if(next!=='market'&&!me.value) {login.value='login';return;}
  tab.value=next;
  await run(async()=>{
    if(next==='market') await market();
    if(next==='mine') { await refreshMe(); await mine.load(1); }
    if(next==='profile') {
      await refreshMe();
      [logs.value,reports.value]=await Promise.all([data(api.get('/users/me/credit-logs')),data(api.get('/reports/mine'))]);
    }
  });
}
function expire() {
  me.value=null; tab.value='market'; initialChat.value=null; orderId.value=null; login.value='login'; dialog.value=false;
  clearQuote(); clearPreview(); reports.value=[]; logs.value=[]; mine.reset();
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
    [selected.value,related.value]=await Promise.all([data(api.get('/items/'+id)),data(api.get('/items/'+id+'/similar'))]);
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
function edit(item=null) {
  editing.value=item;
  Object.assign(form,item?{categoryId:item.category_id,title:item.title,description:item.description??'',brand:item.brand??'',
    originalPrice:Number(item.original_price),price:Number(item.price),conditionLvl:item.condition_lvl,usedMonths:item.used_months,
    accessories:item.accessories,inWarranty:Boolean(item.in_warranty),campus:item.campus??''}:blank());
  preview.value=null;urls.value='';dialog.value=true;
  resetItemPhotos();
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
  const files=Array.from(event.target.files ?? []);
  event.target.value='';
  if(!files.length) return;
  if(files.length+itemPhotos.value.length>6) {
    ElMessage.error('最多选择 6 张商品照片');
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
  if(links.length+itemPhotos.value.length>6) throw new Error('最多上传 6 张商品图片');
  for(const entry of itemPhotos.value) {
    if(!entry.url) {
      const body=new FormData();
      body.append('photo',entry.blob,'item.jpg');
      entry.url=(await data(api.post('/item-photos',body))).url;
    }
  }
  return [...itemPhotos.value.map(entry=>entry.url),...links];
}
async function estimate(fromForm=false) {
  const loading=fromForm?previewing:estimating;
  if(loading.value) return;
  const request=fromForm?++previewRequest:++quoteRequest;
  const current=()=>request===(fromForm?previewRequest:quoteRequest);
  loading.value=true;
  try {
    const input=fromForm?{...form,itemId:editing.value?.id,hasPhoto:images().length>0||itemPhotos.value.length>0||Boolean(editing.value?.cover)}:quoteForm;
    const response=await data(api.post('/price/estimate',{...input,conditionLevel:input.conditionLvl}));
    if(!current()) return;
    if(fromForm) preview.value=response; else quote.value=response;
  } catch(error) {
    if(current()) ElMessage.error(message(error));
  } finally {if(current()) loading.value=false;}
}
async function save(draft=false) {
  if(itemSaving.value||photosLoading.value) return;
  itemSaving.value=true;
  try {
    await run(async()=>{
      const body={...form};
      if(!editing.value||urls.value.trim()||itemPhotos.value.length) body.images=await uploadedImages();
      if(editing.value) await api.put('/items/'+editing.value.id,body);
      else await api.post(draft?'/items/draft':'/items/publish',body);
      dialog.value=false;await go('mine');
    },draft?'草稿已保存':'商品已保存');
  } finally {itemSaving.value=false;}
}
async function act(item,action) {
  await run(async()=>{
    if(action==='publish') await api.post('/items/publish',{draftId:item.id,price:item.price});
    else if(action==='delete') {
      await ElMessageBox.confirm('确认删除此商品？','删除商品');
      await api.delete('/items/'+item.id);
    } else await api.post('/items/'+item.id+'/'+action);
    await mine.load();
  },'操作成功');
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
async function report() {
  await run(async()=>{
    const {value}=await ElMessageBox.prompt('请说明举报原因','举报商品',{inputPattern:/^.{1,300}$/,inputErrorMessage:'请输入 1 至 300 字'});
    await api.post('/reports',{targetType:1,targetId:selected.value.id,reasonType:5,description:value});
  },'举报已提交');
}
onMounted(async()=>{
  window.addEventListener('session-expired',expire);
  if(localStorage.getItem('token')) await run(refreshMe);
  await Promise.all([market(),run(async()=>{categories.value=await data(api.get('/categories/tree'));})]);
});
onUnmounted(()=>{
  window.removeEventListener('session-expired',expire);
});
</script>

<template>
  <header><div class="bar">
    <button class="brand" @click="go('market')">拾集 · 校园集市</button>
    <el-button v-if="!me" @click="login='login'">登录 / 注册</el-button><el-button v-else text @click="logout">退出登录</el-button>
  </div><nav aria-label="主导航">
    <button v-for="[key,label] in nav" :key="key" :class="{active:key===tab}" @click="go(key)">{{label}}</button>
    <a href="/admin">管理后台</a>
  </nav></header>

  <main class="wrap">
    <section v-if="tab==='market'">
      <div class="row"><div><h1>商品集市</h1><p>找教材、数码和校园闲置，约在校内面交。</p></div>
        <div><el-button type="primary" :disabled="!verified" @click="edit()">发布闲置</el-button><small v-if="!verified"> 需先完成校园认证</small></div></div>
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
        <el-select v-model="filters.conditionLevel" placeholder="全部成色" clearable><el-option v-for="n in 5" :key="n" :value="n" :label="labels[n]"/></el-select>
        <el-input v-model="filters.campus" placeholder="校区"/><el-input-number v-model="filters.minPrice" :min="0" :step=".01" :precision="2" placeholder="最低价"/><el-input-number v-model="filters.maxPrice" :min="0" :step=".01" :precision="2" placeholder="最高价"/>
        <div class="actions"><el-button native-type="submit" type="primary">搜索</el-button><el-button text @click="resetFilters">重置</el-button></div>
      </form>
      <div class="market-sort actions" role="group" aria-label="商品排序">
        <el-button v-for="[key,label] in [['latest','最新发布'],['priceAsc','价格从低到高'],['priceDesc','价格从高到低']]" :key="key"
          size="small" :type="filters.sort===key?'primary':''" :aria-pressed="filters.sort===key"
          @click="filters.sort=key;market()">{{label}}</el-button>
        <small v-if="!catalog.loading&&!catalog.error">共 {{catalog.total}} 件商品</small>
      </div>
      <p v-if="catalog.loading" role="status">正在加载商品…</p>
      <p v-else-if="catalog.error" role="alert">{{catalog.error}} <el-button text @click="market">重试</el-button></p>
      <el-empty v-else-if="!catalog.rows.length" description="暂无符合条件的商品"/>
      <div v-else class="cards"><button v-for="item in catalog.rows" :key="item.id" class="card" @click="detail(item.id)">
        <img v-if="item.cover" :src="item.cover" :alt="item.title" loading="lazy"><div v-else class="empty-cover">暂无图片</div>
        <div class="card-text"><small>{{categoryName(item.category_id)}} · {{labels[item.condition_lvl]}}</small>
          <h2>{{item.title}}</h2><strong class="price">¥{{item.price}}</strong><p>{{item.campus || '校内面交'}}</p></div>
      </button></div>
      <ListPager :list="catalog"/>
    </section>

    <section v-if="tab==='quote'" class="panel">
      <h1>智能估价</h1><el-form label-position="top" novalidate @submit.prevent="estimate()">
        <ItemFields :form="quoteForm" :categories="categoryOptions"/>
        <el-button type="primary" native-type="submit" :loading="estimating">获取估价</el-button>
      </el-form><QuoteResult :quote="quote"/>
    </section>

    <section v-if="tab==='mine'" class="panel">
      <div class="row"><h1>我的商品</h1><el-button :disabled="!verified" @click="edit()">新建商品</el-button></div>
      <p v-if="!verified">需先完成校园认证</p>
      <p v-if="mine.loading" role="status">正在加载商品…</p>
      <p v-else-if="mine.error" role="alert">{{mine.error}} <el-button text @click="mine.load()">重试</el-button></p>
      <el-empty v-else-if="!mine.rows.length" description="暂无商品"/>
      <article v-for="item in mine.rows" v-else :key="item.id" class="row">
        <div><strong>{{item.title}}</strong><p>{{categoryName(item.category_id)}} · ¥{{item.price}} · {{statuses[item.status]}}</p><p v-if="item.reject_reason">{{item.reject_reason}}</p></div>
        <div class="actions">
          <el-button v-if="[0,1,4,5,6].includes(item.status)" :disabled="!verified" @click="edit(item)">编辑</el-button>
          <el-button v-if="item.status===0" @click="act(item,'publish')">提交审核</el-button>
          <el-button v-if="item.status===1" @click="act(item,'offline')">下架</el-button>
          <el-button v-if="item.status===4" @click="act(item,'relist')">重新上架</el-button>
          <el-button v-if="[0,4,6].includes(item.status)" @click="act(item,'delete')">删除</el-button>
        </div>
      </article>
      <ListPager :list="mine"/>
    </section>

    <Orders v-if="tab==='orders' && me" :me="me" :initial-id="orderId" @opened="orderId=null"/>
    <Inbox v-if="tab==='chat' && me" :me="me" :initial-chat="initialChat"/>

    <section v-if="tab==='profile' && me" class="panel">
      <h1>{{me.nickname}}</h1><p>{{['未认证','审核中','已认证','已驳回'][me.auth_status]}} · 信用 {{me.credit_score}} · 已成交 {{me.deal_count}} 笔</p>
      <p v-if="me.reject_reason">审核意见：{{me.reject_reason}}</p>
      <p v-if="me.auth_status===1">认证资料已提交，根据管理员审核结果更新认证状态。</p>
      <el-form v-if="[0,3].includes(me.auth_status)" label-position="top" @submit.prevent="apply">
        <StudentCardField v-model:name="realName" v-model:photo="profilePhoto"/>
        <el-button type="primary" native-type="submit" :loading="verificationSubmitting" :disabled="!realName.trim()||!profilePhoto">{{me.auth_status===3?'重新提交认证':'申请校园认证'}}</el-button>
      </el-form>
      <h2>信用流水</h2><p v-if="!logs.length">暂无信用变动</p>
      <p v-for="(entry,index) in logs" :key="index">{{entry.reason}} · {{entry.change_val>0?'+':''}}{{entry.change_val}} · {{entry.created_at}}</p>
      <h2>我的举报</h2><p v-if="!reports.length">暂无举报</p>
      <p v-for="entry in reports" :key="entry.id">#{{entry.id}} · {{['待处理','成立','不成立'][entry.status]}} · {{entry.handle_remark || entry.description}}</p>
    </section>
  </main>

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
          <small id="register-email-hint" class="register-hint">最多 64 个字符，支持 QQ、163、Gmail 等常用邮箱。</small>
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
  <el-dialog v-model="dialog" :title="editing?'编辑商品':'发布闲置'" width="min(660px,94vw)"
    :show-close="!itemSaving" :close-on-click-modal="!itemSaving" :close-on-press-escape="!itemSaving" @closed="resetItemPhotos">
    <el-form label-position="top" novalidate @submit.prevent="save()">
      <ItemFields :form="form" :categories="categoryOptions" full/>
      <el-form-item label="商品图片">
        <input ref="itemPicker" type="file" accept="image/*" multiple hidden @change="selectItemPhotos">
        <el-button :disabled="photosLoading||itemSaving" @click="itemPicker.click()">选择商品照片</el-button>
        <small class="register-hint">{{editing?'最多 6 张；选择新照片将替换原图。':'最多 6 张，第一张作为封面。'}}</small>
        <div v-if="itemPhotos.length" class="item-photo-previews">
          <div v-for="(entry,index) in itemPhotos" :key="entry.preview">
            <img :src="entry.preview" :alt="'商品照片 '+(index+1)">
            <el-button text :disabled="itemSaving" @click="removeItemPhoto(index)">移除</el-button>
          </div>
        </div>
      </el-form-item>
      <details class="image-links"><summary>使用图片链接</summary>
        <el-input v-model="urls" type="textarea" placeholder="每行一个地址"/>
      </details>
      <QuoteResult :quote="preview"/>
      <div class="actions"><el-button :loading="previewing" :disabled="photosLoading||itemSaving" @click="estimate(true)">获取估价</el-button>
        <el-button v-if="preview" :disabled="preview.p50>99999||itemSaving" @click="form.price=preview.p50">采用建议价</el-button>
        <el-button v-if="!editing" :disabled="itemSaving||photosLoading" @click="save(true)">保存草稿</el-button>
        <el-button native-type="submit" type="primary" :loading="itemSaving" :disabled="photosLoading">{{editing?'保存修改':'提交审核'}}</el-button></div>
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

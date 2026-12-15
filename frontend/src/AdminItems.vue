<script setup>
import {computed,onMounted,onUnmounted,ref} from 'vue';
import api,{data,message} from './api';

const categories=ref([]), categoryError=ref('');
const rows=ref([]), loading=ref(false), loadError=ref('');
const categoryId=ref(null), status=ref(null), page=ref(1), total=ref(0);
const size=12;
const states=[[null,'全部状态'],[1,'在售'],[3,'已售']];
const roots=computed(()=>categories.value.filter(category=>category.parent_id===0));
const money=new Intl.NumberFormat('zh-CN',{style:'currency',currency:'CNY'});
const date=value=>String(value??'—').replace('T',' ').slice(0,16);
let listRequest=0;

async function loadCategories() {
  categoryError.value='';
  try { categories.value=await data(api.get('/categories/tree')); }
  catch(error) { categoryError.value=message(error); }
}
async function load() {
  const request=++listRequest;
  loading.value=true;
  loadError.value='';
  try {
    const result=await api.get('/admin/items',{params:{categoryId:categoryId.value,status:status.value,page:page.value,size}});
    if(request!==listRequest) return;
    total.value=Number(result.headers['x-total-count']);
    const lastPage=Math.max(1,Math.ceil(total.value/size));
    if(page.value>lastPage) {
      page.value=lastPage;
      return await load();
    }
    rows.value=result.data.data;
  } catch(error) {
    if(request===listRequest) loadError.value=message(error);
  } finally {
    if(request===listRequest) loading.value=false;
  }
}
function chooseCategory(id) {
  categoryId.value=id;
  page.value=1;
  void load();
}
function chooseStatus(value) {
  status.value=value;
  page.value=1;
  void load();
}
function changePage(value) {
  page.value=value;
  void load();
}
onMounted(()=>{
  void loadCategories();
  void load();
});
onUnmounted(()=>{listRequest++;});
</script>

<template>
  <section aria-label="商品管理">
    <div class="actions" role="group" aria-label="商品分类">
      <el-button size="small" :type="categoryId===null?'primary':''" :aria-pressed="categoryId===null"
        @click="chooseCategory(null)">全部分类</el-button>
      <el-button v-for="category in roots" :key="category.id" size="small"
        :type="categoryId===category.id?'primary':''" :aria-pressed="categoryId===category.id"
        @click="chooseCategory(category.id)">{{category.name}}</el-button>
      <template v-if="categoryError">
        <span role="alert">{{categoryError}}</span><el-button size="small" @click="loadCategories">重新加载分类</el-button>
      </template>
    </div>
    <div class="actions" role="group" aria-label="商品状态">
      <el-button v-for="[value,label] in states" :key="label" size="small"
        :type="status===value?'primary':''" :aria-pressed="status===value" @click="chooseStatus(value)">{{label}}</el-button>
    </div>
    <p v-if="loading" role="status">正在加载商品…</p>
    <div v-else-if="loadError" class="actions">
      <p role="alert">{{loadError}}</p><el-button size="small" @click="load">重试</el-button>
    </div>
    <el-empty v-else-if="!rows.length" description="暂无符合筛选条件的商品"/>
    <template v-else>
      <p>共 {{total}} 件商品</p>
      <article v-for="item in rows" :key="item.id" class="row">
        <div class="item-info">
          <img v-if="item.cover" :src="item.cover" loading="lazy" :alt="item.title" referrerpolicy="no-referrer">
          <div><strong>{{item.title}}</strong>
          <p>{{item.category_name ?? '未分类'}} · 卖家 {{item.seller_nickname ?? '已注销'}}
            <span v-if="item.seller_status===1">（已封禁）</span><span v-if="item.campus"> · {{item.campus}}</span>
          </p></div>
        </div>
        <div>
          <el-tag :type="item.status===1?'success':'info'">{{item.status===1?'在售':'已售'}}</el-tag>
          <p v-if="item.status===1">标价 {{money.format(item.price)}} · 发布于 {{date(item.published_at)}}</p>
          <p v-else>成交价 {{item.deal_price==null?'未记录':money.format(item.deal_price)}} · 成交于 {{date(item.sold_at)}}</p>
        </div>
      </article>
      <el-pagination v-if="total>size" :current-page="page" :page-size="size" :total="total"
        layout="prev, pager, next" :pager-count="5" @current-change="changePage"/>
    </template>
  </section>
</template>
<style scoped>
.item-info{display:flex;align-items:center;gap:14px;min-width:0}
.item-info img{width:68px;height:68px;object-fit:cover;border-radius:10px}
</style>

<script setup>
import {ref,computed} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import api,{data,message} from './api';
const tabs={categories:'品类',places:'面交地点',words:'敏感词',orders:'订单查询',logs:'操作日志'};
const kind=ref('categories'),rows=ref([]),form=ref({}),page=ref(1),q=ref(''),busy=ref(false);
const readonly=computed(()=>['orders','logs'].includes(kind.value));
function reset(row={}) {
  form.value={id:row.id,name:row.name||'',parent:row.parent_id||0,campus:row.campus||'马尾校区',sort:row.sort_no||0};
}
async function load(key=kind.value,n=1) {
  if(key!==kind.value) q.value='';
  kind.value=key;page.value=n;reset();rows.value=[];busy.value=true;
  try {rows.value=await data(api.get('/admin/manage/'+key,{params:{page:n,q:q.value.trim()}}));}
  catch(e){ElMessage.error(message(e));}finally{busy.value=false;}
}
async function save(row) {
  busy.value=true;
  try {
    if(row) await ElMessageBox.confirm('删除「'+row.name+'」？','确认删除');
    await api.post('/admin/manage/'+kind.value,row?{id:row.id,remove:true}:form.value);
    await load();ElMessage.success('已保存');
  }catch(e){if(!['close','cancel'].includes(e)) ElMessage.error(message(e));}
  finally{busy.value=false;}
}
load();
</script>
<template>
<section class="maintenance">
  <div class="actions"><el-button v-for="(label,key) in tabs" :key="key" :disabled="busy" :type="kind===key?'primary':''" @click="load(key)">{{label}}</el-button></div>
  <form v-if="readonly" class="actions" @submit.prevent="load()">
    <el-input v-model="q" :placeholder="kind==='logs'?'操作、对象或管理员':'订单号、商品或用户编号'" clearable/>
    <el-button native-type="submit" :disabled="busy">查询</el-button>
    <el-button :disabled="busy||page===1" @click="load(kind,page-1)">上一页</el-button>{{page}}
    <el-button :disabled="busy||rows.length<30" @click="load(kind,page+1)">下一页</el-button>
  </form>
  <form v-else class="actions" @submit.prevent="save()">
    <el-input v-model="form.name" :maxlength="kind==='places'?64:32" :placeholder="tabs[kind]+'名称'"/>
    <template v-if="kind==='categories'">
      <select v-model="form.parent" :disabled="!!form.id" aria-label="上级品类"><option :value="0">顶级品类</option>
        <option v-for="r in rows.filter(x=>x.level<3)" :key="r.id" :value="r.id">{{r.name}} #{{r.id}}</option>
      </select><label>排序 <input type="number" v-model.number="form.sort" required></label>
    </template>
    <select v-if="kind==='places'" v-model="form.campus" aria-label="校区"><option>马尾校区</option><option>连江校区</option></select>
    <el-button type="primary" native-type="submit" :disabled="busy||!form.name.trim()">{{form.id?'保存修改':'新增'}}</el-button>
    <el-button v-if="form.id" @click="reset()">取消</el-button>
  </form>
  <el-empty v-if="!busy&&!rows.length" description="暂无记录"/>
  <article v-for="r in rows" :key="r.id">
    <div v-if="kind==='logs'">{{r.created_at}} · {{r.nickname}} #{{r.admin_id}} · {{r.action}} / {{r.target_type}} #{{r.target_id}}
      <p>{{r.before_val||'无'}} → {{r.after_val||'无'}}</p></div>
    <div v-else-if="kind==='orders'">{{r.order_no}} · 商品 #{{r.item_id}} · ¥{{r.deal_price}} · {{({10:'待确认',20:'待面交',30:'已完成',40:'已取消',50:'已关闭'})[r.status]||r.status}}
      <p>买方 #{{r.buyer_id}} · 卖方 #{{r.seller_id}} · {{r.meet_time}} {{r.meet_place}}</p></div>
    <template v-else><span>#{{r.id}} {{r.campus}} {{r.name}} <small v-if="r.level">{{r.level}} 级 · 上级 #{{r.parent_id}} · 排序 {{r.sort_no}}</small></span>
      <div><el-button :disabled="busy" @click="reset(r)">编辑</el-button><el-button :disabled="busy" @click="save(r)">删除</el-button></div></template>
  </article>
</section>
</template>
<style scoped>
.maintenance article{display:flex;align-items:center;justify-content:space-between;gap:12px;border-bottom:1px solid #dae6e2;padding:13px 0;overflow-wrap:anywhere;flex-wrap:wrap}
form{margin:20px 0}.el-input{max-width:250px}select,input{padding:7px;border:1px solid #cad9d2;border-radius:6px}input{width:70px}p,small{color:#596b69}
</style>

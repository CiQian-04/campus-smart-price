<script setup>
import {computed,ref,nextTick} from 'vue';
import {ElCascader} from 'element-plus';
const props=defineProps({form:Object,categories:Array,full:Boolean,step:Number});
const choices=computed(()=>{
  function children(parent,level){
    return props.categories.filter(c=>c.parent_id===parent).map(c=>{
      const nested=level<3?children(c.id,level+1):[];
      return {value:c.id,label:c.name,children:nested.length?nested:undefined};
    });
  }
  return children(0,1);
});
const purchase=computed({
  get(){
    const now=new Date();
    const month=new Date(now.getFullYear(),now.getMonth()-(props.form.usedMonths||0),1);
    return month.getFullYear()+'-'+String(month.getMonth()+1).padStart(2,'0');
  },
  set(value){
    if(!value) return;
    const [year,month]=value.split('-').map(Number),now=new Date();
    props.form.usedMonths=(now.getFullYear()-year)*12+now.getMonth()+1-month;
  }
});
const labels=['','全新','几乎全新','轻微使用痕迹','明显使用痕迹','功能完好但有缺陷'];
const submitted=ref(0),titleTouched=ref(false),container=ref(null);
const titleCount=computed(()=>Array.from(props.form.title?.trim()||'').length);
const errors=computed(()=>{
  const f=props.form, messages={};
  if(!props.full) return messages;
  if(!titleCount.value) messages.title='请填写商品标题';
  else if(titleCount.value<2||titleCount.value>80) messages.title='标题须为 2–80 个字符，首尾空白不计';
  if(!props.categories.some(c=>c.id===f.categoryId)) messages.categoryId='请选择有效的品类';
  if(!labels[f.conditionLvl]) messages.conditionLvl='请选择商品成色';
  if(f.originalPrice==null) messages.originalPrice='请填写商品原价';
  else if(f.originalPrice<0.01||f.originalPrice>99999999.99) messages.originalPrice='原价须在 0.01–99,999,999.99 元之间';
  if(props.step!==1&&f.price==null) messages.price='请填写商品标价';
  else if(props.step!==1&&(f.price<0.01||f.price>99999)) messages.price='标价须在 0.01–99,999 元之间';
  if(f.usedMonths!=null&&(!Number.isInteger(f.usedMonths)||f.usedMonths<0||f.usedMonths>240))
    messages.usedMonths='请填写 0–240 的整数';
  return messages;
});
function error(key){
  return submitted.value===(props.step||-1)||(key==='title'&&titleTouched.value)?errors.value[key]||'':'';
}
async function validate(){
  submitted.value=props.step||-1;
  await nextTick();
  if(!Object.keys(errors.value).length) return true;
  const invalid=container.value?.closest('form')?.querySelector('.is-error');
  invalid?.scrollIntoView({block:'center'});
  invalid?.querySelector('input')?.focus({preventScroll:true});
  return false;
}
defineExpose({validate});
</script>
<template>
  <template v-if="full">
    <el-form-item v-if="step===1" label="标题" required :error="error('title')" class="item-title">
      <el-input v-model="form.title" placeholder="例如：高数教材、台灯" aria-describedby="listing-title-help"
        @blur="titleTouched=true"/>
      <small id="listing-title-help" class="title-help">
        <span v-if="!error('title')">2–80 个字符，首尾空白不计</span>
        <span v-else role="alert">{{error('title')}}</span>
        <span>{{titleCount}} / 80</span>
      </small>
    </el-form-item>
    <el-form-item v-if="step===2" label="描述"><el-input v-model="form.description" :rows="5" placeholder="建议说明使用时长、磨损位置、是否含配件" type="textarea" maxlength="5000"/></el-form-item>
  </template>
  <el-form-item v-if="full&&step===3" label="标价（元）" :error="error('price')" required><el-input-number v-model="form.price" :step=".01" :precision="2"/></el-form-item>
  <div v-show="!full||step===1" ref="container" class="fields" :class="{listing:full}">
    <el-form-item label="品类" :error="error('categoryId')" :required="full"><el-cascader v-if="full" v-model="form.categoryId" :options="choices" :props="{checkStrictly:true,emitPath:false}" filterable/>
      <el-select v-else v-model="form.categoryId"><el-option v-for="c in categories" :key="c.id" :value="c.id" :label="c.label ?? c.name"/></el-select></el-form-item>
    <el-form-item label="成色" :error="error('conditionLvl')" :required="full"><el-select v-model="form.conditionLvl"><el-option v-for="n in 5" :key="n" :value="n" :label="labels[n]"/></el-select></el-form-item>
    <el-form-item label="原价（元）" :error="error('originalPrice')" :required="full"><el-input-number v-model="form.originalPrice" :min="full?undefined:0.01" :step=".01" :precision="2"/></el-form-item>

    <el-form-item v-if="full" label="购入月份（按使用月数换算）"><input v-model="purchase" type="month"></el-form-item>
    <el-form-item label="使用月数" :error="error('usedMonths')"><el-input-number v-model="form.usedMonths" :min="full?undefined:0" :max="full?undefined:240"/></el-form-item>
    <el-form-item label="配件完整度"><el-select v-model="form.accessories"><el-option label="无" :value="0"/><el-option label="部分" :value="1"/><el-option label="齐全" :value="2"/></el-select></el-form-item>
    <el-form-item v-if="full" label="品牌"><el-input v-model="form.brand" maxlength="32"/></el-form-item>
    <el-form-item v-if="full" label="校区"><el-input v-model="form.campus" maxlength="32"/></el-form-item>
    <el-form-item label="在保修期"><el-switch v-model="form.inWarranty"/></el-form-item>
  </div>
</template>

<style scoped>
.title-help{display:flex;align-items:baseline;justify-content:space-between;gap:8px;width:100%;font-size:12px;line-height:1.5;color:#60776a;margin-top:5px}
.title-help span:last-child{flex:none}
.item-title.is-error .title-help{color:#b3342b}
.item-title :deep(.el-form-item__error){display:none}
.listing :deep(.el-form-item__error){position:static;line-height:1.45;color:#b3342b}
</style>

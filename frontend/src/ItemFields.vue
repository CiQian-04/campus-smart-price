<script setup>
const props=defineProps({form:Object,categories:Array,full:Boolean});
const labels=['','全新','几乎全新','轻微使用痕迹','明显使用痕迹','功能完好但有缺陷'];
</script>
<template>
  <template v-if="full">
    <el-form-item label="标题"><el-input v-model="form.title" maxlength="80"/></el-form-item>
    <el-form-item label="描述"><el-input v-model="form.description" type="textarea" maxlength="5000"/></el-form-item>
  </template>
  <div class="fields">
    <el-form-item label="品类"><el-select v-model="form.categoryId"><el-option v-for="c in categories" :key="c.id" :value="c.id" :label="c.label ?? c.name"/></el-select></el-form-item>
    <el-form-item label="成色"><el-select v-model="form.conditionLvl"><el-option v-for="n in 5" :key="n" :value="n" :label="labels[n]"/></el-select></el-form-item>
    <el-form-item label="原价（元）"><el-input-number v-model="form.originalPrice" :min=".01" :step=".01" :precision="2"/></el-form-item>
    <el-form-item v-if="full" label="标价（元）"><el-input-number v-model="form.price" :min=".01" :step=".01" :precision="2"/></el-form-item>
    <el-form-item label="使用月数"><el-input-number v-model="form.usedMonths" :min="0" :max="240"/></el-form-item>
    <el-form-item label="配件完整度"><el-select v-model="form.accessories"><el-option label="无" :value="0"/><el-option label="部分" :value="1"/><el-option label="齐全" :value="2"/></el-select></el-form-item>
    <el-form-item v-if="full" label="品牌"><el-input v-model="form.brand" maxlength="32"/></el-form-item>
    <el-form-item v-if="full" label="校区"><el-input v-model="form.campus" maxlength="32"/></el-form-item>
    <el-form-item label="在保修期"><el-switch v-model="form.inWarranty"/></el-form-item>
  </div>
</template>

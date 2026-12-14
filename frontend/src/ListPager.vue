<script setup>
const props=defineProps({list:Object});
async function changePage(page) {
  await props.list.load(page);
  if(!props.list.loading) window.scrollTo({top:0});
}
</script>
<template>
  <div v-if="!list.loading && !list.error && list.total>list.size" class="pager">
    <el-pagination :current-page="list.page" :page-size="list.size" :total="list.total"
      :pager-count="5" size="small" layout="prev, pager, next" @current-change="changePage"/>
    <small>共 {{list.total}} 条</small>
  </div>
</template>
<style scoped>
.pager{display:flex;align-items:center;justify-content:center;flex-wrap:wrap;gap:12px;margin:20px 0 6px;color:#56695f}
</style>

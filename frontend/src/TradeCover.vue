<script setup>
import {ref,watch} from 'vue';
import {Goods} from '@element-plus/icons-vue';
import api from './api';
const props=defineProps({src:String});
const failed=ref(false),url=ref('');
watch(()=>props.src,async (src,_,cleanup)=>{
  failed.value=false;
  url.value='';
  // Only attach the account token to the local photo endpoint.
  const photo=src?.match(/^\/api\/v1(\/item-photos\/[0-9a-f-]{36})$/i);
  if(!photo){url.value=src;return;}
  const controller=new AbortController();
  let objectUrl;
  cleanup(()=>{
    controller.abort();
    if(objectUrl) URL.revokeObjectURL(objectUrl);
  });
  try{
    const res=await api.get(photo[1],{responseType:'blob',signal:controller.signal});
    if(controller.signal.aborted) return;
    objectUrl=URL.createObjectURL(res.data);
    url.value=objectUrl;
  }catch(e){if(!controller.signal.aborted) failed.value=true;}
},{immediate:true});
</script>
<template>
  <div class="trade-cover" aria-hidden="true">
    <img v-if="url&&!failed" :src="url" alt="" loading="lazy" referrerpolicy="no-referrer" @error="failed=true">
    <Goods v-else/>
  </div>
</template>
<style scoped>
.trade-cover{width:94px;aspect-ratio:1;flex:none;align-self:start;display:grid;place-items:center;border-radius:12px;overflow:hidden;background:#edf4ef;color:#8cac99}
img{width:100%;height:100%;object-fit:cover;min-height:0}
svg{width:37%}
@media(max-width:700px){.trade-cover{width:74px}}
</style>

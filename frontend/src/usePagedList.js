import {onUnmounted,reactive} from 'vue';
import api,{message} from './api';

// Keep the submitted filters stable while navigating across pages.
export function usePagedList(path,size) {
  const list=reactive({rows:[],page:1,size,total:0,loading:false,error:'',load,reset});
  let revision=0, query={};
  function reset() {
    revision++;
    query={};
    Object.assign(list,{rows:[],page:1,total:0,loading:false,error:''});
  }
  async function load(page=list.page,params=query) {
    const request=++revision;
    query={...params};
    list.loading=true;
    list.error='';
    try {
      const response=await api.get(path,{params:{...query,page,size}});
      if(request!==revision) return;
      const total=Number(response.headers['x-total-count']);
      const last=Math.max(1,Math.ceil(total/size));
      if(page>last) return await load(last);
      Object.assign(list,{rows:response.data.data,total,page});
    } catch(error) {
      if(request===revision) list.error=message(error);
    } finally {
      if(request===revision) list.loading=false;
    }
  }
  onUnmounted(reset);
  return list;
}

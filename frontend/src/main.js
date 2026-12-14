import {createApp,defineAsyncComponent} from 'vue';
import {
  ElAutocomplete,ElButton,ElCheckbox,ElDialog,ElEmpty,ElForm,ElFormItem,ElInput,
  ElInputNumber,ElOption,ElPagination,ElProgress,ElRate,ElSelect,ElSwitch,ElTag,
  ElTimeline,ElTimelineItem
} from 'element-plus';
import 'element-plus/dist/index.css';
import './style.css';

const admin=location.pathname.replace(/\/$/,'')==='/admin';
const app=createApp(defineAsyncComponent(admin?()=>import('./AdminApp.vue'):()=>import('./App.vue')));
for(const component of [
  ElAutocomplete,ElButton,ElCheckbox,ElDialog,ElEmpty,ElForm,ElFormItem,ElInput,
  ElInputNumber,ElOption,ElPagination,ElProgress,ElRate,ElSelect,ElSwitch,ElTag,
  ElTimeline,ElTimelineItem
]) app.component(component.name,component);
app.mount('#app');

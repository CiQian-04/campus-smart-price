<script setup>
import {onMounted,onUnmounted,reactive,ref} from 'vue';
import {ElMessage} from 'element-plus';
import api,{clearSession,data,message,setSession} from './api';
import Admin from './Admin.vue';

const credentials=reactive({studentNo:'',password:''});
const me=ref(null),loading=ref(false),checking=ref(true);
async function identify(){
  try {
    const user=await data(api.get('/users/me'));
    if(user.role!==1){me.value=null;ElMessage.error('该账号没有管理员权限');return;}
    me.value=user;
  } catch { me.value=null; }
  finally {checking.value=false;}
}
async function login(){
  if(loading.value)return;
  loading.value=true;
  try {
    setSession(await data(api.post('/auth/login',credentials)));
    credentials.password='';
    checking.value=true;
    await identify();
  } catch(error){ElMessage.error(message(error));}
  finally {loading.value=false;}
}
async function logout(){
  try{await api.post('/auth/logout');}catch{}
  clearSession();me.value=null;
}
function expired(){me.value=null;checking.value=false;}
onMounted(()=>{
  window.addEventListener('session-expired',expired);
  if(localStorage.getItem('token')) void identify();
  else checking.value=false;
});
onUnmounted(()=>window.removeEventListener('session-expired',expired));
</script>

<template>
  <div class="admin-shell">
    <header class="admin-topbar"><a class="admin-brand" href="/">拾集 · 管理控制台</a>
      <div v-if="me" class="admin-account"><span>{{me.nickname}} · 管理员</span><el-button text @click="logout">退出</el-button></div>
    </header>
    <main class="admin-main">
      <div v-if="checking" class="admin-login panel" role="status">正在验证管理员身份…</div>
      <section v-else-if="!me" class="admin-login panel">
        <div class="admin-login-mark">拾</div><h1>管理员登录</h1>
        <p>请使用已授予管理员权限的校园账号登录。</p>
        <el-form label-position="top" @submit.prevent="login">
          <el-form-item label="学号"><el-input v-model="credentials.studentNo" autocomplete="username" /></el-form-item>
          <el-form-item label="密码"><el-input v-model="credentials.password" type="password" show-password autocomplete="current-password" @keyup.enter="login" /></el-form-item>
          <el-button class="admin-login-submit" type="primary" :loading="loading" @click="login">登录管理后台</el-button>
        </el-form>
        <a href="/">返回校园集市</a>
      </section>
      <template v-else>
        <div class="admin-heading"><div><small>ADMINISTRATION</small><h1>管理控制台</h1><p>审核校园交易、维护社区秩序并查看定价质量。</p></div></div>
        <Admin :me="me" />
      </template>
    </main>
  </div>
</template>

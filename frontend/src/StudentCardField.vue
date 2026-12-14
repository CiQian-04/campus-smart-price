<script setup>
import {onUnmounted,ref,useId,watch} from 'vue';
import {prepareJpeg} from './images';

const name=defineModel('name',{type:String,default:''});
const photo=defineModel('photo',{type:Blob,default:null});
const camera=ref(null), picker=ref(null), preview=ref(''), error=ref(''), busy=ref(false);
const hintId=useId();
let selection=0;

watch(photo,selected=>{
  if(preview.value) URL.revokeObjectURL(preview.value);
  preview.value=selected?URL.createObjectURL(selected):'';
});
onUnmounted(()=>{
  selection++;
  if(preview.value) URL.revokeObjectURL(preview.value);
});

async function select(event) {
  const input=event.currentTarget;
  const file=input.files?.[0];
  input.value='';
  if(!file) return;
  const current=++selection;
  error.value='';
  busy.value=true;
  try {
    const encoded=await prepareJpeg(file);
    if(current===selection) photo.value=encoded;
  } catch (failure) {
    if(current===selection) error.value=failure.message;
  } finally {
    if(current===selection) busy.value=false;
  }
}

function remove() {
  selection++;
  busy.value=false;
  error.value='';
  photo.value=null;
}
</script>

<template>
  <div class="student-card-fields">
    <el-form-item label="学生证姓名">
      <el-input v-model="name" maxlength="32" autocomplete="name" placeholder="填写学生证上的姓名"/>
    </el-form-item>
    <div class="student-card-label">学生证照片</div>
    <p :id="hintId" class="register-hint">拍摄有姓名和学号的一面，确保文字清晰。照片仅供校园认证审核使用。</p>
    <input ref="camera" type="file" accept="image/*" capture="environment" hidden @change="select">
    <input ref="picker" type="file" accept="image/*" hidden @change="select">
    <div class="actions">
      <el-button :disabled="busy" :aria-describedby="hintId" @click="camera.click()">拍摄学生证</el-button>
      <el-button :disabled="busy" :aria-describedby="hintId" @click="picker.click()">选择照片</el-button>
      <el-button v-if="preview" text @click="remove">移除照片</el-button>
    </div>
    <p v-if="busy" role="status">正在处理照片…</p>
    <p v-if="error" class="student-card-error" role="alert">{{error}}</p>
    <img v-if="preview" :src="preview" alt="待上传的学生证照片预览" class="student-card-preview">
  </div>
</template>

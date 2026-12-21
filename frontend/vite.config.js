import {defineConfig} from 'vite';
import vue from '@vitejs/plugin-vue';
export default defineConfig({
  plugins:[vue()],
  server:{host:true,port:5173,proxy:{'/ws/chat':{target:process.env.VITE_API_TARGET||'http://localhost:8080',ws:true},'/api':{target:process.env.VITE_API_TARGET||'http://localhost:8080',changeOrigin:true}}}
});

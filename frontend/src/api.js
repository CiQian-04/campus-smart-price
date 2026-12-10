import axios from 'axios';

const api = axios.create({baseURL:'/api/v1'});
let renewal;
export const message = error => error.response?.data?.message ?? error.message ?? '请求失败';
export const data = request => request.then(response => response.data.data);
export function setSession(session) {
  localStorage.setItem('token',session.accessToken ?? session.token);
  localStorage.setItem('refreshToken',session.refreshToken);
}
export function clearSession() {
  localStorage.removeItem('token');
  localStorage.removeItem('refreshToken');
}
api.interceptors.request.use(config => {
  const token=localStorage.getItem('token');
  if(token) config.headers.Authorization='Bearer '+token;
  return config;
});
api.interceptors.response.use(response => response,async error => {
  const request=error.config;
  if(error.response?.status!==401 || !request || request.url==='/auth/login') throw error;
  const refreshToken=localStorage.getItem('refreshToken');
  if(refreshToken && !request.retried && request.url!=='/auth/logout') {
    request.retried=true;
    try {
      renewal ??= data(axios.post('/api/v1/auth/refresh',{refreshToken}))
        .then(setSession).finally(()=>{renewal=null});
      await renewal;
      return api(request);
    } catch { /* Session expired or revoked. */ }
  }
  clearSession();
  window.dispatchEvent(new Event('session-expired'));
  throw error;
});
export default api;

import axios from 'axios';

const api = axios.create({baseURL:'/api/v1'});
const adminPage=location.pathname.replace(/\/$/,'')==='/admin';
const storage=adminPage?sessionStorage:localStorage;
const tokenKey=adminPage?'admin.access':'token';
const refreshKey=adminPage?'admin.refresh':'refreshToken';
export const chatToken=()=>storage.getItem(tokenKey);
export const hasSession=()=>Boolean(storage.getItem(tokenKey));
let renewal;
export const message = error => error.response?.data?.message ?? error.message ?? '请求失败';
export const data = request => request.then(response => response.data.data);
export function setSession(session) {
  storage.setItem(tokenKey,session.accessToken ?? session.token);
  storage.setItem(refreshKey,session.refreshToken);
}
export function clearSession() {
  storage.removeItem(tokenKey);
  storage.removeItem(refreshKey);
}
api.interceptors.request.use(config => {
  const token=storage.getItem(tokenKey);
  if(token) config.headers.Authorization='Bearer '+token;
  return config;
});
api.interceptors.response.use(response => response,async error => {
  const request=error.config;
  if(!request || request.url==='/auth/login') throw error;
  const denied=adminPage && error.response?.status===403 && error.response.data?.code===60001;
  if(error.response?.status!==401 && !denied) throw error;
  const token=storage.getItem(tokenKey);
  if(!token || request.headers.Authorization!=='Bearer '+token) throw error;
  const refreshToken=storage.getItem(refreshKey);
  if(!denied && refreshToken && !request.retried && request.url!=='/auth/logout') {
    request.retried=true;
    try {
      if(renewal?.key!==refreshToken) {
        const promise=data(axios.post('/api/v1/auth/refresh',{refreshToken}))
          .then(session=>{
            if(storage.getItem(refreshKey)!==refreshToken) return null;
            setSession(session);
            return session.accessToken??session.token;
          }).finally(()=>{if(renewal?.key===refreshToken) renewal=null});
        renewal={key:refreshToken,promise};
      }
      const refreshed=await renewal.promise;
      if(!refreshed || storage.getItem(tokenKey)!==refreshed) throw error;
      return api(request);
    } catch(refreshError) {
      if(storage.getItem(tokenKey)!==token || ![400,401,403].includes(refreshError.response?.status)) throw refreshError;
    }
  }
  clearSession();
  window.dispatchEvent(new Event('session-expired'));
  throw error;
});
export default api;

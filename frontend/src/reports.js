// Quote every cell and neutralize spreadsheet formulas in text fields.
function cell(value) {
  let text=String(value??'');
  if(typeof value==='string' && /^\s*[=+@-]/.test(text)) text="'"+text;
  return '"'+text.replaceAll('"','""')+'"';
}
export function saveReport(name,headers,rows) {
  const content=[headers,...rows].map(row=>row.map(cell).join(',')).join('\r\n');
  const url=URL.createObjectURL(new Blob(['\uFEFF',content],{type:'text/csv;charset=utf-8'}));
  const link=document.createElement('a');
  link.href=url;
  link.download=name+'-'+new Date().toISOString().slice(0,10)+'.csv';
  link.click();
  setTimeout(()=>URL.revokeObjectURL(url),1000);
}

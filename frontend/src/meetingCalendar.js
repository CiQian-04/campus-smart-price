// The order stores a Beijing wall-clock time, independent of the device time zone.
export function meetingTime(value) {
  const wall=String(value??'').replace(' ','T');
  if(!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2})?$/.test(wall)) return NaN;
  return Date.parse(wall+'+08:00');
}

export function canExport(order) {
  return order.status===20&&!order.case_id&&!order.cancel_requested_by&&meetingTime(order.meet_time)>Date.now();
}

const stamp=ms=>new Date(ms).toISOString().replace(/[-:]/g,'').slice(0,15)+'Z';
const escapeText=value=>String(value??'').replace(/([\\;,])/g,'\\$1').replace(/\r\n?|\n/g,'\\n');
const encoder=new TextEncoder();
function fold(line) {
  let result='',size=0;
  for(const character of line){
    const bytes=encoder.encode(character).length;
    if(size+bytes>75){result+='\r\n ';size=1;}
    result+=character;
    size+=bytes;
  }
  return result;
}

export function calendarText(order,title) {
  const start=meetingTime(order.meet_time);
  return [
    'BEGIN:VCALENDAR','VERSION:2.0','PRODID:-//Campus Trade//Meetings//ZH',
    'BEGIN:VEVENT','UID:meeting-'+order.order_no+'@campus-trade.local',
    'DTSTAMP:'+stamp(Date.now()),'DTSTART:'+stamp(start),'DURATION:PT30M',
    'SUMMARY:'+escapeText('校园面交 · '+title),'LOCATION:'+escapeText(order.meet_place),
    'DESCRIPTION:请在拾集的「我的订单」中核对最新状态。','CLASS:PRIVATE',
    'BEGIN:VALARM','ACTION:DISPLAY','DESCRIPTION:校园面交提醒','TRIGGER:-PT30M','END:VALARM',
    'END:VEVENT','END:VCALENDAR',''
  ].map(fold).join('\r\n');
}

export function downloadCalendar(order,title) {
  const file=new Blob([calendarText(order,title)],{type:'text/calendar;charset=utf-8'});
  const link=document.createElement('a');
  link.href=URL.createObjectURL(file);
  link.download='校园面交-'+order.id+'.ics';
  link.click();
  setTimeout(()=>URL.revokeObjectURL(link.href),30000);
}

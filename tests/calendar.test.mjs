import test from 'node:test';
import assert from 'node:assert/strict';
import {calendarText,canExport,meetingTime} from '../frontend/src/meetingCalendar.js';

const order={order_no:'unit-test',meet_time:'2099-01-01T01:30:00',status:20,meet_place:'马尾校区 · 学生服务中心'};

test('Beijing meeting crosses UTC midnight and has a 30 minute reminder',()=>{
  const text=calendarText(order,'高数教材');
  assert.ok(text.includes('DTSTART:20981231T173000Z\r\n'));
  assert.ok(text.includes('TRIGGER:-PT30M\r\n'));
  assert.ok(text.includes('LOCATION:'+order.meet_place+'\r\n'));
  assert.equal(meetingTime('2099-01-01 01:30'),meetingTime(order.meet_time));
});

test('only future confirmed meetings without dispute or cancellation are exportable',()=>{
  assert.ok(canExport(order));
  for(const override of [{status:10},{status:30},{status:40},{status:50},{case_id:3},{cancel_requested_by:4},
                         {meet_time:null},{meet_time:'2000-01-01 00:00'}]){
    assert.equal(canExport({...order,...override}),false);
  }
});

test('multibyte calendar lines are folded and user text stays inside its field',()=>{
  const title='书📖'.repeat(35)+',;\r\nEND:VEVENT';
  const text=calendarText(order,title);
  assert.equal(text.split('\r\n').filter(line=>line==='END:VEVENT').length,1);
  assert.ok(text.split('\r\n').every(line=>Buffer.byteLength(line)<=75));
  assert.ok(text.replaceAll('\r\n ','').includes('书📖'.repeat(35)+'\\,\\;\\nEND:VEVENT'));
});

"""Exercise the local one-minute order sweep against temporary users and orders."""
import time
import datetime
import smoke as s
def run():
    seller=s.register("S","qq.com")
    buyer=s.register("B","163.com")
    uid=seller["userId"]
    ids=[]
    for n in range(3):
        item=int(s.sql(f"INSERT INTO t_item(seller_id,category_id,title,campus,original_price,price,condition_lvl,status) VALUES({uid},2,'{s.TAG}timeout','马尾校区',200,125,2,1); SELECT LAST_INSERT_ID()"))
        tomorrow=datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8)))+datetime.timedelta(minutes=20 if n==2 else 1500)
        oid=s.request('/orders',token=buyer,payload=dict(itemId=item,meetPlace="test",meetTime=tomorrow.strftime("%Y-%m-%dT%H:%M")))["id"]
        ids.append(oid)
        s.request(f'/orders/{oid}/confirm',token=seller,payload={})
        if n==0:
            s.sql(f"UPDATE t_order SET meet_time=UTC_TIMESTAMP()-INTERVAL 2 DAY WHERE id={oid}")
        elif n==1:
            s.request(f'/orders/{oid}/cancel',token=seller,payload={})
            s.sql(f"UPDATE t_order_log SET created_at=NOW()-INTERVAL 26 HOUR WHERE order_id={oid} AND event_type='cancel_requested'")
    for n in range(19):
        if all(s.request(f'/orders/{i}',token=buyer)['case_id'] for i in ids[:2]) and s.sql(f"SELECT COUNT(*) FROM t_notice WHERE target='meeting' AND order_id={ids[2]}")=="2": break
        time.sleep(4)
    else: raise ValueError("missing notice or case")
    print('both escalations and reminder PASS')
if __name__ == "__main__":
    try:
        run()
    finally:
        s.cleanup()

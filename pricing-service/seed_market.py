"""Populate only the project's local Compose demo database. Run once, after demo training."""
import json
import os
import random
import secrets
import subprocess
import time
import urllib.request
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

from demo_data import CAMPUSES, CATALOG, simulate_price

ROOT = Path(__file__).resolve().parents[1]
PREFIX = "campusdemo2"
NAMES = ("演示卖家小林", "演示卖家小陈", "演示买家小周", "演示买家小吴")
PLACES = ("学生服务中心", "快递站", "食堂正门")
ZONE = ZoneInfo("Asia/Shanghai")


def sql(statement):
    return subprocess.run([
        "docker","compose","exec","-T","mysql","sh","-c",
        'MYSQL_PWD="$MYSQL_PASSWORD" mysql --default-character-set=utf8mb4 -N -B -u"$MYSQL_USER" "$MYSQL_DATABASE"'
    ], cwd=ROOT, input=statement.encode(), stdout=subprocess.PIPE, check=True).stdout.decode().strip()


def literal(value):
    # UTF-8 hex literals also handle quotes and backslashes inside JSON snapshots.
    if not isinstance(value,str):
        value=json.dumps(value,ensure_ascii=False,allow_nan=False)
    return "CONVERT(X'"+value.encode().hex()+"' USING utf8mb4)"


def inventory(now):
    rng=random.Random(4182)
    # Three prior sales of each kind and one distinct active listing per kind.
    history=[(c,n) for c in CATALOG for n in range(4)]*3
    rng.shuffle(history)
    active=[(c,n) for n in range(4) for c in CATALOG]
    for i,(category,index) in enumerate(history+active):
        sold=i<len(history)
        campus=(i%2 if sold else (category+index)%2)
        title,desc,retail=CATALOG[category][index]
        photo=f"/demo-goods/{category}-{index+1}.jpg"
        if not (ROOT/"frontend/public"/photo[1:]).is_file():
            raise FileNotFoundError(photo)
        if sold:
            finished=now-7200-int((len(history)-1-i)*.47*86400)-rng.randint(60,3600)
            published=finished-rng.randint(4,31)*3600
            grade=rng.choice([1,2,2,3,3,4])
            original=round(retail*rng.uniform(.8,1.18),2)
        else:
            finished=None
            published=now-60*(i-len(history)+1)
            grade=(2,3,1,2,3)[(category+index)%5]
            original=retail
        months=0 if grade==1 else rng.randint(1,6 if grade==2 else 12)
        row=dict(category_id=category,condition_lvl=grade,original_price=original,used_months=months,
                 accessories=2,in_warranty=category==2 and months<6,brand="",title=title,description=desc,
                 campus=CAMPUSES[campus],has_photo=True,publish_month=datetime.fromtimestamp(published,ZONE).month)
        price=simulate_price(rng,row,row["publish_month"])
        yield row,price,photo,published,finished,campus


def statements(items,quotes,password):
    import bcrypt
    yield "START TRANSACTION;"
    for i,name in enumerate(NAMES):
        hashed=bcrypt.hashpw(password,bcrypt.gensalt(rounds=10,prefix=b"2a")).decode()
        account=PREFIX+str(i)
        yield f"""
          INSERT INTO t_user(student_no,password,nickname,campus_email,campus,auth_status,created_at)
          VALUES('{account}','{hashed}','{name}','{account}@example.invalid','{CAMPUSES[i%2]}',2,NOW()-INTERVAL 45 DAY);
          SET @u{i}=LAST_INSERT_ID();"""
    for i,((r,price,url,pub,done,side),quote) in enumerate(zip(items,quotes,strict=True)):
        seller,buyer=f"@u{side}",f"@u{side+2}"
        key=f"{PREFIX}-{i:03}"
        grade,category=r["condition_lvl"],r["category_id"]
        desc=r["description"]+"（校园演示商品，图片为 AI 示意图）"
        pubsql=f"FROM_UNIXTIME({pub})"
        version=literal(quote["model_version"])
        features={**r,"sample_source":"synthetic","sample_id":key,"model_features":quote["model_features"]}
        result={k:v for k,v in quote.items() if k not in ("model_features","model_audit")}
        low,mid,high=(quote[k] for k in ("p10","p50","p90"))
        yield f"""
          INSERT INTO t_item(seller_id,category_id,title,description,original_price,price,condition_lvl,
                 used_months,campus,status,published_at,created_at,updated_at,accessories,in_warranty)
          VALUES({seller},{category},{literal(r['title'])},{literal(desc)},{r['original_price']},{price},{grade},
                 {r['used_months']},{literal(r['campus'])},{3 if done else 1},{pubsql},{pubsql},
                 FROM_UNIXTIME({done or pub}),2,{int(r['in_warranty'])});
          SET @item=LAST_INSERT_ID();
          INSERT INTO t_item_image(item_id,url,sort_no) VALUES(@item,'{url}',0);
          INSERT INTO t_price_quote(item_id,user_id,feature_json,p10,p50,p90,source,model_version,created_at,result_json,feature_version)
          VALUES(@item,{seller},{literal(features)},{low},{mid},{high},'model',{version},{pubsql},
                 {literal(result)},{literal(quote['feature_version'])});
          SET @quote=LAST_INSERT_ID();"""
        if not done:
            continue
        place=r["campus"]+" · "+PLACES[i%3]
        snapshot=dict(title=r["title"],price=price,condition_lvl=grade,cover=url,sample_source="synthetic")
        # meet_time is stored as Beijing wall time, unlike database-generated timestamps.
        meeting=datetime.fromtimestamp(done,ZONE).strftime("%Y-%m-%d %H:%M:%S")
        yield f"""
          INSERT INTO t_order_request(buyer_id,request_id) VALUES({buyer},'{key}');
          INSERT INTO t_order(order_no,item_id,buyer_id,seller_id,item_snapshot,deal_price,meet_place,meet_time,status,
                              created_at,updated_at,request_id,finished_at,price_quote_id)
          VALUES('{key}',@item,{buyer},{seller},{literal(snapshot)},{price},{literal(place)},'{meeting}',30,
                 FROM_UNIXTIME({pub+3600}),FROM_UNIXTIME({done}),'{key}',FROM_UNIXTIME({done}),@quote);
          SET @ord=LAST_INSERT_ID();
          INSERT INTO t_order_log(order_id,from_status,to_status,operator_id,event_type,created_at) VALUES
             (@ord,0,10,{buyer},'create',FROM_UNIXTIME({pub+3600})),
             (@ord,10,20,{seller},'confirm',FROM_UNIXTIME({pub+5400})),
             (@ord,20,30,{buyer},'finish',FROM_UNIXTIME({done}));
          INSERT INTO t_price_feedback(quote_id,order_id,quote_price,deal_price,deviation,category_id,created_at,
                                       in_interval,model_version,feedback_state,quote_source)
          VALUES(@quote,@ord,{mid},{price},({price}-{mid})/{mid},{category},FROM_UNIXTIME({done}),
                 {low}<={price} AND {price}<={high},{version},'synthetic','model');
          UPDATE t_user SET deal_count=deal_count+1,credit_score=LEAST(120,credit_score+1) WHERE id IN({buyer},{seller});
          INSERT INTO t_credit_log(user_id,change_val,after_val,reason,biz_type,biz_id,created_at)
          SELECT id,1,credit_score,'模拟交易完成','deal',@ord,FROM_UNIXTIME({done}) FROM t_user WHERE id IN({buyer},{seller});"""
    audit={"summary":quotes[0]["metrics"],"trainingAudit":quotes[0]["model_audit"],"demoModel":True}
    yield f"""INSERT INTO t_model_version(version,sample_size,metrics)
        VALUES({literal(quotes[0]['model_version'])},{int(quotes[0]['sample_size'])},{literal(audit)})
        ON DUPLICATE KEY UPDATE version=version;
        COMMIT;"""


def main():
    accounts=",".join(f"'{PREFIX}{i}'" for i in range(len(NAMES)))
    if sql(f"SELECT COUNT(*) FROM t_user WHERE student_no IN ({accounts});")!="0":
        print("Demo account namespace already present. No data changed.")
        return
    if sql("SELECT GROUP_CONCAT(name ORDER BY id) FROM t_category WHERE id BETWEEN 1 AND 5;")!="教材,数码,生活用品,运动户外,家具":
        raise SystemExit("Unexpected local category mapping.")
    items=list(inventory(int(time.time())))
    req=urllib.request.Request("http://127.0.0.1:8001/predict/batch",
        data=json.dumps([item[0] for item in items]).encode(),headers={"Content-Type":"application/json"})
    with urllib.request.urlopen(req,timeout=60) as response:
        quotes=json.load(response)
    if not all(q.get("demoModel") and q["source"]=="model" for q in quotes):
        raise SystemExit("Start the local demo model before seeding.")
    password=(os.getenv("CAMPUS_DEMO_PASSWORD") or secrets.token_urlsafe(24)).encode()
    if not 8<=len(password)<=72:
        raise SystemExit("Invalid demo password length")
    sql("\n".join(statements(items,quotes,password)))
    for category in CATALOG:
        subprocess.run(["docker","compose","exec","-T","redis","redis-cli","SET",
                        f"price:market:revision:{category}",secrets.token_hex(16),"EX","7200"],
                       cwd=ROOT,check=True,stdout=subprocess.DEVNULL)
    print("Inserted 20 listings and 60 synthetic sales with images, quotes and feedback.")


if __name__=="__main__":
    main()

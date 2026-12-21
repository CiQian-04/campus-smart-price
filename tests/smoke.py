import concurrent.futures
import datetime
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zlib

BASE = os.environ.get("CAMPUS_SMOKE_URL", "http://127.0.0.1:5173")
if urllib.parse.urlparse(BASE).hostname not in {"127.0.0.1", "localhost", "::1"}:
    sys.exit("Use a local application connected to this project's Compose MySQL.")
PROJECT = Path(__file__).resolve().parents[1]
TAG = "Q" + uuid.uuid4().hex[:10]
PASSWORD = uuid.uuid4().hex + 'a9'
SESSIONS = []
CATEGORY = None
CATEGORY_CHILD = None
MEETING = TAG
RESULTS = []

def sql(statement):
    result = subprocess.run([
        "docker", "compose", "exec", "-T", "mysql", "sh", "-c",
        'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" --default-character-set=utf8mb4 -N -B "$MYSQL_DATABASE" -e "$1"',
        "campus-smoke", statement
    ], cwd=PROJECT, capture_output=True, check=True)
    return result.stdout.decode("utf-8").strip()

def request(path, status=200, *, payload=None, token=None, method=None, multipart=None, binary=False, total=None, more=None, error_text=None):
    headers = {}
    if token:
        headers["Authorization"] = "Bearer " + token["accessToken"]
    if multipart is not None:
        boundary = "qa-" + TAG
        body = bytearray()
        for name, value, filename, mime in multipart:
            attach = f'; filename="{filename}"' if filename else ""
            body.extend(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"{attach}\r\nContent-Type: {mime}\r\n\r\n'.encode())
            body.extend(value)
            body.extend(b"\r\n")
        body.extend(f"--{boundary}--\r\n".encode())
        headers["Content-Type"] = "multipart/form-data; boundary=" + boundary
    elif payload is not None:
        body = json.dumps(payload).encode()
        headers["Content-Type"] = "application/json"
    else:
        body = None
    req = urllib.request.Request(BASE + "/api/v1" + path, data=body, method=method, headers=headers)
    try:
        res = urllib.request.urlopen(req, timeout=10)
    except urllib.error.HTTPError as err:
        res = err
    with res:
        code, body, response_headers = res.status, res.read(), res.headers
    expected = (status,) if isinstance(status, int) else status
    assert code in expected, f"{path}: HTTP {code}, expected {expected}, {body[:700]!r}"
    if total is not None:
        assert response_headers.get("X-Total-Count") == str(total), (path, response_headers.get("X-Total-Count"), total)
    if more is not None:
        assert response_headers.get("X-Has-More") == str(more).lower(), (path, response_headers.get("X-Has-More"), more)
    if binary and code == 200:
        assert response_headers.get_content_type() == "image/jpeg" and body.startswith(b"\xff\xd8"), path
        return body
    obj = json.loads(body)
    assert obj["traceId"] and obj["success"] == (code < 300), (path, obj)
    if code >= 400:
        assert obj["code"], path
        if error_text:
            assert error_text in obj["message"], (path, obj["message"])
        return code, obj["code"]
    return obj["data"]

def chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

PNG = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">2I5B", 16, 16, 8, 2, 0, 0, 0))
       + chunk(b"IDAT", zlib.compress((b"\x00" + b"\x58\xb1\x92" * 16) * 16)) + chunk(b"IEND", b""))
PHOTO = ("photo", PNG, "fixture.png", "image/png")

def register(suffix, provider, card=False):
    account = dict(studentNo=TAG + suffix, password=PASSWORD, nickname="Test" + suffix, email=f"{TAG}{suffix}@{provider}")
    if card:
        fields = [("account", json.dumps(account).encode(), None, "application/json"),
                  ("realName", b"Test Student", None, "text/plain"), PHOTO]
        assert request("/auth/register", multipart=fields)["verificationSubmitted"]
    else:
        request("/auth/register", payload=account)
    assert request("/auth/register", 409, payload=account) == (409, 20001)
    return login(suffix)

def login(suffix):
    session = request("/auth/login", payload=dict(studentNo=TAG + suffix, password=PASSWORD))
    SESSIONS.append(session)
    return session

def record_check(label, test):
    try:
        test()
        print("PASS", label, flush=True)
    except AssertionError as error:
        RESULTS.append(label)
        print("FAIL", label, str(error), flush=True)

def cleanup():
    for session in SESSIONS:
        try:
            request("/auth/logout", (200, 401), token=session, method="POST")
        except Exception as error:
            print("Logout cleanup:", str(error))
    owned = f"SELECT id FROM t_user WHERE student_no IN ('{TAG}S','{TAG}A','{TAG}B','{TAG}C')"
    items = f"SELECT id FROM t_item WHERE seller_id IN ({owned})"
    orders = f"SELECT id FROM t_order WHERE item_id IN ({items})"
    conversations = f"SELECT id FROM t_conversation WHERE item_id IN ({items})"
    sql(f"""
        START TRANSACTION;
        DELETE FROM t_notice WHERE user_id IN ({owned});
        DELETE FROM t_saved_item WHERE user_id IN ({owned}) OR item_id IN ({items});
        DELETE FROM t_order_case WHERE order_id IN ({orders});
        DELETE FROM t_message WHERE conversation_id IN ({conversations});
        DELETE FROM t_conversation WHERE item_id IN ({items});
        DELETE FROM t_report WHERE reporter_id IN ({owned});
        DELETE FROM t_review WHERE order_id IN ({orders});
        DELETE FROM t_price_feedback WHERE order_id IN ({orders});
        DELETE FROM t_order_conflict WHERE item_id IN ({items});
        DELETE FROM t_order_log WHERE order_id IN ({orders});
        DELETE FROM t_order WHERE item_id IN ({items});
        DELETE FROM t_order_request WHERE buyer_id IN ({owned});
        DELETE FROM t_price_candidate WHERE item_id IN ({items});
        DELETE FROM t_price_change WHERE item_id IN ({items});
        DELETE FROM t_profile_extra WHERE user_id IN ({owned});
        DELETE FROM t_block_word WHERE name='{TAG}';
        DELETE FROM t_item_image WHERE item_id IN ({items});
        DELETE FROM t_item_photo WHERE owner_id IN ({owned});
        DELETE FROM t_price_quote WHERE user_id IN ({owned});
        DELETE FROM t_item WHERE seller_id IN ({owned});
        DELETE FROM t_meet_place WHERE name='{MEETING}';
        DELETE FROM t_admin_log WHERE admin_id IN ({owned});
        DELETE FROM t_user_auth WHERE user_id IN ({owned});
        DELETE FROM t_credit_log WHERE user_id IN ({owned});
        DELETE FROM t_user WHERE student_no IN ('{TAG}S','{TAG}A','{TAG}B','{TAG}C');
        {f'DELETE FROM t_category WHERE id={CATEGORY_CHILD};' if CATEGORY_CHILD else ''}
        {f'DELETE FROM t_category WHERE id={CATEGORY};' if CATEGORY else ''}
        COMMIT;
    """)

def run():
    global CATEGORY, CATEGORY_CHILD
    assert request("/health/ready")["status"] == "ready"
    campuses = ("马尾校区", "连江校区")
    places = request("/meet-places")
    assert all(p["campus"] in campuses and p["address"]==f"{p['campus']} · {p['name']}" for p in places)
    for campus in campuses:
        counts=[p["use_count"] for p in places if p["campus"]==campus]
        assert counts==sorted(counts,reverse=True)
    preferred = request("/meet-places?" + urllib.parse.urlencode({"campus": "连江校区", "buyerCampus": "马尾校区"}))
    assert [p["campus"] for p in preferred[:3]] == ["连江校区"] * 3
    print("PASS meet-place choices and campus preference")
    CATEGORY = int(sql(f"INSERT INTO t_category(parent_id,name,level,sort_no) VALUES(0,'{TAG}',1,99); SELECT LAST_INSERT_ID()"))
    CATEGORY_CHILD = int(sql(f"INSERT INTO t_category(parent_id,name,level,sort_no) VALUES({CATEGORY},'{TAG}child',2,99); SELECT LAST_INSERT_ID()"))
    sql(f"INSERT INTO t_meet_place(name,campus,use_count) VALUES('{MEETING}','QA',0)")
    admin = register("A", "gmail.com")
    sql(f"UPDATE t_user SET role=1 WHERE id={admin['userId']}")
    seller = register("S", "qq.com", True)
    buyer = register("B", "163.com")
    second = register("C", "gmail.com")
    request("/admin/manage/logs",403,token=buyer)
    word = request("/admin/manage/words",token=admin,payload=dict(name=TAG))
    assert any(r["name"]==TAG for r in request("/admin/manage/words",token=admin))
    request("/admin/manage/words",token=admin,payload=dict(id=word,remove=True))
    assert request("/admin/manage/logs?q=words",token=admin)[0]["before_val"]
    request("/admin/manage/categories",400,token=admin,payload=dict(id=CATEGORY,remove=True))
    assert "contact" not in request(f"/users/{buyer['userId']}/public")
    print("PASS maintenance permissions, audit snapshots and public profile")
    request("/users/me/avatar",token=second,multipart=[PHOTO])
    request(f"/users/{second['userId']}/avatar",binary=True)
    request("/users/me/overview",401)
    profile = dict(nickname="  校园同学  ", campus="连江校区")
    request("/users/me/profile",401,method="PUT",payload=profile)
    for invalid in (dict(nickname="a"),dict(nickname="a"*13),dict(campus="东校区")):
        request("/users/me/profile",400,method="PUT",token=second,payload={**profile,**invalid})
    request("/users/me/profile",method="PUT",token=second,payload={**profile,"role":1,"auth_status":2})
    saved = request("/users/me",token=second)
    assert (saved["nickname"],saved["campus"],saved["role"],saved["auth_status"]) == ("校园同学","连江校区",0,0)
    assert request("/users/me",token=buyer)["nickname"]=="TestB"
    request("/users/me/profile",method="PUT",token=second,payload=dict(nickname="TestC",campus=""))
    assert not request("/users/me",token=second)["campus"]
    print("PASS profile editing, validation, ownership and protected fields")
    assert request("/admin/dashboard", 403, token=buyer) == (403, 60001)
    for path in ("/admin/evaluation", "/admin/reports/export/users",
                 "/admin/reports/export/orders", "/admin/reports/export/quality"):
        request(path, 401)
        request(path, 403, token=buyer)
        report = request(path, token=admin)
        if path.endswith("/users"):
            assert any(row["id"] == buyer["userId"] for row in report)
            assert all(set(row) <= {"id","role","auth_status","status","credit_score","deal_count","created_at"} for row in report)
        elif path.endswith("/evaluation"):
            assert report["categories"] and isinstance(report["deals"], list)
            if report["model"] and report["model"].get("curve"):
                curve = report["model"]["curve"]
                assert 1 <= curve["best"] <= len(curve["loss"])
    print("PASS evaluation and report access, user export fields")
    request("/admin/dashboard", 401)
    request("/admin/dashboard?days=8", 400, token=admin)
    request("/admin/items", 401)
    assert request("/admin/items", 403, token=buyer) == (403, 60001)
    request("/admin/order-conflicts", 401)
    assert request("/admin/order-conflicts", 403, token=buyer) == (403, 60001)
    application = next(a for a in request("/admin/verifications", token=admin) if a["user_id"] == seller["userId"])
    card = f"/admin/verifications/{application['id']}/photo"
    request(card, 403, token=buyer, binary=True)
    request(card, token=admin, binary=True)
    fields = dict(categoryId=CATEGORY, title=TAG, description="QA fixture", price=99999,
                  originalPrice=.01, conditionLevel=5, campus="QA", usedMonths=240, accessories=0, inWarranty=False)
    request("/items/publish", 403, token=seller, payload=fields)
    request(f"/admin/verifications/{application['id']}", token=admin, payload={"status": 1})
    photo_path = request("/item-photos", token=seller, multipart=[PHOTO])["url"][7:]
    request(photo_path, 404, binary=True)
    request(photo_path, token=seller, binary=True)
    print("PASS registration, domain acceptance, duplicate account, card privacy, campus approval, item photo privacy")
    quote_fields = dict(categoryId=CATEGORY, conditionLevel=1)
    assert request("/price/estimate", 400, token=buyer, payload=quote_fields) == (400, 40003)
    quote = request("/price/estimate", token=seller, payload={**quote_fields, "originalPrice": 99})
    assert quote["report"]["anchor"] == 99 and quote["report"]["months"] == 0
    assert 0 < quote["p10"] <= quote["p50"] <= quote["p90"] and quote["source"] in {"model", "similar", "baseline"}
    request(f"/price/quotes/{quote['quoteId']}", 404, token=buyer)
    def publish(title, **updates):
        created = request("/items/publish", token=seller, payload={**fields, "title": title, **updates})
        assert created["status"] == 5
        item = created["itemId"]
        request(f"/items/{item}", 404)
        request(f"/admin/items/{item}/audit", token=admin, payload={"approved": True})
        return item

    item = publish(TAG, usedMonths=0, images=["/api/v1" + photo_path])
    assert request(f"/items/{item}")["reference"]["p50"]>0
    assert any(i["id"] == item for i in request(f"/search/items?categoryId={CATEGORY}"))
    request(photo_path, binary=True)
    saved_path = f"/users/me/saved/{item}"
    assert request(saved_path,token=buyer,payload={}) is False
    recommended = request("/users/me/recommendations", token=buyer)
    assert recommended[0]["id"] == item and recommended[0]["affinity"] > 0
    assert all(row["id"] != item for row in request("/users/me/recommendations", token=seller))
    assert request(saved_path+"?favorite=true",token=buyer,payload={})
    assert all(row["id"] != item for row in request("/users/me/recommendations", token=buyer))
    assert request("/users/me/saved?favorites=false",token=buyer)[0]["item_id"]==item
    request("/users/me/visits",token=buyer,method="DELETE")
    assert not request("/users/me/saved?favorites=false",token=buyer)
    assert request("/users/me/saved?favorites=true",token=buyer)[0]["item_id"]==item
    assert not request("/users/me/saved?favorites=true",token=second)
    assert request("/users/me/quotes",token=seller)
    notices=request("/users/me/notices",token=seller)
    assert notices["unread"]>=2
    request("/users/me/notices/read?id="+str(notices["rows"][0]["id"])+"&all=true",token=seller,payload={})
    assert not request("/users/me/notices",token=seller)["unread"]
    print("PASS saved items, history clearance, quotes, notifications and isolation")
    conversation = request("/conversations", token=buyer, payload={"itemId": item})["id"]
    if os.environ.get("CAMPUS_TEST_WS")=="1":
        from websockets.sync.client import connect
        with connect(BASE.replace("http://","ws://")+"/ws/chat") as ws:
            ws.send(json.dumps({"token":buyer["accessToken"]}))
            assert ws.recv(timeout=5)=="ready"
            ws.send(json.dumps({"key":"test","id":conversation,"content":"Is the item available?"}))
            frames=[ws.recv(timeout=5),ws.recv(timeout=5)]
            assert "refresh" in frames and any(json.loads(m).get("ok") for m in frames if m!="refresh")
            print("PASS WebSocket authentication, delivery and acknowledgement")
    else:
        request(f"/conversations/{conversation}/messages", token=buyer, payload={"content": "Is the item available?"})
    request(f"/conversations/{conversation}/messages", 403, token=second)
    assert len(request(f"/conversations/{conversation}/messages", token=seller)) == 1
    print("PASS estimate validation, quote ownership, listing moderation, category search, photos and messaging")
    thread = f"/conversations/{conversation}/messages"
    values = ",".join(f"({conversation},{buyer['userId']},'Line {n}')" for n in range(1,106))
    sql("INSERT INTO t_message(conversation_id,sender_id,content) VALUES"+values)
    def unread():
        return next(c["unread"] for c in request("/conversations",token=seller) if c["id"]==conversation)
    assert unread()==105
    assert request("/users/me/notices",token=seller)["chatUnread"]==105
    assert request("/users/me/overview",token=seller)==dict(pending=0,meeting=0,selling=1,unread=105)
    latest=request(thread,token=seller,more=True)
    assert all(row["sent_epoch"] > 0 for row in latest)
    assert len(latest)==50 and latest[-1]["content"]=="Line 105" and unread()==55
    previous=request(thread+"?before="+str(latest[0]["id"]),token=seller,more=True)
    assert len(previous)==50 and unread()==5
    start=request(thread+"?before="+str(previous[0]["id"]),token=seller,more=False)
    assert len(start)==6 and unread()==0
    assert request("/users/me/notices",token=seller)["chatUnread"]==0
    assert [m["content"] for m in (start+previous+latest)[1:]]==[f"Line {i}" for i in range(1,106)]
    assert request(thread+"?after="+str(start[-1]["id"]),token=seller,more=True)==previous
    assert request(thread+"?after="+str(previous[-1]["id"]),token=seller,more=False)==latest
    assert not request(thread+"?after="+str(latest[-1]["id"]),token=seller,more=False)
    request(thread+"?after=1&before=2",400,token=seller)
    request(thread+"?after=1",403,token=second)
    print("PASS chat history cursors, unread counts, chronological order and access control")
    tomorrow = (datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))) + datetime.timedelta(days=1))
    order_input = dict(itemId=item, meetPlace=MEETING, meetTime=tomorrow.strftime("%Y-%m-%dT%H:%M"), requestId=TAG)
    participants = [buyer, second]
    threads={buyer["userId"]:conversation,second["userId"]:request("/conversations",token=second,payload={"itemId":item})["id"]}
    def buy(account):
        result = request("/orders", (200, 409), token=account, payload=order_input)
        return account, result
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        purchases = list(pool.map(buy, participants))
    assert sorted(isinstance(result, dict) for _, result in purchases) == [False, True]
    winner, created = next((p, r) for p, r in purchases if isinstance(r, dict))
    outsider = next(p for p in participants if p != winner)
    order = created["orderId"]
    chat_path=f"/conversations/orders/{order}"
    request(chat_path,401,payload={})
    request(chat_path,404,token=outsider,payload={})
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        opened=list(pool.map(lambda account:request(chat_path,token=account,payload={})["id"],[seller,winner]))
    assert opened==[threads[winner["userId"]]]*2
    def order_thread(user):
        return next(c for c in request("/conversations",token=user) if c["item_id"]==item)
    assert order_thread(winner)["order_status"]==10
    def check_todo(user,expected):
        rows=request(f"/orders/mine?todo=true&itemId={item}",token=user,total=int(expected))
        assert bool(rows)==expected
    check_todo(seller,True)
    check_todo(winner,False)
    check_todo(outsider,False)
    assert all(order_thread(outsider)[key] is None for key in ("order_id","meet_place","meet_time"))
    order_search = "/orders/mine?status=10&role=seller&q="
    assert request(order_search+TAG,token=seller,total=1)[0]["id"]==order
    assert request(order_search+created["orderNo"],token=seller,total=1)[0]["id"]==order
    assert request(f"/orders/mine?role=seller&itemId={item}",token=seller,total=1)[0]["id"]==order
    assert not request(f"/orders/mine?itemId={item}",token=outsider,total=0)
    assert not request(order_search+TAG,token=winner,total=0)
    request(order_search+"a"*81,400,token=seller)
    assert request("/users/me/overview",token=winner)["pending"]==1
    assert request("/users/me/overview",token=outsider)["pending"]==0
    assert request("/orders", token=winner, payload=order_input)["orderId"] == order
    request("/orders", 409, token=winner, payload={**order_input, "meetPlace": "different"})
    request(f"/orders/{order}", 403, token=outsider)
    request(f"/orders/{order}/confirm", 403, token=winner, payload={})
    assert request(f"/orders/{order}/confirm", token=seller, payload={})["status"] == 20
    assert order_thread(winner)["meet_place"]==MEETING and order_thread(winner)["order_status"]==20
    check_todo(winner,True)
    check_todo(seller,False)
    assert request("/users/me/overview",token=seller)==dict(pending=0,meeting=1,selling=0,unread=0)
    request(f"/orders/{order}/cancel", token=seller, payload={})
    assert order_thread(winner)["cancel_requested_by"]==seller["userId"]
    check_todo(seller,False)
    check_todo(winner,True)
    request(f"/orders/{order}/finish", 409, token=winner, payload={})
    request(f"/orders/{order}/cancel", token=winner, payload={"accept":False})
    assert request(f"/orders/{order}/finish", token=winner, payload={})["status"] == 30
    assert request(chat_path,token=seller,payload={})["id"]==opened[0]
    assert order_thread(winner)["order_status"]==30
    print("PASS order contact, shared history, unread totals and private meeting details")
    assert request(f"/orders/{order}/finish", token=winner, payload={})["status"] == 30
    request(f"/orders/{order}/confirm", 409, token=seller, payload={})
    conflicts = request("/admin/order-conflicts?days=1", token=admin)
    events_for_item = [event for event in conflicts["recent"] if event["item_id"] == item]
    assert {event["reason"] for event in events_for_item} == {
        "item_unavailable", "request_mismatch", "cancel_pending", "invalid_transition"
    }, events_for_item
    assert all(event["trace_id"] for event in events_for_item)
    finish_conflict = next(event for event in events_for_item if event["reason"] == "cancel_pending")
    assert (finish_conflict["order_id"], finish_conflict["order_status"], finish_conflict["requested_status"]) == (order, 20, 30)
    request("/admin/order-conflicts?days=2", 400, token=admin)
    print("PASS rejected order changes remain visible after rollback, with status and request ID")
    assert sql(f"SELECT COUNT(*), MAX(feedback_state) FROM t_price_feedback WHERE order_id={order}") == "1\tanomalous"
    assert sql(f"SELECT use_count FROM t_meet_place WHERE name='{MEETING}'") == "1"
    request("/reviews", token=winner, payload={"orderId": order, "score": 5, "content": "Good transaction"})
    record_check("duplicate review returns HTTP 409 conflict", lambda: request("/reviews", 409, token=winner, payload={"orderId": order, "score": 5, "content": "Duplicate"}))
    assert request(f"/orders/{order}", token=winner)["review_state"] == "reviewed"
    check_todo(winner,False)
    check_todo(seller,True)
    review=int(sql(f"SELECT id FROM t_review WHERE order_id={order} AND reviewer_id={winner['userId']}"))
    before=request("/users/me",token=winner)["credit_score"]
    request("/reports",token=seller,payload={"targetType":3,"targetId":review,"reasonType":4,"description":"test"})
    report=request("/reports/mine",token=seller)[0]["id"]
    request(f"/admin/reports/{report}/handle",token=admin,payload={"status":1})
    assert request("/users/me",token=winner)["credit_score"]==before-15
    print("PASS review reports penalize the author")
    print("PASS role-aware order tasks and review completion")
    print("PASS concurrent purchase, replay, permissions, cancel rejection, fulfillment, anomalous feedback and review")
    def anomaly_stays_out_of_median():
        request("/price/estimate", 400, token=buyer, payload=quote_fields)
    record_check("anomalous trade cannot establish a category median", anomaly_stays_out_of_median)

    def anomaly_stays_out_of_comparables():
        estimate = request("/price/estimate", token=buyer,
                           payload={**quote_fields, "originalPrice": 300000, "title": TAG})
        assert item not in {row["itemId"] for row in estimate["similarItems"]}, estimate["similarItems"]
    record_check("anomalous trade cannot appear as a comparable sale", anomaly_stays_out_of_comparables)

    valid_item = publish(TAG + "normal", price=72, originalPrice=100, conditionLevel=2, usedMonths=4)
    normal_input = {**order_input, "itemId": valid_item, "requestId": TAG + "-normal"}
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        retries = list(pool.map(lambda _: request("/orders", token=buyer, payload=normal_input), range(4)))
    valid_order = retries[0]["orderId"]
    assert {r["orderId"] for r in retries} == {valid_order}
    assert sql(f"SELECT COUNT(*) FROM t_order WHERE item_id={valid_item}") == "1"
    assert not request("/orders/mine?role=buyer", token=seller, total=0)
    assert not request("/orders/mine?role=seller", token=buyer, total=0)
    for role, account in (("seller",seller),("buyer",buyer)):
        pending = request(f"/orders/mine?role={role}&status=10", token=account, total=1)
        assert [o["id"] for o in pending] == [valid_order]
    assert not request("/orders/mine?status=10", token=second, total=0)
    request("/orders/mine?role=other", 400, token=buyer)
    request("/orders/mine?status=999", 400, token=buyer)
    print("PASS concurrent identical retries, order role/status filters, isolation and totals")
    request(f"/orders/{valid_order}/confirm", token=seller, payload={})
    request(f"/orders/{valid_order}/finish", token=buyer, payload={})
    assert sql(f"SELECT feedback_state FROM t_price_feedback WHERE order_id={valid_order}") == "valid"

    def fresh_market():
        read = request("/price/estimate", token=buyer, payload=quote_fields)
        assert read["pricingContext"]["categoryMedian"] == 72, read
        count = sql(f"SELECT JSON_EXTRACT(feature_json, '$.cat_deal_cnt_30d') FROM t_price_quote WHERE id={read['quoteId']}")
        assert count == "1", count
    record_check("valid trade refreshes the marketplace median and count", fresh_market)

    other_item = publish(TAG + "blocked", categoryId=CATEGORY_CHILD, price=20, originalPrice=50)
    admin_list = f"/admin/items?categoryId={CATEGORY}"
    all_items = {row["id"]: row for row in request(admin_list, token=admin)}
    assert set(all_items) == {item, valid_item, other_item}, all_items
    assert all_items[valid_item]["status"] == 3 and all_items[valid_item]["deal_price"] == 72
    assert all_items[other_item]["status"] == 1 and all_items[other_item]["category_name"] == TAG + "child"
    assert [row["id"] for row in request(admin_list + "&status=1", token=admin)] == [other_item]
    for expected in (item, valid_item):
        assert any(row["id"] == expected for row in request(admin_list + "&status=3", token=admin))
    first = request(admin_list + "&size=1&page=1", token=admin)
    second_page = request(admin_list + "&size=1&page=2", token=admin)
    assert len(first) == len(second_page) == 1 and first[0]["id"] != second_page[0]["id"]
    assert not request(admin_list + "&size=1&page=4", token=admin)
    request(admin_list + "&status=5", 400, token=admin)
    print("PASS admin catalog permissions, parent category, sold price, status filter and pagination")
    second_order = {**order_input, "itemId": other_item, "meetPlace": preferred[0]["address"], "requestId": TAG + "-other"}
    def past_meeting():
        past = {**second_order, "meetTime": "2000-01-01T10:00", "requestId": TAG + "-past"}
        result = request("/orders", (200, 400), token=buyer, payload=past)
        if isinstance(result, dict):
            request(f"/orders/{result['orderId']}/cancel", token=buyer, payload={})
        assert not isinstance(result, dict), "order accepted a meeting date in 2000"
    record_check("new orders reject past meeting times", past_meeting)

    before_ban = request("/admin/dashboard", token=admin)["onSale"]
    request(f"/admin/users/{seller['userId']}/ban", token=admin, payload={"banned": True})
    request("/users/me", 401, token=seller)
    def dashboard_on_sale():
        found = request("/admin/dashboard", token=admin)["onSale"]
        assert found == before_ban - 1, (before_ban - 1, found)
    record_check("admin dashboard excludes listings from suspended sellers", dashboard_on_sale)
    def blocked_listing():
        assert not any(i["id"] == other_item for i in request(f"/search/items?categoryId={CATEGORY}")), "listing still searchable"
        request(f"/items/{other_item}", 404)
        request(f"/items/{other_item}/similar", 404)
        assert not request("/search/suggest?q=" + TAG)
        category = next(c for c in request("/categories/tree") if c["id"] == CATEGORY)
        assert category["item_count"] == 0, category
        request("/conversations", 404, token=buyer, payload={"itemId": other_item})
    record_check("suspended seller listing is hidden across public entry points", blocked_listing)
    def blocked_checkout():
        request("/orders", 409, token=buyer, payload=second_order)
    record_check("suspended seller cannot receive new orders", blocked_checkout)
    request(f"/admin/users/{seller['userId']}/ban", token=admin, payload={"banned": False})
    request("/users/me", 401, token=seller)
    seller = login("S")
    other_order = request("/orders", token=buyer, payload=second_order)["orderId"]
    assert request(f"/orders/{other_order}", token=buyer)["meet_place"] == "连江校区 · 学生服务中心"
    request(f"/orders/{other_order}/confirm", token=seller, payload={})
    request(f"/orders/{other_order}/cancel", token=buyer, payload={})
    assert request(f"/orders/{other_order}/cancel", token=seller, payload={"accept": True})["status"] == 40
    request(f"/items/{other_item}")
    print("PASS suspension invalidates tokens, seller re-login, mutual cancellation releases listing")
    sql(f"UPDATE t_item SET status=2 WHERE id={other_item}")
    try:
        anomalies = request("/admin/order-conflicts?days=30", token=admin)
        assert any(row["item_id"] == other_item and row["order_id"] is None for row in anomalies["anomalies"]), anomalies
    finally:
        sql(f"UPDATE t_item SET status=1 WHERE id={other_item}")
    anomalies = request("/admin/order-conflicts", token=admin)
    assert not any(row["item_id"] == other_item for row in anomalies["anomalies"]), anomalies
    print("PASS current item/order inconsistency appears and clears independently of event history")

    def china_trade_day():
        china_now = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8)))
        day_start = china_now.replace(hour=0, minute=0, second=0, microsecond=0)
        midnight = f"FROM_UNIXTIME({int(day_start.timestamp())})"
        sql(f"UPDATE t_order SET finished_at={midnight}-INTERVAL 1 MINUTE,updated_at=NOW() WHERE id={order}")
        yesterday = request("/admin/dashboard", token=admin)["dealsToday"]
        sql(f"UPDATE t_order SET finished_at={midnight}+INTERVAL 1 MINUTE,updated_at=NOW() WHERE id={order}")
        today = request("/admin/dashboard", token=admin)["dealsToday"]
        assert today == yesterday + 1, (yesterday, today)
    record_check("admin dashboard counts completion time across China midnight", china_trade_day)

    def dashboard_periods():
        for days in (7,14,30):
            board = request(f"/admin/dashboard?days={days}", token=admin)
            trend = board["trend"]
            assert len(trend) == board["days"] == days
            assert board["dealsToday"] == trend[-1]["values"]["deals"]
            china = datetime.timezone(datetime.timedelta(hours=8))
            today = datetime.datetime.fromtimestamp(board["updatedAt"],china).date()
            for i,row in enumerate(trend):
                expected = today - datetime.timedelta(days=days-i-1)
                assert row["date"] == expected.isoformat()
                assert row["previousDate"] == (expected-datetime.timedelta(days=days)).isoformat()
            for group,field in (("current","values"),("previous","previous")):
                for key,total in board[group].items():
                    assert round(sum(row[field][key] for row in trend),2) == total, (group,key)
            assert sum(s["total"] for s in board["sources"]) == board["current"]["quotes"]
            assert sum(c["deals"] for c in board["categories"]) == board["current"]["deals"]
            assert round(sum(c["amount"] for c in board["categories"]),2) == board["current"]["amount"]
            own = next(c for c in board["categories"] if c["name"] == TAG)
            assert (own["amount"],own["deals"]) == (100071,2)
    record_check("dashboard daily totals, previous period, categories and pricing sources",dashboard_periods)

    def check_condition_prices():
        title = TAG + " ThinkPad"
        for grade, price in ((1, 500), (2, 1000)):
            for _ in range(3):
                publish(title, price=price, originalPrice=1000, conditionLevel=grade, usedMonths=0)
        estimates = [request("/price/estimate", token=buyer, payload={
            **quote_fields, "originalPrice": 1200, "title": title, "conditionLevel": grade
        }) for grade in range(1, 6)]
        assert {row["source"] for row in estimates} == {"similar"}, estimates
        assert estimates[0]["p50"] > estimates[1]["p50"], estimates
        for key in ("p10", "p50", "p90"):
            prices = [row[key] for row in estimates]
            assert prices == sorted(prices, reverse=True), prices
        assert all(row["p10"] <= row["p50"] <= row["p90"] for row in estimates), estimates
        capped = request("/price/estimate", token=buyer, payload={**quote_fields, "originalPrice": 1000, "title": title})
        assert capped["source"] == "similar" and capped["originalPriceCapApplied"], capped
        assert 0 < capped["p10"] <= capped["p50"] <= capped["p90"] == 1000, capped
        aged = [request("/price/estimate", token=buyer, payload={
            **quote_fields, "originalPrice": 1200, "title": title, "conditionLevel": 2, "usedMonths": months
        }) for months in (8, 9)]
        assert all(row["source"] == "similar" for row in aged), aged
        assert aged[0]["similarItems"] == aged[1]["similarItems"], aged
        assert all(aged[0][field] > aged[1][field] for field in ("p10", "p50", "p90")), aged
        print("Five condition estimates:", [row["p50"] for row in estimates])
    record_check("five condition levels preserve ordering through the application", check_condition_prices)

    draft = request("/items/draft", token=seller, payload={**fields, "images":["/api/v1"+photo_path]})["draftId"]
    request(f"/items/{draft}", token=seller, method="PUT", payload={**fields, "title":TAG+"edited"})
    assert sql(f"SELECT JSON_EXTRACT(feature_json,'$.has_photo') FROM t_price_quote WHERE item_id={draft}") == "true"
    for price in (1001,1002,1003,1004):
        request(f"/items/{draft}",token=seller,method="PUT",payload={**fields,"price":price})
    assert len(request(f"/items/{draft}/changes",token=seller))>=4
    request(f"/items/{draft}/changes",403,token=buyer)
    request("/items/batch-offline",400,token=seller,payload=[draft])
    request(f"/items/{draft}", token=seller, method="DELETE")
    before = int(sql(f"SELECT COUNT(*) FROM t_item WHERE seller_id={seller['userId']} AND status<>7"))
    values = ",".join(f"({seller['userId']},{CATEGORY_CHILD},'{TAG}paging{n}',100,{n},2,1)" for n in range(1,22))
    sql("INSERT INTO t_item(seller_id,category_id,title,original_price,price,condition_lvl,status) VALUES"+values)
    path = f"/search/items?categoryId={CATEGORY}&q={TAG}paging"
    first = request(path+"&sort=priceAsc", total=21)
    last = request(path+"&sort=priceAsc&page=2", total=21)
    assert len(first)==20 and [i["price"] for i in first+last]==list(range(1,22))
    assert [i["price"] for i in request(path+"&sort=priceDesc&minPrice=19", total=3)] == [21,20,19]
    assert not request(path+"&page=3", total=21)
    for invalid in ("page=0","sort=invalid","minPrice=20&maxPrice=10","conditionLevel=6"):
        request(path+"&"+invalid,400)
    owned = [i for p in range(1,(before+21+11)//12+1)
             for i in request(f"/items/mine?page={p}",token=seller,total=before+21)]
    assert len({i["id"] for i in owned}) == before+21 and all(i["status"]!=7 for i in owned)
    mine_search = "/items/mine?status=1&q="+TAG+"paging"
    hits = [r for page in (1,2) for r in request(mine_search+f"&page={page}",token=seller,total=21)]
    assert len({r["id"] for r in hits})==21
    assert not request(mine_search,token=buyer,total=0)
    assert not request("/items/mine?status=0&q="+TAG+"paging",token=seller,total=0)
    request("/items/mine?status=7",400,token=seller)
    print("PASS seller item and order searches, paging, roles and status filters")
    assert not request("/items/mine",token=buyer,total=0)
    print("PASS preserved photos in price features, deleted listings excluded, pagination, sorting and invalid filters")

    listing = {**fields,"title":"测试","description":"测试","price":25,"originalPrice":100,
               "conditionLevel":3,"usedMonths":2,"brand":"11","campus":"连江校区","accessories":2}
    for field,value,hint in [("title","  ","请填写商品标题"),("title","  测  ","2–80"),
                             ("title","测"*81,"2–80"),("price",0,"标价"),("originalPrice",None,"原价"),
                             ("conditionLevel",6,"成色"),("usedMonths",241,"使用月数"),
                             ("accessories",3,"配件完整度"),("images",["invalid"],"第 1 张")]:
        request("/items/publish",400,token=seller,payload={**listing,field:value},error_text=hint)
    two=request("/items/publish",token=seller,payload=listing)["itemId"]
    assert sql(f"SELECT title FROM t_item WHERE id={two}")=="测试"
    maximum="书"*79+"📖"
    saved=request("/items/draft",token=seller,payload={**listing,"title":" "+maximum+" "})["draftId"]
    assert sql(f"SELECT CHAR_LENGTH(title) FROM t_item WHERE id={saved}")=="80"
    request(f"/items/{saved}",400,method="PUT",token=seller,payload={**listing,"title":"书"},error_text="2–80")
    request(f"/items/{saved}",method="PUT",token=seller,payload={**listing,"title":"  教材  "})
    assert sql(f"SELECT title FROM t_item WHERE id={saved}")=="教材"
    print("PASS listing title boundaries, trimming, draft editing and field-specific errors")
    for cancel in (False,True):
        test_item = publish(TAG+" arbitration")
        test_order=request("/orders",token=buyer,payload={**order_input,"itemId":test_item,"requestId":uuid.uuid4().hex})["orderId"]
        url=f"/orders/{test_order}"
        request(url+"/confirm",token=seller,payload={})
        request(url+"/appeal",403,token=second,payload={"reason":"test"})
        request(url+"/appeal",token=buyer,payload={"reason":"test"})
        assert not request(f"/orders/mine?todo=true&itemId={test_item}",token=buyer,total=0)
        request(url+"/finish",409,token=buyer,payload={})
        request("/orders/cases",403,token=buyer)
        case=next(row for row in request("/orders/cases",token=admin) if row["order_id"]==test_order)
        decision=dict(caseId=case["id"],cancel=cancel,remark="checked",responsibleId=buyer["userId"] if cancel else None)
        request(url+"/resolve",403,token=buyer,payload=decision)
        request(url+"/resolve",token=admin,payload=decision)
        request(url+"/resolve",409,token=admin,payload=decision)
        assert request(url,token=buyer)["status"]==(40 if cancel else 20)
        if cancel:
            assert sql(f"SELECT COUNT(*) FROM t_admin_log WHERE target_type='order' AND target_id={test_order} AND action='resolve'")=="1"
            request(f"/conversations/orders/{test_order}",409,token=buyer,payload={})
        assert sql(f"SELECT status FROM t_item WHERE id={test_item}")==("1" if cancel else "2")
    print("PASS order arbitration, locking, resolution and repeat handling")
    tracking=publish(TAG+" watch",price=90,originalPrice=120)
    link=f"/users/me/saved/{tracking}?favorite="
    for user in (buyer,second,admin):
        request(link+"true",token=user,payload={})
    request(link+"false",token=admin,payload={})
    def alerts(user):
        return [n for n in request("/users/me/notices",token=user)["rows"]
                if n["target"]=="favorites" and TAG+" watch" in n["content"]]
    def tracked():
        return next(r for r in request("/users/me/saved?favorites=true",token=second) if r["item_id"]==tracking)
    for price,approved,count,previous in [(75,False,0,90),(80,True,1,90),(80,True,1,80)]:
        request(f"/items/{tracking}",token=seller,method="PUT",
                payload={**fields,"title":TAG+" watch","price":price,"originalPrice":120})
        assert tracked()["price"]==previous
        request(f"/admin/items/{tracking}/audit",token=admin,payload={"approved":approved,"reason":"QA"})
        assert len(alerts(second))==count and not alerts(admin)
    request(link+"true",token=second,payload={})
    assert tracked()["saved_price"]==90 and tracked()["price"]==80
    oid=request("/orders",token=buyer,payload={**order_input,"itemId":tracking,"requestId":uuid.uuid4().hex})["orderId"]
    request(f"/orders/{oid}/confirm",token=seller,payload={})
    for _ in range(2):
        request(f"/orders/{oid}/finish",token=buyer,payload={})
    assert len(alerts(second))==2 and len(alerts(buyer))==1 and not alerts(admin)
    assert tracked()["status"]==3
    print("PASS favorite price snapshot, moderation, unsubscribe and sold notice deduplication")
    bundle=[publish(TAG+" bundle "+str(i)) for i in range(2)]
    assert all(i in [r["id"] for r in request("/admin/price-alerts",token=admin)] for i in bundle)
    request("/items/batch-offline",400,token=buyer,payload=bundle)
    assert len(request(f"/search/items?q={TAG}%20bundle&days=1"))==2
    request("/items/batch-offline",token=seller,payload=bundle)
    assert not request(f"/search/items?q={TAG}%20bundle&days=1")
    print("PASS batch offline, price alerts, multi-term and time filters")
    change=dict(current=PASSWORD,replacement=uuid.uuid4().hex)
    request("/users/me/password",400,token=second,method="PUT",payload={**change,"current":"bad"})
    request("/users/me/password",token=second,method="PUT",payload=change)
    request("/users/me",401,token=second)
    SESSIONS.append(request("/auth/login",payload=dict(studentNo=TAG+"C",password=change["replacement"])))
    print("PASS password change and session revocation")


if __name__ == "__main__":
    try:
        print("Synthetic fixture:", TAG, flush=True)
        run()
    finally:
        cleanup()
    if RESULTS:
        sys.exit(1)

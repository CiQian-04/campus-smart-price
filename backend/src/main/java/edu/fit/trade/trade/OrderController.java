package edu.fit.trade.trade;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.fit.trade.common.*;
import edu.fit.trade.user.Sessions;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {
    private final JdbcTemplate db;
    private final Sessions sessions;
    private final ObjectMapper json;
    private final CreditService credit;
    private final TransactionTemplate transactions;

    public OrderController(JdbcTemplate db,Sessions sessions,ObjectMapper json,CreditService credit,TransactionTemplate transactions) {
        this.db=db; this.sessions=sessions; this.json=json; this.credit=credit; this.transactions=transactions;
    }

    record Create(long itemId,String meetPlace,String meetTime,String requestId) {}
    record Transition(Integer status,Boolean accept) {}
    private static final String AUTH = "Authorization";

    @PostMapping
    @Transactional
    public ApiResponse<?> create(@RequestHeader(value=AUTH,required=false) String auth,@RequestBody Create input)
            throws JsonProcessingException {
        long buyer=sessions.require(auth).id();
        if (input.meetPlace==null || input.meetPlace.isBlank() || input.meetPlace.length()>100)
            throw new ApiException("请填写 100 字以内的面交地点");
        LocalDateTime meetTime;
        try { meetTime=LocalDateTime.parse(Objects.toString(input.meetTime,"").replace(' ','T')); }
        catch (DateTimeParseException e) { throw new ApiException("请填写有效的面交时间"); }
        if (input.requestId!=null && (input.requestId.isBlank()||input.requestId.length()>64))
            throw new ApiException("请求编号无效");
        if (input.requestId!=null) {
            db.queryForObject("SELECT id FROM t_user WHERE id=? FOR UPDATE",Long.class,buyer);
            var prior=db.queryForList("SELECT * FROM t_order WHERE buyer_id=? AND request_id=?",buyer,input.requestId);
            if (!prior.isEmpty()) {
                if (number(prior.get(0),"item_id")!=input.itemId) throw new ApiException("请求编号已用于其他商品");
                return response(prior.get(0));
            }
        }
        var item=find("""
                SELECT i.*, (SELECT url FROM t_item_image WHERE item_id=i.id ORDER BY sort_no,id LIMIT 1) cover
                FROM t_item i WHERE i.id=? FOR UPDATE
                """,input.itemId);
        long seller=number(item,"seller_id");
        if (seller==buyer) throw new ApiException("不能购买自己的商品");
        if (number(item,"status")!=1) throw new ApiException(HttpStatus.CONFLICT,"商品不可购买");

        Map<String,Object> snapshot=new LinkedHashMap<>();
        for (String field:List.of("title","price","condition_lvl","cover")) snapshot.put(field,item.get(field));
        String encoded=json.writeValueAsString(snapshot);
        String orderNo=UUID.randomUUID().toString().replace("-","");
        var key=new GeneratedKeyHolder();
        db.update(c->{
            var ps=c.prepareStatement("""
                    INSERT INTO t_order(order_no,item_id,buyer_id,seller_id,item_snapshot,deal_price,meet_place,meet_time,request_id,status)
                    VALUES(?,?,?,?,?,?,?,?,?,10)
                    """,Statement.RETURN_GENERATED_KEYS);
            ps.setString(1,orderNo); ps.setLong(2,input.itemId); ps.setLong(3,buyer); ps.setLong(4,seller);
            ps.setString(5,encoded); ps.setObject(6,item.get("price")); ps.setString(7,input.meetPlace.strip());
            ps.setObject(8,meetTime); ps.setString(9,input.requestId);
            return ps;
        },key);
        long id=key.getKey().longValue();
        db.update("UPDATE t_item SET status=2 WHERE id=?",input.itemId);
        log(id,0,10,buyer);
        return response(find("SELECT * FROM t_order WHERE id=?",id));
    }

    @GetMapping({"","/mine"})
    public ApiResponse<?> mine(@RequestHeader(value=AUTH,required=false) String auth) {
        long uid=sessions.require(auth).id();
        return ApiResponse.ok(db.queryForList("SELECT * FROM t_order WHERE buyer_id=? OR seller_id=? ORDER BY id DESC",uid,uid));
    }

    @GetMapping("/{id}")
    public ApiResponse<?> detail(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        var order=find("SELECT * FROM t_order WHERE id=?",id);
        participant(order,sessions.require(auth).id());
        order.put("timeline",db.queryForList("SELECT * FROM t_order_log WHERE order_id=? ORDER BY id",id));
        return ApiResponse.ok(order);
    }

    @PostMapping("/{id}/confirm")
    @Transactional
    public ApiResponse<?> confirm(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        return move(id,sessions.require(auth).id(),20,null);
    }
    @PostMapping("/{id}/finish")
    @Transactional
    public ApiResponse<?> finish(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        return move(id,sessions.require(auth).id(),30,null);
    }
    @PostMapping("/{id}/cancel")
    @Transactional
    public ApiResponse<?> cancel(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id,
                                  @RequestBody(required=false) Transition input) {
        return move(id,sessions.require(auth).id(),40,input==null?null:input.accept);
    }
    @PostMapping("/{id}/transition")
    @Transactional
    public ApiResponse<?> transition(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id,@RequestBody Transition input) {
        if (input.status==null) throw new ApiException("请选择订单操作");
        return move(id,sessions.require(auth).id(),input.status,input.accept);
    }

    private ApiResponse<?> move(long id,long uid,int to,Boolean accept) {
        var order=find("SELECT * FROM t_order WHERE id=? FOR UPDATE",id);
        participant(order,uid);
        int from=(int)number(order,"status");
        long buyer=number(order,"buyer_id"),seller=number(order,"seller_id");
        if ((to==20 && uid!=seller) || (to==30 && uid!=buyer))
            throw new ApiException(HttpStatus.FORBIDDEN,"只有对应买卖方可执行此操作");
        if (from==20 && to==40) {
            Number requestedBy=(Number)order.get("cancel_requested_by");
            if (requestedBy==null && accept==null) {
                db.update("UPDATE t_order SET cancel_requested_by=? WHERE id=?",uid,id);
                return ApiResponse.ok(Map.of("id",id,"status",20,"cancelRequestedBy",uid));
            }
            if (requestedBy==null || requestedBy.longValue()==uid || accept==null)
                throw new ApiException("待面交订单取消需另一方明确同意");
            if (!accept) {
                db.update("UPDATE t_order SET cancel_requested_by=NULL WHERE id=?",id);
                return ApiResponse.ok(Map.of("id",id,"status",20));
            }
        } else if (!((from==10 && (to==20 || to==40)) || (from==20 && to==30))) {
            throw new ApiException(HttpStatus.CONFLICT,"当前订单状态不支持此操作");
        }
        db.update("UPDATE t_order SET status=?,cancel_requested_by=NULL WHERE id=?",to,id);
        long item=number(order,"item_id");
        if (to==40) db.update("UPDATE t_item SET status=1 WHERE id=? AND status=2",item);
        if (to==30) {
            db.update("UPDATE t_item SET status=3 WHERE id=?",item);
            for (long user: new long[]{Math.min(buyer,seller),Math.max(buyer,seller)}) {
                credit.change(user,1,"交易完成","deal",id);
                db.update("UPDATE t_user SET deal_count=deal_count+1 WHERE id=?",user);
            }
            db.update("""
                INSERT INTO t_price_feedback(quote_id,order_id,quote_price,deal_price,deviation,category_id,in_interval,model_version)
                SELECT q.id,o.id,q.p50,o.deal_price,(o.deal_price-q.p50)/NULLIF(q.p50,0),i.category_id,
                       CASE WHEN q.id IS NOT NULL THEN o.deal_price BETWEEN q.p10 AND q.p90 END,q.model_version
                FROM t_order o JOIN t_item i ON i.id=o.item_id
                LEFT JOIN t_price_quote q ON q.id=(SELECT id FROM t_price_quote WHERE item_id=i.id ORDER BY created_at DESC,id DESC LIMIT 1)
                WHERE o.id=?
                """,id);
        }
        log(id,from,to,uid);
        return ApiResponse.ok(Map.of("id",id,"status",to));
    }

    @Scheduled(fixedDelayString="${orders.sweep-ms:60000}")
    public void closeExpired() {
        var ids=db.queryForList("SELECT id FROM t_order WHERE status=10 AND created_at <= NOW()-INTERVAL 24 HOUR ORDER BY id LIMIT 100",Long.class);
        for (long id:ids) transactions.executeWithoutResult(tx->{
            if (db.update("UPDATE t_order SET status=50 WHERE id=? AND status=10 AND created_at <= NOW()-INTERVAL 24 HOUR",id)==1) {
                db.update("UPDATE t_item i JOIN t_order o ON i.id=o.item_id SET i.status=1 WHERE o.id=? AND i.status=2",id);
                log(id,10,50,0);
            }
        });
    }

    private void log(long order,int from,int to,long uid) {
        db.update("INSERT INTO t_order_log(order_id,from_status,to_status,operator_id) VALUES(?,?,?,?)",order,from,to,uid);
    }
    private void participant(Map<String,Object> order,long uid) {
        if (uid!=number(order,"buyer_id") && uid!=number(order,"seller_id"))
            throw new ApiException(HttpStatus.FORBIDDEN,"无权访问该订单");
    }
    private Map<String,Object> find(String sql,long id) {
        var rows=db.queryForList(sql,id);
        if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"商品或订单不存在");
        return rows.get(0);
    }
    private long number(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
    private ApiResponse<?> response(Map<String,Object> order) {
        return ApiResponse.ok(Map.of("id",order.get("id"),"orderId",order.get("id"),"orderNo",order.get("order_no"),
                "status",order.get("status"),"dealPrice",order.get("deal_price")));
    }
}

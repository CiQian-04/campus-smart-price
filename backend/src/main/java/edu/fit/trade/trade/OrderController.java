package edu.fit.trade.trade;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.fit.trade.common.*;
import edu.fit.trade.pricing.PricingService.TradeCompleted;
import edu.fit.trade.trade.OrderConflicts.Attempt;
import edu.fit.trade.user.Sessions;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneId;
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
    private final ApplicationEventPublisher events;
    private final int timeoutHours;
    private static final ZoneId MEETING_ZONE=ZoneId.of("Asia/Shanghai");

    public OrderController(JdbcTemplate db,Sessions sessions,ObjectMapper json,CreditService credit,TransactionTemplate transactions,
                           ApplicationEventPublisher events,@Value("${orders.timeout-hours:24}") int timeoutHours) {
        this.db=db; this.sessions=sessions; this.json=json; this.credit=credit; this.transactions=transactions;
        this.events=events;
        if(timeoutHours<1) throw new IllegalArgumentException("orders.timeout-hours must be positive");
        this.timeoutHours=timeoutHours;
    }

    record Create(long itemId,String meetPlace,String meetTime,String requestId) {}
    record Transition(Integer status,Boolean accept) {}
    private static final String AUTH = "Authorization";
    private static final String ORDER_VIEW = """
            SELECT o.*, buyer.nickname buyer_nickname,seller.nickname seller_nickname,
                   CASE WHEN r.is_default=1 THEN 'default' WHEN r.id IS NOT NULL THEN 'reviewed'
                        WHEN o.status<>30 THEN 'unavailable'
                        WHEN CURRENT_TIMESTAMP < DATE_ADD(COALESCE(o.finished_at,o.updated_at), INTERVAL 7 DAY)
                        THEN 'open' ELSE 'default' END review_state
            FROM t_order o JOIN t_user buyer ON buyer.id=o.buyer_id JOIN t_user seller ON seller.id=o.seller_id
            LEFT JOIN t_review r ON r.order_id=o.id AND r.reviewer_id=?
            """;

    @PostMapping
    // After waiting on the request key, read the order committed by the first caller.
    // The account lookup before that lock would otherwise pin an older MySQL snapshot.
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=JsonProcessingException.class)
    public ApiResponse<?> create(@RequestHeader(value=AUTH,required=false) String auth,@RequestBody Create input)
            throws JsonProcessingException {
        long buyer=sessions.require(auth).id();
        if (input.meetPlace==null || input.meetPlace.isBlank() || input.meetPlace.length()>100)
            throw new ApiException("请填写 100 字以内的面交地点");
        LocalDateTime meetTime;
        try { meetTime=LocalDateTime.parse(Objects.toString(input.meetTime,"").replace(' ','T')).withNano(0); }
        catch (DateTimeParseException e) { throw new ApiException("请填写有效的面交时间"); }
        if (input.requestId!=null && (input.requestId.isBlank()||input.requestId.length()>64))
            throw new ApiException("请求编号无效");
        if (input.requestId!=null) {
            db.update("""
                    INSERT INTO t_order_request(buyer_id,request_id) VALUES(?,?)
                    ON DUPLICATE KEY UPDATE request_id=request_id
                    """,buyer,input.requestId);
            var prior=db.queryForList("SELECT * FROM t_order WHERE buyer_id=? AND request_id=?",buyer,input.requestId);
            if (!prior.isEmpty()) {
                var existing=prior.get(0);
                if (number(existing,"item_id")!=input.itemId || !input.meetPlace.strip().equals(existing.get("meet_place"))
                        || !sameMeetingTime(existing.get("meet_time"),meetTime))
                    throw conflict(new Attempt(number(existing,"id"),number(existing,"item_id"),"create",
                                    (int)number(existing,"status"),10,null),"request_mismatch",50002,"请求编号已用于其他下单信息");
                return response(existing);
            }
        }
        if (!meetTime.isAfter(LocalDateTime.now(MEETING_ZONE)) || meetTime.getYear()>9999)
            throw new ApiException("请填写晚于当前北京时间的有效面交时间");
        var item=find("""
                SELECT i.*, (SELECT url FROM t_item_image WHERE item_id=i.id ORDER BY sort_no,id LIMIT 1) cover,
                    (SELECT id FROM t_price_quote WHERE item_id=i.id ORDER BY created_at DESC,id DESC LIMIT 1) quote_id
                FROM t_item i WHERE i.id=? FOR UPDATE
                """,input.itemId);
        long seller=number(item,"seller_id");
        int itemState=(int)number(item,"status");
        var attempt=new Attempt(null,input.itemId,"create",null,10,itemState);
        if (seller==buyer) throw new ApiException(HttpStatus.BAD_REQUEST,50003,"不能购买自己的商品");
        // Hold the seller's account status stable until checkout commits.
        if (itemState!=1 ||
                db.queryForList("SELECT status FROM t_user WHERE id=? AND status=0 FOR SHARE",Integer.class,seller).isEmpty()) {
            throw conflict(attempt,itemState==1?"seller_unavailable":"item_unavailable",50001,"商品不可购买");
        }

        Map<String,Object> snapshot=new LinkedHashMap<>();
        for (String field:List.of("title","price","condition_lvl","cover")) snapshot.put(field,item.get(field));
        String encoded=json.writeValueAsString(snapshot);
        itemStatus(attempt,1,2);
        String orderNo=UUID.randomUUID().toString().replace("-","");
        var key=new GeneratedKeyHolder();
        db.update(c->{
            var ps=c.prepareStatement("""
                    INSERT INTO t_order(order_no,item_id,buyer_id,seller_id,item_snapshot,deal_price,meet_place,meet_time,request_id,price_quote_id,status)
                    VALUES(?,?,?,?,?,?,?,?,?,?,10)
                    """,Statement.RETURN_GENERATED_KEYS);
            ps.setString(1,orderNo); ps.setLong(2,input.itemId); ps.setLong(3,buyer); ps.setLong(4,seller);
            ps.setString(5,encoded); ps.setObject(6,item.get("price")); ps.setString(7,input.meetPlace.strip());
            ps.setObject(8,meetTime); ps.setString(9,input.requestId);
            ps.setObject(10,item.get("quote_id"));
            return ps;
        },key);
        long id=key.getKey().longValue();
        log(new Attempt(id,input.itemId,"create",null,10,itemState),0,10,buyer,"create");
        return response(find("SELECT * FROM t_order WHERE id=?",id));
    }

    @GetMapping({"","/mine"})
    @Transactional(readOnly=true)
    public ResponseEntity<ApiResponse<?>> mine(@RequestHeader(value=AUTH,required=false) String auth,
                                               @RequestParam(defaultValue="all") String role,
                                               @RequestParam(required=false) Integer status,
                                               @RequestParam(defaultValue="1") int page,
                                               @RequestParam(defaultValue="12") int size) {
        long uid=sessions.require(auth).id();
        if (page<1||size<1||size>50) throw new ApiException("页码须大于零，每页最多 50 条订单");
        var args=new ArrayList<Object>();
        args.add(uid);
        String filter=switch(role) {
            case "buyer" -> " WHERE o.buyer_id=?";
            case "seller" -> " WHERE o.seller_id=?";
            case "all" -> {
                args.add(uid);
                yield " WHERE (o.buyer_id=? OR o.seller_id=?)";
            }
            default -> throw new ApiException("请选择全部、买入或卖出");
        };
        if(status!=null) {
            if(!Set.of(10,20,30,40,50).contains(status)) throw new ApiException("订单状态无效");
            filter+=" AND o.status=?";
            args.add(status);
        }
        Long total=db.queryForObject("SELECT COUNT(*) FROM t_order o"+filter,Long.class,args.toArray());
        args.add(0,uid);
        args.add(size);
        args.add((long)(page-1)*size);
        var rows=db.queryForList(ORDER_VIEW+filter+" ORDER BY o.id DESC LIMIT ? OFFSET ?",args.toArray());
        return ResponseEntity.ok().header("X-Total-Count",String.valueOf(total)).body(ApiResponse.ok(rows));
    }

    @GetMapping("/{id}")
    public ApiResponse<?> detail(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        long uid=sessions.require(auth).id();
        var rows=db.queryForList(ORDER_VIEW+" WHERE o.id=?",uid,id);
        if(rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"订单不存在");
        var order=rows.get(0);
        participant(order,uid);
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
        long item=number(order,"item_id");
        String action=switch(to){case 20->"confirm"; case 30->"finish"; case 40->"cancel"; default->"transition";};
        var attempt=new Attempt(id,item,action,from,to,null);
        long buyer=number(order,"buyer_id"),seller=number(order,"seller_id");
        if ((to==20 && uid!=seller) || (to==30 && uid!=buyer))
            throw new ApiException(HttpStatus.FORBIDDEN,"只有对应买卖方可执行此操作");
        if(from==to && Set.of(20,30,40).contains(to) && !(to==40 && Boolean.FALSE.equals(accept))) return moved(id,to);
        if (from==20 && to==40) {
            Number requestedBy=(Number)order.get("cancel_requested_by");
            if (requestedBy==null && accept==null) {
                checked(db.update("UPDATE t_order SET cancel_requested_by=? WHERE id=? AND status=20 AND cancel_requested_by IS NULL",uid,id),attempt);
                log(attempt,20,20,uid,"cancel_requested");
                return ApiResponse.ok(Map.of("id",id,"status",20,"cancelRequestedBy",uid));
            }
            if(requestedBy!=null && requestedBy.longValue()==uid && accept==null)
                return ApiResponse.ok(Map.of("id",id,"status",20,"cancelRequestedBy",uid));
            if (requestedBy==null || requestedBy.longValue()==uid || accept==null)
                throw new ApiException("待面交订单取消需另一方明确同意");
            if (!accept) {
                checked(db.update("UPDATE t_order SET cancel_requested_by=NULL WHERE id=? AND status=20 AND cancel_requested_by=?",
                        id,requestedBy),attempt);
                log(attempt,20,20,uid,"cancel_rejected");
                return moved(id,20);
            }
        } else if (!((from==10 && (to==20 || to==40)) || (from==20 && to==30))) {
            throw conflict(attempt,"invalid_transition",50002,"当前订单状态不支持此操作");
        }
        if(to==30 && order.get("cancel_requested_by")!=null)
            throw conflict(attempt,"cancel_pending",50002,"请先处理未决的取消申请");
        int changed=db.update("""
                UPDATE t_order SET status=?,cancel_requested_by=NULL,finished_at=IF(?=30,NOW(),finished_at)
                WHERE id=? AND status=? AND (?<>20 OR created_at>NOW()-INTERVAL ? HOUR)
                """,to,to,id,from,to,timeoutHours);
        if(to==20 && changed==0)
            throw conflict(attempt,"confirmation_expired",50002,"待确认订单已超时，请刷新后重试");
        checked(changed,attempt);
        if (to==40) itemStatus(attempt,2,1);
        if (to==30) {
            itemStatus(attempt,2,3);
            var address=order.get("meet_place");
            db.update("""
                UPDATE t_meet_place SET use_count=COALESCE(use_count,0)+1
                WHERE name=? OR CONCAT(campus,' · ',name)=?
                ORDER BY (CONCAT(campus,' · ',name)=?) DESC,
                         (campus=COALESCE((SELECT campus FROM t_item WHERE id=?),'')) DESC,id LIMIT 1
                """,address,address,address,item);
            for (long user: new long[]{Math.min(buyer,seller),Math.max(buyer,seller)}) {
                credit.change(user,1,"交易完成","deal",id);
                db.update("UPDATE t_user SET deal_count=deal_count+1 WHERE id=?",user);
            }
            checked(db.update("""
                INSERT INTO t_price_feedback(quote_id,order_id,quote_price,deal_price,deviation,category_id,in_interval,model_version,quote_source,feedback_state)
                SELECT q.id,o.id,q.p50,o.deal_price,
                       (o.deal_price-q.p50)/NULLIF(q.p50,0),i.category_id,
                       CASE WHEN q.id IS NOT NULL THEN o.deal_price BETWEEN q.p10 AND q.p90 END,q.model_version,q.source,
                       CASE WHEN o.deal_price<=0 THEN 'anomalous'
                            WHEN q.id IS NULL OR q.p50<=0 THEN 'missing_quote'
                            WHEN o.deal_price<q.p50/3 OR o.deal_price>3*q.p50 THEN 'anomalous'
                            ELSE 'valid' END
                FROM t_order o JOIN t_item i ON i.id=o.item_id
                LEFT JOIN t_price_quote q ON q.id=o.price_quote_id AND q.item_id=i.id
                WHERE o.id=?
                """,id),attempt);
            long category=db.queryForObject("SELECT category_id FROM t_item WHERE id=?",Long.class,item);
            events.publishEvent(new TradeCompleted(category));
        }
        log(attempt,from,to,uid,action);
        return moved(id,to);
    }

    @Scheduled(fixedDelayString="${orders.sweep-ms:60000}")
    public void closeExpired() {
        var ids=db.queryForList("SELECT id FROM t_order WHERE status=10 AND created_at <= NOW()-INTERVAL ? HOUR ORDER BY id LIMIT 100",Long.class,timeoutHours);
        for (long id:ids) {
            try {
                transactions.executeWithoutResult(tx->{
                    if(db.update("UPDATE t_order SET status=50 WHERE id=? AND status=10 AND created_at<=NOW()-INTERVAL ? HOUR",id,timeoutHours)==0) return;
                    var order=find("SELECT item_id FROM t_order WHERE id=?",id);
                    var attempt=new Attempt(id,number(order,"item_id"),"expire",10,50,null);
                    itemStatus(attempt,2,1);
                    log(attempt,10,50,0,"expire");
                });
            } catch(RuntimeException error) {
                LoggerFactory.getLogger(OrderController.class).error("event=order_expiry_failed orderId={}",id,error);
            }
        }
    }

    private boolean sameMeetingTime(Object value,LocalDateTime time) {
        if(value==null) return false;
        if(value instanceof java.sql.Timestamp stamp) return stamp.toLocalDateTime().equals(time);
        return time.equals(value);
    }
    private void itemStatus(Attempt attempt,int from,int to) {
        checked(db.update("UPDATE t_item SET status=? WHERE id=? AND status=?",to,attempt.itemId(),from),attempt);
    }
    private void checked(int changed,Attempt attempt) {
        if(changed!=1) throw conflict(attempt,"state_changed",50002,"订单或商品状态已变化，请刷新后重试");
    }
    private ApiException conflict(Attempt attempt,String reason,int code,String message) {
        events.publishEvent(new OrderConflicts.Event(attempt,reason,message));
        return new ApiException(HttpStatus.CONFLICT,code,message);
    }
    private ApiResponse<?> moved(long id,int status) { return ApiResponse.ok(Map.of("id",id,"status",status)); }
    private void log(Attempt attempt,int from,int to,long uid,String event) {
        checked(db.update("INSERT INTO t_order_log(order_id,from_status,to_status,operator_id,event_type) VALUES(?,?,?,?,?)",
                attempt.orderId(),from,to,uid,event),attempt);
    }
    private void participant(Map<String,Object> order,long uid) {
        if (uid!=number(order,"buyer_id") && uid!=number(order,"seller_id"))
            throw new ApiException(HttpStatus.FORBIDDEN,50004,"无权访问该订单");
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

package edu.fit.trade.review;

import edu.fit.trade.common.*;
import edu.fit.trade.user.Sessions;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class CommunityController {
    private final JdbcTemplate db;
    private final Sessions sessions;
    private final CreditService credit;
    private final TransactionTemplate transactions;
    private static final String WINDOW_OPEN="CURRENT_TIMESTAMP < DATE_ADD(COALESCE(finished_at,updated_at), INTERVAL 7 DAY)";
    public CommunityController(JdbcTemplate db,Sessions sessions,CreditService credit,TransactionTemplate transactions) {
        this.db=db; this.sessions=sessions; this.credit=credit; this.transactions=transactions;
    }
    record Review(Long orderId,Integer score,String content) {}

    @PostMapping("/reviews")
    @Transactional
    public ApiResponse<?> review(@RequestHeader(value="Authorization",required=false) String auth,@RequestBody Review review) {
        if (review.orderId==null) throw new ApiException("请选择订单");
        return save(auth,review.orderId,review);
    }

    @PostMapping("/orders/{id}/reviews")
    @Transactional
    public ApiResponse<?> legacy(@RequestHeader(value="Authorization",required=false) String auth,@PathVariable long id,@RequestBody Review review) {
        return save(auth,id,review);
    }

    private ApiResponse<?> save(String auth,long id,Review review) {
        long user=sessions.require(auth).id();
        if (review.score==null || review.score<1 || review.score>5) throw new ApiException("评分需为1至5星");
        if (review.content!=null && review.content.length()>200) throw new ApiException("评价最多200字");
        if(review.content!=null && db.queryForObject("SELECT EXISTS(SELECT 1 FROM t_block_word WHERE LOCATE(name,?)>0)",Integer.class,review.content)==1)
            throw new ApiException("内容含敏感词，请修改");
        var orders=db.queryForList("SELECT buyer_id,seller_id,status,IF("+WINDOW_OPEN+",1,0) review_open FROM t_order WHERE id=? FOR UPDATE",id);
        if (orders.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"订单不存在");
        var order=orders.get(0);
        long buyer=((Number)order.get("buyer_id")).longValue(),seller=((Number)order.get("seller_id")).longValue();
        if (user!=buyer && user!=seller) throw new ApiException(HttpStatus.FORBIDDEN,"无权评价该订单");
        if (((Number)order.get("status")).intValue()!=30) throw new ApiException("仅已完成订单可评价");
        if (((Number)order.get("review_open")).intValue()==0) throw new ApiException("评价期已过，未评价的一方视为默认好评");
        long target=user==buyer?seller:buyer;
        try {
            db.update("INSERT INTO t_review(order_id,reviewer_id,reviewee_id,score,content) VALUES(?,?,?,?,?)",
                    id,user,target,review.score,review.content);
        } catch (DuplicateKeyException e) { throw new ApiException(HttpStatus.CONFLICT,"该订单你已评价过"); }
        int amount=review.score>=4?2:review.score<=2?-5:0;
        if(amount!=0) credit.change(target,amount,"收到交易评价","review",id);
        return ApiResponse.ok(Map.of("created",true));
    }

    @Scheduled(fixedDelayString="${reviews.sweep-ms:60000}")
    public void defaultExpiredReviews() {
        var orders=db.queryForList("""
                SELECT id FROM t_order o WHERE status=30 AND finished_at<=NOW()-INTERVAL 7 DAY
                AND (NOT EXISTS (SELECT 1 FROM t_review r WHERE r.order_id=o.id AND r.reviewer_id=o.buyer_id)
                     OR NOT EXISTS (SELECT 1 FROM t_review r WHERE r.order_id=o.id AND r.reviewer_id=o.seller_id))
                ORDER BY finished_at,id LIMIT 100
                """,Long.class);
        for (long id:orders) transactions.executeWithoutResult(tx->{
            var candidates=db.queryForList("SELECT buyer_id,seller_id FROM t_order WHERE id=? AND status=30 AND NOT ("+WINDOW_OPEN+") FOR UPDATE",id);
            if (candidates.isEmpty()) return;
            var order=candidates.get(0);
            long buyer=((Number)order.get("buyer_id")).longValue(),seller=((Number)order.get("seller_id")).longValue();
            addDefault(id,Math.max(buyer,seller),Math.min(buyer,seller));
            addDefault(id,Math.min(buyer,seller),Math.max(buyer,seller));
        });
    }

    private void addDefault(long order,long reviewer,long recipient) {
        int created=db.update("""
                INSERT IGNORE INTO t_review(order_id,reviewer_id,reviewee_id,score,content,is_default)
                VALUES(?,?,?,5,'默认好评',TRUE)
                """,order,reviewer,recipient);
        if(created==1) credit.change(recipient,2,"交易默认好评","review",order);
    }

    @GetMapping("/users/{id}/reviews")
    public ApiResponse<?> reviews(@PathVariable long id) {
        return ApiResponse.ok(db.queryForList("SELECT id,score,content,is_default,created_at,UNIX_TIMESTAMP(created_at) AS epoch FROM t_review WHERE reviewee_id=? ORDER BY id DESC",id));
    }

    @GetMapping({"/credit/logs","/users/me/credit-logs"})
    public ApiResponse<?> logs(@RequestHeader(value="Authorization",required=false) String auth) {
        return ApiResponse.ok(db.queryForList("SELECT change_val,after_val,reason,created_at,UNIX_TIMESTAMP(created_at) AS created_epoch FROM t_credit_log WHERE user_id=? ORDER BY id DESC",sessions.require(auth).id()));
    }
}

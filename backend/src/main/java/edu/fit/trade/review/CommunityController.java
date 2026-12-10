package edu.fit.trade.review;

import edu.fit.trade.common.*;
import edu.fit.trade.user.Sessions;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class CommunityController {
    private final JdbcTemplate db;
    private final Sessions sessions;
    private final CreditService credit;
    public CommunityController(JdbcTemplate db,Sessions sessions,CreditService credit) {
        this.db=db; this.sessions=sessions; this.credit=credit;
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
        var orders=db.queryForList("SELECT buyer_id,seller_id,status FROM t_order WHERE id=?",id);
        if (orders.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"订单不存在");
        var order=orders.get(0);
        long buyer=((Number)order.get("buyer_id")).longValue(),seller=((Number)order.get("seller_id")).longValue();
        if (user!=buyer && user!=seller) throw new ApiException(HttpStatus.FORBIDDEN,"无权评价该订单");
        if (((Number)order.get("status")).intValue()!=30) throw new ApiException("仅已完成订单可评价");
        long target=user==buyer?seller:buyer;
        try {
            db.update("INSERT INTO t_review(order_id,reviewer_id,reviewee_id,score,content) VALUES(?,?,?,?,?)",
                    id,user,target,review.score,review.content);
        } catch (DuplicateKeyException e) { throw new ApiException("该订单你已评价过"); }
        int amount=review.score>=4?2:review.score<=2?-5:0;
        if(amount!=0) credit.change(target,amount,"收到交易评价","review",id);
        return ApiResponse.ok(Map.of("created",true));
    }

    @GetMapping("/users/{id}/reviews")
    public ApiResponse<?> reviews(@PathVariable long id) {
        return ApiResponse.ok(db.queryForList("SELECT id,score,content,created_at FROM t_review WHERE reviewee_id=? ORDER BY id DESC",id));
    }

    @GetMapping({"/credit/logs","/users/me/credit-logs"})
    public ApiResponse<?> logs(@RequestHeader(value="Authorization",required=false) String auth) {
        return ApiResponse.ok(db.queryForList("SELECT change_val,after_val,reason,created_at FROM t_credit_log WHERE user_id=? ORDER BY id DESC",sessions.require(auth).id()));
    }
}

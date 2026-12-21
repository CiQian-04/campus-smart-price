package edu.fit.trade.user;

import edu.fit.trade.common.*;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/users/me")
public class PersonalController {
    private final Sessions sessions;
    private final JdbcTemplate db;
    private final PasswordEncoder encoder;
    private static final String AUTH="Authorization";
    public PersonalController(Sessions sessions,JdbcTemplate db,PasswordEncoder encoder) {
        this.sessions=sessions; this.db=db; this.encoder=encoder;
    }

    record Password(String current,String replacement) {}
    @PutMapping("/password")
    public ApiResponse<?> password(@RequestHeader(value=AUTH,required=false) String auth,@RequestBody Password input) {
        var account=sessions.require(auth);
        sessions.limit("password",String.valueOf(account.id()),6,Duration.ofMinutes(10));
        String hash=db.queryForObject("SELECT password FROM t_user WHERE id=?",String.class,account.id());
        if(input.current==null || input.current.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72
                || !encoder.matches(input.current,hash)) throw new ApiException("当前密码错误");
        String next=input.replacement;
        if(next==null || next.length()<8 || next.isBlank() || next.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)
            throw new ApiException("新密码至少 8 位，最多 72 字节");
        if(encoder.matches(next,hash)) throw new ApiException("新密码不能和原密码相同");
        if(db.update("UPDATE t_user SET password=?,session_epoch=session_epoch+1 WHERE id=? AND session_epoch=? AND password=?",
                encoder.encode(next),account.id(),account.epoch(),hash)!=1)
            throw new ApiException(HttpStatus.CONFLICT,"账号已变化，请重新登录");
        return ApiResponse.ok(true);
    }

    @GetMapping("/notices")
    public ApiResponse<?> notices(@RequestHeader(value=AUTH,required=false) String auth,
                                  @RequestParam(defaultValue="0") long before) {
        long uid=sessions.require(auth).id();
        return ApiResponse.ok(Map.of("unread",db.queryForObject("SELECT COUNT(*) FROM t_notice WHERE user_id=? AND is_read=0",Long.class,uid),
                "chatUnread",db.queryForObject("""
                    SELECT COUNT(*) FROM t_conversation c JOIN t_message m ON m.conversation_id=c.id
                    WHERE (c.buyer_id=? OR c.seller_id=?) AND m.sender_id<>? AND m.is_read=0
                    """,Long.class,uid,uid,uid),
                "rows",db.queryForList("""
                    SELECT id,target,order_id,content,is_read,UNIX_TIMESTAMP(created_at) AS epoch
                    FROM t_notice WHERE user_id=? AND id<? ORDER BY id DESC LIMIT 30
                    """,uid,before>0?before:Long.MAX_VALUE)));
    }
    @PostMapping("/notices/read")
    public ApiResponse<?> read(@RequestHeader(value=AUTH,required=false) String auth,@RequestParam long id,
                               @RequestParam(defaultValue="false") boolean all) {
        long uid=sessions.require(auth).id();
        db.update("UPDATE t_notice SET is_read=1 WHERE user_id=? AND is_read=0 AND id"+(all?"<=?":"=?"),uid,id);
        return ApiResponse.ok(true);
    }

    @GetMapping("/quotes")
    public ApiResponse<?> quotes(@RequestHeader(value=AUTH,required=false) String auth) {
        return ApiResponse.ok(db.queryForList("""
            SELECT q.id,q.p10,q.p50,q.p90,q.source,q.model_version,c.name AS category,
              UNIX_TIMESTAMP(q.created_at) AS epoch, q.feature_json->>'$.original_price' AS original,
              q.feature_json->>'$.condition_lvl' AS grade,q.feature_json->>'$.used_months' AS months
            FROM t_price_quote q LEFT JOIN t_category c ON c.id=q.feature_json->>'$.category_id'
            WHERE q.user_id=? ORDER BY q.id DESC LIMIT 50
            """,sessions.require(auth).id()));
    }

    @GetMapping("/recommendations")
    public ApiResponse<?> recommendations(@RequestHeader(value=AUTH,required=false) String auth) {
        long uid=sessions.require(auth).id();
        return ApiResponse.ok(db.queryForList("""
            WITH signals AS (
              SELECT i.category_id,IF(s.favorite=1,4,0)+
                IF(s.visited_at>=NOW()-INTERVAL 30 DAY,1,0) weight
              FROM t_saved_item s JOIN t_item i ON i.id=s.item_id
              WHERE s.user_id=? AND i.seller_id<>?
              UNION ALL
              SELECT i.category_id,6 FROM t_order o JOIN t_item i ON i.id=o.item_id
              WHERE o.buyer_id=? AND o.status=30
            ), interests AS (
              SELECT category_id,SUM(weight) score FROM signals GROUP BY category_id
            )
            SELECT i.id,i.title,i.price,c.name category,COALESCE(p.score,0) affinity,
              (SELECT url FROM t_item_image WHERE item_id=i.id ORDER BY sort_no,id LIMIT 1) cover
            FROM t_item i JOIN t_user u ON u.id=i.seller_id JOIN t_category c ON c.id=i.category_id
            LEFT JOIN interests p ON p.category_id=i.category_id
            LEFT JOIN t_saved_item s ON s.item_id=i.id AND s.user_id=?
            WHERE i.status=1 AND u.status=0 AND i.seller_id<>? AND COALESCE(s.favorite,0)=0
            ORDER BY affinity DESC,s.visited_at IS NULL DESC,i.view_count DESC,i.published_at DESC,i.id DESC LIMIT 8
            """,uid,uid,uid,uid,uid));
    }

    @GetMapping("/saved")
    public ApiResponse<?> saved(@RequestHeader(value=AUTH,required=false) String auth,@RequestParam boolean favorites) {
        long uid=sessions.require(auth).id();
        return ApiResponse.ok(db.queryForList("""
            SELECT s.item_id,s.favorite,i.title,i.status,s.saved_price,
              IF(i.status IN (1,2,3),i.price,s.last_price) AS price,
              (i.status=1 AND u.status=0) AS available,
              UNIX_TIMESTAMP(IF(?,s.saved_at,s.visited_at)) AS epoch
            FROM t_saved_item s JOIN t_item i ON s.item_id=i.id JOIN t_user u ON i.seller_id=u.id
            WHERE s.user_id=? AND IF(?,s.favorite=1,s.visited_at IS NOT NULL)
            ORDER BY epoch DESC,s.item_id DESC LIMIT 100
            """,favorites,uid,favorites));
    }
    @DeleteMapping("/visits")
    @Transactional
    public ApiResponse<?> clear(@RequestHeader(value=AUTH,required=false) String auth) {
        long uid=sessions.require(auth).id();
        db.update("UPDATE t_saved_item SET visited_at=NULL WHERE user_id=? AND favorite=1",uid);
        db.update("DELETE FROM t_saved_item WHERE user_id=? AND favorite=0",uid);
        return ApiResponse.ok(true);
    }
    @PostMapping("/saved/{id}")
    @Transactional
    public ApiResponse<?> save(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id,
                               @RequestParam(required=false) Boolean favorite) {
        long uid=sessions.require(auth).id();
        if(Boolean.FALSE.equals(favorite)) {
            db.update("UPDATE t_saved_item SET favorite=0,saved_at=NULL,saved_price=NULL,last_price=NULL WHERE user_id=? AND item_id=?",uid,id);
            return ApiResponse.ok(false);
        }
        var prices=db.queryForList("""
            SELECT i.price FROM t_item i JOIN t_user u ON u.id=i.seller_id
            WHERE i.id=? AND i.status=1 AND u.status=0 FOR SHARE
            """,java.math.BigDecimal.class,id);
        if(prices.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"商品不可见");
        if(favorite==null)
            db.update("INSERT INTO t_saved_item(user_id,item_id,visited_at) VALUES(?,?,NOW()) ON DUPLICATE KEY UPDATE visited_at=NOW()",uid,id);
        else
            db.update("""
                INSERT INTO t_saved_item(user_id,item_id,favorite,saved_at,saved_price,last_price)
                VALUES(?,?,1,NOW(),?,?) ON DUPLICATE KEY UPDATE
                  saved_price=IF(favorite=1,saved_price,?),last_price=?,
                  saved_at=IF(favorite=1,saved_at,NOW()),favorite=1
                """,uid,id,prices.get(0),prices.get(0),prices.get(0),prices.get(0));
        return ApiResponse.ok(db.queryForObject("SELECT favorite FROM t_saved_item WHERE user_id=? AND item_id=?",Integer.class,uid,id)==1);
    }
}

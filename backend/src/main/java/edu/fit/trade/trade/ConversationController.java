package edu.fit.trade.trade;

import edu.fit.trade.common.*;
import edu.fit.trade.user.Sessions;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.Collections;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationController {
    private static final String AUTH="Authorization";
    private final JdbcTemplate db;
    private final Sessions sessions;
    public ConversationController(JdbcTemplate db,Sessions sessions) { this.db=db; this.sessions=sessions; }
    record Start(long itemId) {}
    record Message(String content) {}

    @PostMapping
    public ApiResponse<?> start(@RequestHeader(value=AUTH,required=false) String auth,@RequestBody Start input) {
        long buyer=sessions.require(auth).id();
        var items=db.queryForList("""
                SELECT i.seller_id FROM t_item i JOIN t_user u ON u.id=i.seller_id
                WHERE i.id=? AND i.status=1 AND u.status=0
                """,Long.class,input.itemId);
        if(items.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"商品不存在或不可见");
        long seller=items.get(0);
        if(buyer==seller) throw new ApiException("不能给自己发送消息");
        db.update("""
                INSERT INTO t_conversation(item_id,buyer_id,seller_id) VALUES(?,?,?)
                ON DUPLICATE KEY UPDATE id=id
                """,input.itemId,buyer,seller);
        return ApiResponse.ok(db.queryForMap("SELECT * FROM t_conversation WHERE item_id=? AND buyer_id=?",input.itemId,buyer));
    }
    @GetMapping
    public ApiResponse<?> list(@RequestHeader(value=AUTH,required=false) String auth) {
        long uid=sessions.require(auth).id();
        return ApiResponse.ok(db.queryForList("""
                SELECT c.*,i.title,i.price,i.campus,i.status AS item_status,u.nickname,
                       UNIX_TIMESTAMP(c.updated_at) AS updated_epoch,
                       (SELECT url FROM t_item_image WHERE item_id=i.id ORDER BY sort_no,id LIMIT 1) AS cover,
                       (SELECT content FROM t_message WHERE conversation_id=c.id ORDER BY id DESC LIMIT 1) last_msg,
                       (SELECT COUNT(*) FROM t_message WHERE conversation_id=c.id AND sender_id<>? AND is_read=0) unread
                FROM t_conversation c JOIN t_item i ON i.id=c.item_id
                JOIN t_user u ON u.id=IF(c.buyer_id=?,c.seller_id,c.buyer_id)
                WHERE c.buyer_id=? OR c.seller_id=? ORDER BY c.updated_at DESC,c.id DESC
                """,uid,uid,uid,uid));
    }
    @GetMapping("/{id}/messages")
    @Transactional
    public ResponseEntity<ApiResponse<?>> messages(@RequestHeader(value=AUTH,required=false) String auth,
                                   @PathVariable long id,@RequestParam(defaultValue="0") long before,
                                   @RequestParam(defaultValue="0") long after) {
        long uid=sessions.require(auth).id();
        participant(uid,id);
        if(before<0 || after<0 || (before>0 && after>0)) throw new ApiException("消息分页参数无效");
        boolean forward=after>0;
        String range=forward?"id>? ORDER BY id ASC":"id<? ORDER BY id DESC";
        long cursor=forward?after:(before>0?before:Long.MAX_VALUE);
        var messages=db.queryForList("""
                SELECT id,sender_id,content,created_at,UNIX_TIMESTAMP(created_at) AS sent_epoch
                FROM t_message WHERE conversation_id=? AND %s LIMIT 51
                """.formatted(range),id,cursor);
        boolean more=messages.size()>50;
        if(more) messages.remove(50);
        if(!forward) Collections.reverse(messages);
        if(!messages.isEmpty())
            db.update("""
                    UPDATE t_message SET is_read=1 WHERE conversation_id=? AND sender_id<>?
                    AND is_read=0 AND id BETWEEN ? AND ?
                    """,id,uid,messages.get(0).get("id"),messages.get(messages.size()-1).get("id"));
        return ResponseEntity.ok().header("X-Has-More",String.valueOf(more)).body(ApiResponse.ok(messages));
    }
    @PostMapping("/{id}/messages")
    @Transactional
    public ApiResponse<?> send(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id,@RequestBody Message input) {
        long uid=sessions.require(auth).id();
        participant(uid,id);
        if(input.content==null||input.content.isBlank()||input.content.length()>500)
            throw new ApiException("消息需为 1 至 500 字");
        if(input.content.matches("(?is).*(https?://|www\\.|[0-9]{9,}|微信\\s*[：:]).*"))
            throw new ApiException("请移除外链或联系方式");
        // Serialize sends in a thread before allocating IDs so a forward cursor cannot skip a late commit.
        db.update("UPDATE t_conversation SET updated_at=NOW() WHERE id=?",id);
        db.update("INSERT INTO t_message(conversation_id,sender_id,content) VALUES(?,?,?)",id,uid,input.content.strip());
        return ApiResponse.ok(Map.of("sent",true));
    }
    private void participant(long uid,long id) {
        if(db.queryForObject("SELECT COUNT(*) FROM t_conversation WHERE id=? AND (buyer_id=? OR seller_id=?)",
                Integer.class,id,uid,uid)==0) throw new ApiException(HttpStatus.FORBIDDEN,"无权访问此会话");
    }
}

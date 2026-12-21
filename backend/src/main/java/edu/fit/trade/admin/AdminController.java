package edu.fit.trade.admin;

import edu.fit.trade.common.*;
import edu.fit.trade.trade.OrderConflicts;
import edu.fit.trade.user.Sessions;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
public class AdminController {
    private static final String AUTH="Authorization";
    private final JdbcTemplate db;
    private final Sessions sessions;
    private final CreditService credit;
    private final OrderConflicts orderConflicts;

    public AdminController(JdbcTemplate db,Sessions sessions,CreditService credit,OrderConflicts orderConflicts) {
        this.db=db; this.sessions=sessions; this.credit=credit; this.orderConflicts=orderConflicts;
    }
    record Ban(Boolean banned) {}
    record Report(Integer targetType,Long targetId,Integer reasonType,String description) {}
    record Handle(Integer status,String remark) {}
    record Audit(Boolean approved,String reason) {}

    @GetMapping("/admin/order-conflicts")
    public ApiResponse<?> orderConflicts(@RequestHeader(value=AUTH,required=false) String auth,
                                          @RequestParam(defaultValue="7") int days) {
        sessions.admin(auth);
        if(!Set.of(1,7,30).contains(days)) throw new ApiException("请选择近 24 小时、7 天或 30 天");
        return ApiResponse.ok(orderConflicts.board(days));
    }
    @GetMapping("/admin/users")
    public ApiResponse<?> users(@RequestHeader(value=AUTH,required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("""
                SELECT id,student_no,nickname,auth_status,credit_score,deal_count,role,status,created_at
                FROM t_user ORDER BY id DESC LIMIT 200
                """));
    }
    @PostMapping("/admin/users/{id}/ban")
    @Transactional
    public ApiResponse<?> ban(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id,@RequestBody Ban input) {
        long admin=sessions.admin(auth).id();
        if(admin==id||input.banned==null) throw new ApiException("无法执行该封禁操作");
        var old=db.queryForList("SELECT status FROM t_user WHERE id=? FOR UPDATE",Integer.class,id);
        if(old.isEmpty()) throw new ApiException("用户不存在");
        int status=input.banned?1:0;
        if(db.update("UPDATE t_user SET session_epoch=session_epoch+IF(status<>?,1,0),status=? WHERE id=?",status,status,id)!=1)
            throw new ApiException(HttpStatus.NOT_FOUND,"用户不存在");
        log(admin,status==1?"ban":"unban","user",id,old.get(0),status);
        return ApiResponse.ok(Map.of("status",status));
    }

    @PostMapping({"/reports","/admin/reports"})
    public ApiResponse<?> report(@RequestHeader(value=AUTH,required=false) String auth,@RequestBody Report input) {
        long reporter=sessions.require(auth).id();
        if (input.targetType==null||input.targetId==null||input.reasonType==null||input.reasonType<1||input.reasonType>5
                ||(input.description!=null&&input.description.length()>300)) throw new ApiException("举报内容无效");
        long target=penalized(input.targetType,input.targetId);
        if(target==reporter) throw new ApiException("不能举报自己");
        db.update("INSERT INTO t_report(reporter_id,target_type,target_id,reason_type,description) VALUES(?,?,?,?,?)",
                reporter,input.targetType,input.targetId,input.reasonType,input.description);
        return ApiResponse.ok(true);
    }

    @GetMapping("/reports/mine")
    public ApiResponse<?> myReports(@RequestHeader(value=AUTH,required=false) String auth) {
        return ApiResponse.ok(db.queryForList("SELECT t_report.*,UNIX_TIMESTAMP(created_at) AS created_epoch FROM t_report WHERE reporter_id=? ORDER BY id DESC",sessions.require(auth).id()));
    }

    @GetMapping("/admin/reports")
    public ApiResponse<?> reports(@RequestHeader(value=AUTH,required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("""
                SELECT r.*,u.nickname reporter FROM t_report r JOIN t_user u ON u.id=r.reporter_id ORDER BY r.status,r.id DESC
                """));
    }

    @PostMapping({"/admin/reports/{id}","/admin/reports/{id}/handle"})
    @Transactional
    public ApiResponse<?> handle(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id,@RequestBody Handle input) {
        long admin=sessions.admin(auth).id();
        if(input.status==null||!Set.of(1,2).contains(input.status)||(input.remark!=null&&input.remark.length()>200))
            throw new ApiException("举报处理状态只能为成立或不成立");
        var reports=db.queryForList("SELECT target_type,target_id,status FROM t_report WHERE id=? FOR UPDATE",id);
        if(reports.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"举报不存在");
        var report=reports.get(0);
        if(((Number)report.get("status")).intValue()!=0) throw new ApiException("举报已处理");
        if(input.status==1) {
            long target=penalized(((Number)report.get("target_type")).intValue(),((Number)report.get("target_id")).longValue());
            credit.change(target,-15,"举报成立","report",id);
        }
        db.update("UPDATE t_report SET status=?,handler_id=?,handled_at=NOW(),handle_remark=? WHERE id=?",
                input.status,admin,input.remark,id);
        db.update("INSERT INTO t_notice(user_id,target,content) SELECT reporter_id,'profile',CONCAT(?, ' #',id) FROM t_report WHERE id=?","举报已处理，请查看结果",id);
        log(admin,"handle-report","report",id,0,input.status,input.remark);
        return ApiResponse.ok(true);
    }

    private long penalized(int type,long id) {
        String sql=switch(type) {
            case 1->"SELECT seller_id FROM t_item WHERE id=? AND status<>7";
            case 2->"SELECT id FROM t_user WHERE id=?";
            case 3->"SELECT reviewer_id FROM t_review WHERE id=? AND is_default=0";
            default->throw new ApiException("举报对象类型无效");
        };
        var targets=db.queryForList(sql,Long.class,id);
        if(targets.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"举报对象不存在");
        return targets.get(0);
    }

    @GetMapping("/admin/items")
    @Transactional(readOnly=true)
    public ResponseEntity<ApiResponse<?>> items(@RequestHeader(value=AUTH,required=false) String auth,
                                                @RequestParam(required=false) Integer status,
                                                @RequestParam(required=false) Long categoryId,
                                                @RequestParam(defaultValue="1") int page,
                                                @RequestParam(defaultValue="12") int size) {
        sessions.admin(auth);
        if(status!=null && status!=1 && status!=3) throw new ApiException("商品状态须为在售或已售");
        if(categoryId!=null && categoryId<1) throw new ApiException("商品分类编号无效");
        if(page<1 || size<1 || size>50) throw new ApiException("页码须大于零，每页最多 50 条商品");

        String categories="";
        var filter=new StringBuilder(" WHERE i.status IN (1,3)");
        var args=new ArrayList<Object>();
        if(categoryId!=null) {
            categories="""
                    WITH RECURSIVE selected_categories(id,depth) AS (
                        SELECT id,1 FROM t_category WHERE id=?
                        UNION ALL
                        SELECT c.id,p.depth+1 FROM t_category c JOIN selected_categories p ON c.parent_id=p.id WHERE p.depth<3
                    )
                    """;
            filter.append(" AND i.category_id IN (SELECT id FROM selected_categories)");
            args.add(categoryId);
        }
        if(status!=null) {
            filter.append(" AND i.status=?");
            args.add(status);
        }
        Long total=db.queryForObject(categories+"SELECT COUNT(*) FROM t_item i"+filter,Long.class,args.toArray());
        args.add(size);
        args.add((long)(page-1)*size);
        var rows=db.queryForList(categories+"""
                SELECT i.id,i.title,i.status,i.price,i.campus,i.published_at,c.name category_name,
                       (SELECT url FROM t_item_image WHERE item_id=i.id ORDER BY sort_no,id LIMIT 1) AS cover,
                       u.nickname seller_nickname,u.status seller_status,o.deal_price,
                       COALESCE(o.finished_at,o.updated_at) sold_at
                FROM t_item i
                LEFT JOIN t_category c ON c.id=i.category_id
                LEFT JOIN t_user u ON u.id=i.seller_id
                LEFT JOIN t_order o ON i.status=3 AND o.id=(
                    SELECT recent.id FROM t_order recent WHERE recent.item_id=i.id AND recent.status=30
                    ORDER BY recent.id DESC LIMIT 1
                )
                """+filter+" ORDER BY i.updated_at DESC,i.id DESC LIMIT ? OFFSET ?",args.toArray());
        return ResponseEntity.ok().header("X-Total-Count",String.valueOf(total)).body(ApiResponse.ok(rows));
    }

    @GetMapping("/admin/items/pending")
    public ApiResponse<?> pending(@RequestHeader(value=AUTH,required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("""
                SELECT i.*,u.nickname,(SELECT url FROM t_item_image WHERE item_id=i.id ORDER BY sort_no,id LIMIT 1) cover
                FROM t_item i JOIN t_user u ON u.id=i.seller_id WHERE i.status=5 ORDER BY i.updated_at
                """));
    }
    @PostMapping("/admin/items/{id}/audit")
    @Transactional
    public ApiResponse<?> audit(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id,@RequestBody Audit input) {
        long admin=sessions.admin(auth).id();
        if(input.approved==null || (input.reason!=null&&input.reason.length()>200)) throw new ApiException("审核结果或理由无效");
        int status=input.approved?1:6;
        if(db.update("UPDATE t_item SET status=?,reject_reason=?,published_at=IF(?=1,NOW(),published_at) WHERE id=? AND status=5",
                status,input.reason,status,id)!=1) throw new ApiException("商品不在待审核状态");
        db.update("INSERT INTO t_notice(user_id,target,content) SELECT seller_id,'mine',CONCAT(?, ' #',id) FROM t_item WHERE id=?",input.approved?"商品审核通过":"商品审核未通过",id);
          if(input.approved) {
              db.update("""
                  INSERT INTO t_notice(user_id,target,content)
                  SELECT s.user_id,'favorites',CONCAT('收藏降价 · ',i.title,' 从 ¥',s.last_price,' 降至 ¥',i.price)
                  FROM t_saved_item s JOIN t_item i ON i.id=s.item_id
                  WHERE s.item_id=? AND s.favorite=1 AND s.user_id<>i.seller_id AND i.price<s.last_price
                  """,id);
              db.update("""
                  UPDATE t_saved_item s JOIN t_item i ON i.id=s.item_id
                  SET s.last_price=i.price WHERE s.item_id=? AND s.favorite=1
                  """,id);
          }
          log(admin,"audit","item",id,5,status,input.reason);
        return ApiResponse.ok(Map.of("status",status));
    }

    @GetMapping("/admin/price-alerts")
    public ApiResponse<?> alerts(@RequestHeader(value=AUTH,required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("""
                SELECT * FROM (SELECT i.id,i.title,i.price,q.p10,q.p90,i.status,
                (SELECT COUNT(*) FROM t_price_change c WHERE c.item_id=i.id AND c.created_at>=NOW()-INTERVAL 7 DAY) changes7,

                CASE WHEN i.price<q.p10 THEN (q.p10-i.price)/NULLIF(q.p10,0)
                     WHEN i.price>q.p90 THEN (i.price-q.p90)/NULLIF(q.p90,0) ELSE 0 END deviation
                FROM t_item i JOIN t_price_quote q ON q.id=(SELECT id FROM t_price_quote WHERE item_id=i.id ORDER BY created_at DESC,id DESC LIMIT 1)
                WHERE i.status IN (1,5)) alerts WHERE deviation>.5 OR changes7>3 ORDER BY deviation DESC
                """));
    }
    @PostMapping("/admin/items/{id}/offline")
    @Transactional
    public ApiResponse<?> offline(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        long admin=sessions.admin(auth).id();
        if(db.update("UPDATE t_item SET status=4 WHERE id=? AND status=1",id)!=1)
            throw new ApiException("仅在售商品可下架");
        db.update("INSERT INTO t_notice(user_id,target,content) SELECT seller_id,'mine',CONCAT(?, ' #',id) FROM t_item WHERE id=?","商品已被管理员下架",id);
        log(admin,"offline","item",id,1,4);
        return ApiResponse.ok(true);
    }
    @GetMapping("/admin/model-versions")
    public ApiResponse<?> models(@RequestHeader(value=AUTH,required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("SELECT * FROM t_model_version ORDER BY first_seen DESC"));
    }

    private void log(long admin,String action,String target,long id,int before,int status,String... note) {
        db.update("INSERT INTO t_admin_log(admin_id,action,target_type,target_id,before_val,after_val) VALUES(?,?,?,?,JSON_OBJECT('status',?),JSON_OBJECT('status',?,'remark',?))",
                admin,action,target,id,before,status,note.length==0?null:note[0]);
    }
}

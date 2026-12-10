package edu.fit.trade.admin;

import edu.fit.trade.common.*;
import edu.fit.trade.user.Sessions;
import org.springframework.http.HttpStatus;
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

    public AdminController(JdbcTemplate db,Sessions sessions,CreditService credit) {
        this.db=db; this.sessions=sessions; this.credit=credit;
    }
    record Ban(Boolean banned) {}
    record Report(Integer targetType,Long targetId,Integer reasonType,String description) {}
    record Handle(Integer status,String remark) {}
    record Audit(Boolean approved,String reason) {}

    @GetMapping("/admin/dashboard")
    public ApiResponse<?> dashboard(@RequestHeader(value=AUTH,required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(Map.of(
                "onSale",count("SELECT COUNT(*) FROM t_item WHERE status=1"),
                "dealsToday",count("SELECT COUNT(*) FROM t_order WHERE status=30 AND DATE(updated_at)=CURDATE()"),
                "pendingReports",count("SELECT COUNT(*) FROM t_report WHERE status=0"),
                "pendingAuth",count("SELECT COUNT(*) FROM t_user_auth WHERE status=0"),
                "pendingItems",count("SELECT COUNT(*) FROM t_item WHERE status=5")));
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
        int status=input.banned?1:0;
        if(db.update("UPDATE t_user SET session_epoch=session_epoch+IF(status<>?,1,0),status=? WHERE id=?",status,status,id)!=1)
            throw new ApiException(HttpStatus.NOT_FOUND,"用户不存在");
        log(admin,status==1?"ban":"unban","user",id,status);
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
        return ApiResponse.ok(db.queryForList("SELECT * FROM t_report WHERE reporter_id=? ORDER BY id DESC",sessions.require(auth).id()));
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
        log(admin,"handle-report","report",id,input.status);
        return ApiResponse.ok(true);
    }

    private long penalized(int type,long id) {
        String sql=switch(type) {
            case 1->"SELECT seller_id FROM t_item WHERE id=? AND status<>7";
            case 2->"SELECT id FROM t_user WHERE id=?";
            case 3->"SELECT reviewee_id FROM t_review WHERE id=?";
            default->throw new ApiException("举报对象类型无效");
        };
        var targets=db.queryForList(sql,Long.class,id);
        if(targets.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"举报对象不存在");
        return targets.get(0);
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
        log(admin,"audit","item",id,status);
        return ApiResponse.ok(Map.of("status",status));
    }

    @GetMapping("/admin/price-alerts")
    public ApiResponse<?> alerts(@RequestHeader(value=AUTH,required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("""
                SELECT * FROM (SELECT i.id,i.title,i.price,q.p10,q.p90,
                CASE WHEN i.price<q.p10 THEN (q.p10-i.price)/NULLIF(q.p10,0)
                     WHEN i.price>q.p90 THEN (i.price-q.p90)/NULLIF(q.p90,0) ELSE 0 END deviation
                FROM t_item i JOIN t_price_quote q ON q.id=(SELECT id FROM t_price_quote WHERE item_id=i.id ORDER BY created_at DESC,id DESC LIMIT 1)
                WHERE i.status=1) alerts WHERE deviation>.5 ORDER BY deviation DESC
                """));
    }
    @PostMapping("/admin/items/{id}/offline")
    @Transactional
    public ApiResponse<?> offline(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        long admin=sessions.admin(auth).id();
        if(db.update("UPDATE t_item SET status=4 WHERE id=? AND status=1",id)!=1)
            throw new ApiException("仅在售商品可下架");
        log(admin,"offline","item",id,4);
        return ApiResponse.ok(true);
    }
    @GetMapping("/admin/model-versions")
    public ApiResponse<?> models(@RequestHeader(value=AUTH,required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("SELECT * FROM t_model_version ORDER BY first_seen DESC"));
    }

    private Integer count(String sql) { return db.queryForObject(sql,Integer.class); }
    private void log(long admin,String action,String target,long id,int status) {
        db.update("INSERT INTO t_admin_log(admin_id,action,target_type,target_id,after_val) VALUES(?,?,?,?,JSON_OBJECT('status',?))",
                admin,action,target,id,status);
    }
}

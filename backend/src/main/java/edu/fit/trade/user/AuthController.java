package edu.fit.trade.user;

import edu.fit.trade.common.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.time.Duration;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
public class AuthController {
    private final JdbcTemplate db;
    private final PasswordEncoder encoder;
    private final Sessions sessions;

    public AuthController(JdbcTemplate db, PasswordEncoder encoder, Sessions sessions) {
        this.db = db;
        this.encoder = encoder;
        this.sessions = sessions;
    }

    record Register(String studentNo,String password,String nickname,String campusEmail) {}
    record Login(String studentNo,String password) {}
    record Refresh(String refreshToken) {}
    record Apply(String realName,String cardImage) {}
    record Audit(Integer status,String reason) {}

    @PostMapping("/auth/register")
    public ApiResponse<?> register(@RequestBody Register r) {
        if (r.studentNo == null || !r.studentNo.matches("[a-zA-Z0-9_-]{2,20}")
                || r.password == null || r.password.length()<8 || r.password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72
                || r.nickname == null || r.nickname.strip().length()<2 || r.nickname.strip().length()>12
                || r.campusEmail == null || r.campusEmail.length()>64
                || !r.campusEmail.matches("(?i)^[^@\\s]+@[^@\\s]+\\.edu(?:\\.[a-z]{2,})?$"))
            throw new ApiException("请检查学号、校园邮箱、昵称以及密码长度");
        try {
            db.update("INSERT INTO t_user(student_no,password,nickname,campus_email) VALUES(?,?,?,?)",
                    r.studentNo,encoder.encode(r.password),r.nickname.strip(),r.campusEmail);
        } catch (DuplicateKeyException e) { throw new ApiException("学号或邮箱已被注册"); }
        return ApiResponse.ok(Map.of("registered",true));
    }

    @PostMapping("/auth/login")
    public ApiResponse<?> login(@RequestBody Login r,HttpServletRequest request) {
        sessions.limit("login",request.getRemoteAddr(),5,Duration.ofMinutes(1));
        var rows = db.queryForList("SELECT id,password FROM t_user WHERE student_no=?",r.studentNo);
        if (rows.isEmpty() || r.password == null || !encoder.matches(r.password,(String)rows.get(0).get("password")))
            throw new ApiException(HttpStatus.UNAUTHORIZED,"学号或密码错误");
        return ApiResponse.ok(sessions.issue(sessions.account(((Number) rows.get(0).get("id")).longValue())));
    }

    @PostMapping("/auth/refresh")
    public ApiResponse<?> refresh(@RequestBody Refresh r) { return ApiResponse.ok(sessions.refresh(r.refreshToken)); }

    @PostMapping("/auth/logout")
    public ApiResponse<?> logout(@RequestHeader(value="Authorization",required=false) String auth) {
        sessions.logout(auth);
        return ApiResponse.ok(true);
    }

    @GetMapping({"/auth/me","/users/me"})
    public ApiResponse<?> me(@RequestHeader(value="Authorization",required=false) String auth) {
        return ApiResponse.ok(db.queryForMap("""
                SELECT id,student_no,nickname,campus_email,auth_status,credit_score,deal_count,role,campus,
                (SELECT reject_reason FROM t_user_auth a WHERE a.user_id=u.id ORDER BY a.id DESC LIMIT 1) reject_reason
                FROM t_user u WHERE id=?
                """,sessions.require(auth).id()));
    }

    @PostMapping({"/auth/verification","/users/auth-apply"})
    @Transactional
    public ApiResponse<?> verify(@RequestHeader(value="Authorization",required=false) String auth,@RequestBody Apply apply) {
        long id=sessions.require(auth).id();
        if (apply.realName==null || apply.realName.isBlank() || apply.realName.length()>32
                || (apply.cardImage!=null && apply.cardImage.length()>255)) throw new ApiException("请填写有效的真实姓名");
        var user=db.queryForMap("SELECT auth_status,student_no FROM t_user WHERE id=? FOR UPDATE",id);
        if (!Set.of(0,3).contains(((Number)user.get("auth_status")).intValue()))
            throw new ApiException("认证处理中或已通过认证");
        db.update("INSERT INTO t_user_auth(user_id,real_name,student_no,card_image,status) VALUES(?,?,?,?,0)",
                id,apply.realName.strip(),user.get("student_no"),Objects.toString(apply.cardImage,""));
        db.update("UPDATE t_user SET auth_status=1 WHERE id=?",id);
        return ApiResponse.ok(Map.of("status","pending"));
    }

    @GetMapping({"/auth/admin/verifications","/admin/verifications"})
    public ApiResponse<?> verifications(@RequestHeader(value="Authorization",required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("""
                SELECT a.*,u.nickname FROM t_user_auth a JOIN t_user u ON u.id=a.user_id
                WHERE a.status=0 AND u.auth_status=1 ORDER BY a.id
                """));
    }

    @PostMapping({"/auth/admin/verifications/{id}","/admin/verifications/{id}"})
    @Transactional
    public ApiResponse<?> review(@RequestHeader(value="Authorization",required=false) String auth,@PathVariable long id,@RequestBody Audit audit) {
        long admin=sessions.admin(auth).id();
        if (audit.status==null || !Set.of(1,2).contains(audit.status) || (audit.reason!=null && audit.reason.length()>200))
            throw new ApiException("审核状态或原因无效");
        var users=db.queryForList("SELECT user_id FROM t_user_auth WHERE id=?",id);
        if (users.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"认证申请不存在");
        Object uid=users.get(0).get("user_id");
        int current=db.queryForObject("SELECT auth_status FROM t_user WHERE id=? FOR UPDATE", Integer.class,uid);
        if (current!=1 || db.update("UPDATE t_user_auth SET status=?,auditor_id=?,audited_at=NOW(),reject_reason=? WHERE id=? AND status=0",
                audit.status,admin,audit.reason,id)!=1) throw new ApiException("认证已处理");
        db.update("UPDATE t_user SET auth_status=? WHERE id=?",audit.status==1?2:3,uid);
        db.update("INSERT INTO t_admin_log(admin_id,action,target_type,target_id,after_val) VALUES(?,'verify','user',?,JSON_OBJECT('auth_status',?))",
                admin,uid,audit.status==1?2:3);
        return ApiResponse.ok(true);
    }
}

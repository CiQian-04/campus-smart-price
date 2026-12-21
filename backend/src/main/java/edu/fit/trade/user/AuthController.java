package edu.fit.trade.user;

import com.fasterxml.jackson.annotation.JsonAlias;
import edu.fit.trade.common.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.sql.Statement;
import java.util.*;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/v1")
public class AuthController {
    private static final String EMAIL_ATOM = "[A-Za-z0-9!#$%&'*+/=?^_\\x60{|}~-]+";
    private static final Pattern EMAIL = Pattern.compile(EMAIL_ATOM + "(?:\\." + EMAIL_ATOM
            + ")*@(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}");

    private final JdbcTemplate db;
    private final PasswordEncoder encoder;
    private final Sessions sessions;
    private final EmailVerification codes;

    public AuthController(JdbcTemplate db, PasswordEncoder encoder, Sessions sessions,EmailVerification codes) {
        this.codes=codes;
        this.db = db;
        this.encoder = encoder;
        this.sessions = sessions;
    }

    record Register(String studentNo,String password,String nickname,@JsonAlias("campusEmail") String email,String emailCode) {}
    @GetMapping("/auth/email-policy")
    public ApiResponse<?> policy(){return ApiResponse.ok(Map.of("required",codes.enabled(),"domain",codes.domain()));}

    record MailRequest(String email) {}
    @PostMapping("/auth/email-code")
    public ApiResponse<?> sendCode(@RequestBody MailRequest input,HttpServletRequest request) {
        String email=Objects.toString(input.email,"").strip();
        if(email.length()>64||!EMAIL.matcher(email).matches()) throw new ApiException("邮箱格式无效");
        codes.send(email,request.getRemoteAddr());
        return ApiResponse.ok(true);
    }
    record Login(String studentNo,String password) {}
    record Refresh(String refreshToken) {}
    record Audit(Integer status,String reason) {}

    @PostMapping(value="/auth/register", consumes=MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<?> register(@RequestBody Register r) {
        createAccount(r);
        return ApiResponse.ok(Map.of("registered",true,"verificationSubmitted",false));
    }

    @PostMapping(value="/auth/register", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    public ApiResponse<?> registerWithCard(@RequestPart("account") Register account,
                                         @RequestParam String realName,
                                         @RequestPart(value="photo",required=false) MultipartFile photo) {
        String name = validateRealName(realName);
        byte[] image = PhotoUpload.jpeg(photo);
        long userId = createAccount(account);
        submitVerification(userId,account.studentNo,name,image);
        return ApiResponse.ok(Map.of("registered",true,"verificationSubmitted",true));
    }

    private long createAccount(Register r) {
        if (r.studentNo == null || !r.studentNo.matches("[a-zA-Z0-9_-]{2,20}")) {
            throw new ApiException("学号须为 2–20 位英文字母、数字、下划线或短横线");
        }
        if (r.password == null || r.password.length() < 8
                || r.password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new ApiException("密码至少 8 位，UTF-8 编码最多 72 字节");
        }
        String nickname = validateNickname(r.nickname);
        String email = Objects.toString(r.email, "").strip();
        if (email.length() > 64 || !EMAIL.matcher(email).matches()) {
            throw new ApiException("请输入有效邮箱，例如 name@qq.com、name@163.com 或 name@gmail.com，最多 64 个字符");
        }
        codes.verify(email,r.emailCode);
        String hash = encoder.encode(r.password);
        var key = new GeneratedKeyHolder();
        try {
            db.update(c -> {
                var sql = c.prepareStatement(
                        "INSERT INTO t_user(student_no,password,nickname,campus_email) VALUES(?,?,?,?)",
                        Statement.RETURN_GENERATED_KEYS);
                sql.setString(1,r.studentNo);
                sql.setString(2,hash);
                sql.setString(3,nickname);
                sql.setString(4,email);
                return sql;
            },key);
        } catch (DuplicateKeyException e) { throw new ApiException(HttpStatus.CONFLICT,20001,"学号或邮箱已被注册"); }
        return Objects.requireNonNull(key.getKey()).longValue();
    }

    @PostMapping("/auth/login")
    public ApiResponse<?> login(@RequestBody Login r,HttpServletRequest request) {
        String account=Objects.toString(r.studentNo,"");
        String identity=account.matches("[a-zA-Z0-9_-]{2,20}") ? account.toLowerCase(Locale.ROOT) : "invalid";
        String key=request.getRemoteAddr()+":"+identity;
        sessions.checkLoginFailures(key);
        var rows = db.queryForList("SELECT id,password FROM t_user WHERE student_no=?",r.studentNo);
        if (rows.isEmpty() || r.password == null || r.password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72
                || !encoder.matches(r.password,(String)rows.get(0).get("password"))) {
            sessions.recordLoginFailure(key);
            throw new ApiException(HttpStatus.UNAUTHORIZED,"学号或密码错误");
        }
        Sessions.Account user=sessions.account(((Number) rows.get(0).get("id")).longValue());
        sessions.clearLoginFailures(key);
        return ApiResponse.ok(sessions.issue(user));
    }

    @PostMapping("/auth/refresh")
    public ApiResponse<?> refresh(@RequestBody Refresh r) { return ApiResponse.ok(sessions.refresh(r.refreshToken)); }

    @PostMapping("/auth/logout")
    public ApiResponse<?> logout(@RequestHeader(value="Authorization",required=false) String auth) {
        sessions.logout(auth);
        return ApiResponse.ok(true);
    }

    private static String validateNickname(String value) {
        String nickname = Objects.toString(value, "").strip();
        if (nickname.length() < 2 || nickname.length() > 12)
            throw new ApiException("昵称须为 2–12 个字符，首尾空白不计");
        return nickname;
    }

    record Profile(String nickname, String campus,String contact) {}

    @GetMapping("/users/{id}/public")
    public ApiResponse<?> publicProfile(@PathVariable long id) {
        var rows=db.queryForList("""
            SELECT u.id,u.nickname,u.credit_score,u.deal_count,u.auth_status=2 verified,p.avatar IS NOT NULL has_avatar
            FROM t_user u LEFT JOIN t_profile_extra p ON p.user_id=u.id WHERE u.id=? AND u.status=0
            """,id);
        if(rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"用户不存在");
        return ApiResponse.ok(rows.get(0));
    }

    @GetMapping("/users/{id}/avatar")
    public ResponseEntity<byte[]> avatar(@PathVariable long id) {
        var images=db.queryForList("SELECT avatar FROM t_profile_extra JOIN t_user ON id=user_id WHERE id=? AND status=0 AND avatar IS NOT NULL",byte[].class,id);
        if(images.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"暂无头像");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG).body(images.get(0));
    }

    @PostMapping("/users/me/avatar")
    public ApiResponse<?> uploadAvatar(@RequestHeader("Authorization") String auth,@RequestPart MultipartFile photo) {
        long uid=sessions.require(auth).id();
        if(photo.getSize()>2097152) throw new ApiException("头像不能超过 2 MB");
        db.update("INSERT INTO t_profile_extra(user_id,avatar) VALUES(?,?) ON DUPLICATE KEY UPDATE avatar=VALUES(avatar)",uid,PhotoUpload.jpeg(photo));
        return ApiResponse.ok(true);
    }


    @Transactional
    @PutMapping("/users/me/profile")
    public ApiResponse<?> updateProfile(@RequestHeader(value="Authorization",required=false) String auth,
                                        @RequestBody Profile profile) {
        long uid=sessions.require(auth).id();
        String nickname=validateNickname(profile.nickname);
        String campus=Objects.toString(profile.campus,"").strip();
        if (!Set.of("","马尾校区","连江校区").contains(campus))
            throw new ApiException("请选择马尾校区或连江校区");
        if(db.queryForObject("SELECT COUNT(*) FROM t_user WHERE nickname=? AND id<>?",Integer.class,nickname,uid)>0
            && !nickname.equals(db.queryForObject("SELECT nickname FROM t_user WHERE id=?",String.class,uid)))
            throw new ApiException("该昵称已被使用");
        if(profile.contact!=null) {
            if(profile.contact.length()>80) throw new ApiException("联系方式最多 80 字");
            db.update("INSERT INTO t_profile_extra(user_id,contact) VALUES(?,?) ON DUPLICATE KEY UPDATE contact=VALUES(contact)",uid,profile.contact.strip());
        }
        db.update("UPDATE t_user SET nickname=?,campus=? WHERE id=?",nickname,campus.isEmpty()?null:campus,uid);
        return ApiResponse.ok(true);
    }

    @GetMapping("/users/me/overview")
    public ApiResponse<?> overview(@RequestHeader(value="Authorization",required=false) String auth) {
        long uid=sessions.require(auth).id();
        return ApiResponse.ok(db.queryForMap("""
            SELECT COUNT(CASE WHEN status=10 THEN 1 END) AS pending,
                   COUNT(CASE WHEN status=20 THEN 1 END) AS meeting,
                   (SELECT COUNT(*) FROM t_item WHERE seller_id=? AND status=1) AS selling,
                   (SELECT COUNT(*) FROM t_message m JOIN t_conversation c ON c.id=m.conversation_id
                    WHERE (c.buyer_id=? OR c.seller_id=?) AND m.sender_id<>? AND m.is_read=0) AS unread
            FROM t_order WHERE (buyer_id=? OR seller_id=?) AND status IN (10,20)
            """,uid,uid,uid,uid,uid,uid));
    }

    @GetMapping({"/auth/me","/users/me"})
    public ApiResponse<?> me(@RequestHeader(value="Authorization",required=false) String auth) {
        return ApiResponse.ok(db.queryForMap("""
                SELECT (SELECT contact FROM t_profile_extra WHERE user_id=u.id) contact,
                EXISTS(SELECT 1 FROM t_profile_extra WHERE user_id=u.id AND avatar IS NOT NULL) has_avatar,
                id,student_no,nickname,campus_email AS email,campus_email,auth_status,credit_score,deal_count,role,campus,
                (SELECT reject_reason FROM t_user_auth a WHERE a.user_id=u.id ORDER BY a.id DESC LIMIT 1) reject_reason
                FROM t_user u WHERE id=?
                """,sessions.require(auth).id()));
    }

    @PostMapping(value={"/auth/verification","/users/auth-apply"}, consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    public ApiResponse<?> verify(@RequestHeader(value="Authorization",required=false) String auth,
                                 @RequestParam String realName,
                                 @RequestPart(value="photo",required=false) MultipartFile photo) {
        long id=sessions.require(auth).id();
        String name=validateRealName(realName);
        byte[] image=PhotoUpload.jpeg(photo);
        var user=db.queryForMap("SELECT auth_status,student_no FROM t_user WHERE id=? FOR UPDATE",id);
        if (!Set.of(0,3).contains(((Number)user.get("auth_status")).intValue()))
            throw new ApiException("认证处理中或已通过认证");
        submitVerification(id,(String)user.get("student_no"),name,image);
        return ApiResponse.ok(Map.of("status","pending"));
    }

    private String validateRealName(String realName) {
        String name=Objects.toString(realName,"").strip();
        if (name.isEmpty() || name.length()>32) throw new ApiException("请填写 1–32 个字符的学生证姓名");
        return name;
    }

    private void submitVerification(long id,String studentNo,String realName,byte[] photo) {
        var key=new GeneratedKeyHolder();
        db.update(c -> {
            var sql=c.prepareStatement(
                    "INSERT INTO t_user_auth(user_id,real_name,student_no,card_image,status) VALUES(?,?,?,'',0)",
                    Statement.RETURN_GENERATED_KEYS);
            sql.setLong(1,id);
            sql.setString(2,realName);
            sql.setString(3,studentNo);
            return sql;
        },key);
        db.update("INSERT INTO t_user_auth_photo(application_id,photo) VALUES(?,?)",
                Objects.requireNonNull(key.getKey()).longValue(),photo);
        db.update("UPDATE t_user SET auth_status=1 WHERE id=?",id);
    }

    @GetMapping({"/auth/admin/verifications","/admin/verifications"})
    public ApiResponse<?> verifications(@RequestHeader(value="Authorization",required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("""
                SELECT a.id,a.user_id,a.real_name,a.student_no,a.status,a.created_at,u.nickname,
                       EXISTS(SELECT 1 FROM t_user_auth_photo p WHERE p.application_id=a.id) AS has_photo
                FROM t_user_auth a JOIN t_user u ON u.id=a.user_id
                WHERE a.status=0 AND u.auth_status=1 ORDER BY a.id
                """));
    }

    @GetMapping(value="/admin/verifications/{id}/photo", produces=MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> verificationPhoto(@RequestHeader(value="Authorization",required=false) String auth,
                                                     @PathVariable long id) {
        sessions.admin(auth);
        var photos=db.query("""
                SELECT p.photo FROM t_user_auth_photo p JOIN t_user_auth a ON a.id=p.application_id
                JOIN t_user u ON u.id=a.user_id WHERE a.id=? AND a.status=0 AND u.auth_status=1
                """,(rs,index)->rs.getBytes("photo"),id);
        if (photos.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"没有可查看的待审照片");
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options","nosniff").body(photos.get(0));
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
        db.update("INSERT INTO t_notice(user_id,target,content) VALUES(?,'profile',?)",uid,
                audit.status==1?"校园认证已通过，可以发布商品":"校园认证未通过，请查看审核意见");
        db.update("INSERT INTO t_admin_log(admin_id,action,target_type,target_id,before_val,after_val) VALUES(?,'verify','user',?,JSON_OBJECT('auth_status',1),JSON_OBJECT('auth_status',?))",
                admin,uid,audit.status==1?2:3);
        return ApiResponse.ok(true);
    }
}

package edu.fit.trade.admin;

import edu.fit.trade.common.*;
import edu.fit.trade.user.Sessions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/admin/manage")
public class Maintenance {
    private final JdbcTemplate db;
    private final Sessions sessions;
    public Maintenance(JdbcTemplate db,Sessions sessions){this.db=db;this.sessions=sessions;}
    private static final Map<String,String> TABLES=Map.of("categories","t_category","places","t_meet_place","words","t_block_word");
    record Entry(Long id,String name,String campus,long parent,int sort,boolean remove) {}

    @GetMapping("/{kind}")
    public ApiResponse<?> list(@RequestHeader("Authorization") String auth,@PathVariable String kind,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="") String q) {
        sessions.admin(auth);
        if(page<1 || q.length()>80) throw new ApiException("查询条件无效");
        if(kind.equals("logs")) return ApiResponse.ok(db.queryForList("""
            SELECT l.*,u.nickname FROM t_admin_log l LEFT JOIN t_user u ON u.id=l.admin_id
            WHERE LOCATE(?,CONCAT_WS(' ',action,target_type,target_id,admin_id,u.nickname))>0
            ORDER BY l.id DESC LIMIT 30 OFFSET ?
            """,q,(page-1)*30L));
        if(kind.equals("orders")) return ApiResponse.ok(db.queryForList("""
            SELECT id,order_no,item_id,buyer_id,seller_id,deal_price,status,meet_time,meet_place
            FROM t_order WHERE LOCATE(?,CONCAT_WS(' ',order_no,item_id,buyer_id,seller_id))>0
            ORDER BY id DESC LIMIT 30 OFFSET ?
            """,q,(page-1)*30L));
        if(!TABLES.containsKey(kind)) throw new ApiException("未知配置");
        return ApiResponse.ok(db.queryForList("SELECT * FROM "+TABLES.get(kind)+" ORDER BY id"));
    }

    private String snapshot(String table,long id) {
        String fields=switch(table){
            case "t_category" -> ",'parent',parent_id,'sort',sort_no,'level',level";
            case "t_meet_place" -> ",'campus',campus";
            default -> "";
        };
        var rows=db.queryForList("SELECT JSON_OBJECT('name',name"+fields+") FROM "+table+" WHERE id=? FOR UPDATE",String.class,id);
        if(rows.isEmpty()) throw new ApiException("记录不存在");
        return rows.get(0);
    }

    @Transactional
    @PostMapping("/{kind}")
    public ApiResponse<?> save(@RequestHeader("Authorization") String auth,@PathVariable String kind,@RequestBody Entry e) {
        long admin=sessions.admin(auth).id();
        String table=TABLES.get(kind);
        if(table==null) throw new ApiException("未知配置");
        long id=e.id==null?0:e.id;
        String before=id==0?null:snapshot(table,id);
        String name=Objects.toString(e.name,"").strip();
        if(e.remove){
            if(id==0) throw new ApiException("请选择删除对象");
            if(kind.equals("categories") && (db.queryForObject("SELECT COUNT(*) FROM t_category WHERE parent_id=?",Integer.class,id)>0 ||
                db.queryForObject("SELECT COUNT(*) FROM t_item WHERE category_id=?",Integer.class,id)>0))
                throw new ApiException("该品类仍有关联商品或子品类");
            db.update("DELETE FROM "+table+" WHERE id=?",id);
        } else {
            if(name.isEmpty()||name.length()>(kind.equals("places")?64:32)) throw new ApiException("名称为空或过长");
            switch(kind){
                case "categories" -> {
                    if(id!=0 && db.queryForObject("SELECT parent_id FROM t_category WHERE id=?",Long.class,id)!=e.parent)
                        throw new ApiException("已有品类不可调整上级");
                    var parents=db.queryForList("SELECT level FROM t_category WHERE id=? FOR UPDATE",Integer.class,e.parent);
                    if(e.parent!=0 && (parents.isEmpty()||parents.get(0)>=3)) throw new ApiException("上级品类不存在或层级超过三级");
                    if(db.queryForObject("SELECT COUNT(*) FROM t_category WHERE name=? AND parent_id=? AND id<>?",Integer.class,name,e.parent,id)>0)
                        throw new ApiException("同级名称重复");
                    if(id==0) db.update("INSERT INTO t_category(name,parent_id,level,sort_no) VALUES(?,?,?,?)",name,e.parent,e.parent==0?1:parents.get(0)+1,e.sort);
                    else db.update("UPDATE t_category SET name=?,sort_no=? WHERE id=?",name,e.sort,id);
                }
                case "places" -> {
                    if(!"马尾校区".equals(e.campus)&&!"连江校区".equals(e.campus)) throw new ApiException("校区无效");
                    if(db.queryForObject("SELECT COUNT(*) FROM t_meet_place WHERE name=? AND campus=? AND id<>?",Integer.class,name,e.campus,id)>0)
                        throw new ApiException("地点重复");
                    if(id==0) db.update("INSERT INTO t_meet_place(name,campus) VALUES(?,?)",name,e.campus);
                    else db.update("UPDATE t_meet_place SET name=?,campus=? WHERE id=?",name,e.campus,id);
                }
                case "words" -> {
                    if(id==0) db.update("INSERT INTO t_block_word(name) VALUES(?)",name);
                    else db.update("UPDATE t_block_word SET name=? WHERE id=?",name,id);
                }
            }
            if(id==0) id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        }
        db.update("INSERT INTO t_admin_log(admin_id,action,target_type,target_id,before_val,after_val) VALUES(?,?,?,?,?,?)",
            admin,e.remove?"delete":before==null?"create":"update",kind,id,before,e.remove?null:snapshot(table,id));
        return ApiResponse.ok(id);
    }
}

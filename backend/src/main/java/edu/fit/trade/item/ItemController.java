package edu.fit.trade.item;

import com.fasterxml.jackson.annotation.JsonAlias;
import edu.fit.trade.common.*;
import edu.fit.trade.pricing.PricingService;
import edu.fit.trade.user.Sessions;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.sql.Statement;
import java.time.Duration;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
public class ItemController {
    private static final String AUTH="Authorization";
    private static final String AVAILABLE="i.status=1 AND u.status=0";
    private static final String FROM=" FROM t_item i JOIN t_user u ON u.id=i.seller_id ";
    private static final String SELECT="""
            SELECT i.*,u.nickname seller_nickname,u.credit_score,
                (SELECT url FROM t_item_image WHERE item_id=i.id ORDER BY sort_no,id LIMIT 1) cover
            """+FROM;
    private final JdbcTemplate db;
    private final PricingService pricing;
    private final Sessions sessions;
    private final TransactionTemplate tx;

    public ItemController(JdbcTemplate db,PricingService pricing,Sessions sessions,TransactionTemplate tx) {
        this.db=db; this.pricing=pricing; this.sessions=sessions; this.tx=tx;
    }

    record Item(Long categoryId,String title,String description,String brand,BigDecimal originalPrice,BigDecimal price,
                @JsonAlias("conditionLevel") Integer conditionLvl,Integer usedMonths,Integer accessories,Boolean inWarranty,
                String campus,List<String> images,Long draftId,Long quoteId) {
        Item {
            if(title!=null) title=title.strip();
        }
    }

    @GetMapping({"/items","/search/items"})
    @Transactional(readOnly=true)
    public ResponseEntity<ApiResponse<?>> list(@RequestParam(defaultValue="") String q,@RequestParam(required=false) Long categoryId,
                               @RequestParam(required=false) BigDecimal minPrice,@RequestParam(required=false) BigDecimal maxPrice,
                               @RequestParam(required=false) Integer conditionLevel,@RequestParam(required=false) String campus,
                               @RequestParam(defaultValue="latest") String sort,@RequestParam(required=false) Integer days,
                               @RequestParam(defaultValue="1") int page) {
        if((minPrice!=null && minPrice.signum()<0)||(maxPrice!=null && maxPrice.signum()<0))
            throw new ApiException("价格不能为负数");
        if(minPrice!=null && maxPrice!=null && minPrice.compareTo(maxPrice)>0)
            throw new ApiException("最低价不能高于最高价");
        if(conditionLevel!=null && (conditionLevel<1||conditionLevel>5)) throw new ApiException("请选择有效成色");
        String order=switch(sort) {
            case "latest" -> "i.published_at DESC,i.id DESC";
            case "priceAsc" -> "i.price ASC,i.id DESC";
            case "priceDesc" -> "i.price DESC,i.id DESC";
            default -> throw new ApiException("不支持该排序方式");
        };
        String prefix="";
        StringBuilder sql=new StringBuilder(" WHERE "+AVAILABLE);
        List<Object> args=new ArrayList<>();
        if(days!=null) {
            if(!Set.of(1,7,30).contains(days)) throw new ApiException("发布时间范围无效");
            sql.append(" AND i.published_at>=DATE_SUB(NOW(),INTERVAL ? DAY)");
            args.add(days);
        }
        if(!q.isBlank()) for(String term:q.strip().split("[\\s　]+")) {
            sql.append(" AND (i.title LIKE ? ESCAPE '!' OR i.description LIKE ? ESCAPE '!')");
            args.add(like(term)); args.add(like(term));
        }
        if(categoryId!=null) {
            prefix="""
                    WITH RECURSIVE selected_categories(id,depth) AS (
                      SELECT id,1 FROM t_category WHERE id=?
                      UNION ALL
                      SELECT c.id,p.depth+1 FROM t_category c JOIN selected_categories p ON c.parent_id=p.id WHERE p.depth<3
                    )
                    """;
            sql.append(" AND i.category_id IN (SELECT id FROM selected_categories)");
            args.add(0,categoryId);
        }
        if(minPrice!=null) { sql.append(" AND i.price>=?"); args.add(minPrice); }
        if(maxPrice!=null) { sql.append(" AND i.price<=?"); args.add(maxPrice); }
        if(conditionLevel!=null) { sql.append(" AND i.condition_lvl=?"); args.add(conditionLevel); }
        if(campus!=null&&!campus.isBlank()) { sql.append(" AND i.campus=?"); args.add(campus); }
        return itemPage(prefix,sql.toString(),args,order,page,20);
    }

    private ResponseEntity<ApiResponse<?>> itemPage(String prefix,String filter,List<Object> args,String order,int page,int size) {
        if(page<1) throw new ApiException("页码须大于零");
        Long total=db.queryForObject(prefix+"SELECT COUNT(*)"+FROM+filter,Long.class,args.toArray());
        args.add(size);
        args.add((long)(page-1)*size);
        var rows=db.queryForList(prefix+SELECT+filter+" ORDER BY "+order+" LIMIT ? OFFSET ?",args.toArray());
        if(size==12 && !rows.isEmpty()) {
            var byId=new HashMap<Long,List<String>>();
            for(var row:rows) {
                List<String> photos=new ArrayList<>();
                byId.put(((Number)row.get("id")).longValue(),photos);
                row.put("images",photos);
            }
            db.query("SELECT item_id,url FROM t_item_image WHERE item_id IN ("+
                String.join(",",Collections.nCopies(rows.size(),"?"))+") ORDER BY sort_no,id",
                (org.springframework.jdbc.core.RowCallbackHandler)rs->byId.get(rs.getLong(1)).add(rs.getString(2)),byId.keySet().toArray());
        }
        return ResponseEntity.ok().header("X-Total-Count",String.valueOf(total)).body(ApiResponse.ok(rows));
    }

    @GetMapping("/categories/tree")
    public ApiResponse<?> categories() {
        return ApiResponse.ok(db.queryForList("""
                SELECT c.*,(SELECT COUNT(*) FROM t_item i JOIN t_user u ON u.id=i.seller_id
                            WHERE i.category_id=c.id AND i.status=1 AND u.status=0) item_count
                FROM t_category c ORDER BY c.sort_no,c.id
                """));
    }

    @GetMapping("/search/suggest")
    public ApiResponse<?> suggest(@RequestParam(defaultValue="") String q) {
        String needle=q.strip().toLowerCase(Locale.ROOT);
        if(needle.isEmpty()||needle.length()>80) return ApiResponse.ok(List.of());
        var titles=db.queryForList(
                "SELECT i.title FROM t_item i JOIN t_user u ON u.id=i.seller_id WHERE "+AVAILABLE+
                " AND i.title LIKE ? ESCAPE '!' ORDER BY i.id DESC LIMIT 200",
                String.class,like(needle));
        Map<String,Integer> counts=new HashMap<>();
        for(String title:titles) {
            var unique=new HashSet<String>();
            for(String word:title.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
                if(!word.contains(needle)) continue;
                if(word.matches("\\p{IsHan}+")) {
                    for(int length=Math.min(4,word.length());length>=Math.max(2,needle.length());length--)
                        for(int start=0;start+length<=word.length();start++) {
                            String phrase=word.substring(start,start+length);
                            if(phrase.contains(needle)) unique.add(phrase);
                        }
                } else unique.add(word);
            }
            unique.forEach(word->counts.merge(word,1,Integer::sum));
        }
        return ApiResponse.ok(counts.keySet().stream().sorted(Comparator
                .comparingInt((String word)->counts.get(word)).reversed()
                .thenComparingInt(String::length).thenComparing(Comparator.naturalOrder())).limit(8).toList());
    }

    @GetMapping("/items/mine")
    @Transactional(readOnly=true)
    public ResponseEntity<ApiResponse<?>> mine(@RequestHeader(value=AUTH,required=false) String auth,
                               @RequestParam(required=false) Integer status,
                               @RequestParam(defaultValue="") String q,
                               @RequestParam(defaultValue="1") int page) {
        var args=new ArrayList<Object>();
        args.add(sessions.require(auth).id());
        String filter=" WHERE i.seller_id=? AND i.status<>7";
        if(status!=null) {
            if(status<0 || status>6) throw new ApiException("商品状态无效");
            filter+=" AND i.status=?";
            args.add(status);
        }
        if(q.length()>80) throw new ApiException("搜索关键词最多 80 字");
        if(!q.isBlank()) {
            filter+=" AND LOCATE(?,i.title)>0";
            args.add(q.strip());
        }
        return itemPage("",filter,args,"i.updated_at DESC,i.id DESC",page,12);
    }

    @GetMapping("/items/{id}")
    public ApiResponse<?> detail(@PathVariable long id) {
        var item=one(SELECT+" WHERE i.id=? AND "+AVAILABLE,id);
        item.put("images",images(id));
        var ranges=db.queryForList("SELECT p10,p50,p90 FROM t_price_quote WHERE item_id=? ORDER BY created_at DESC,id DESC LIMIT 1",id);
        if(!ranges.isEmpty()) item.put("reference",ranges.get(0));
        db.update("UPDATE t_item SET view_count=view_count+1,updated_at=updated_at WHERE id=? AND status=1",id);
        return ApiResponse.ok(item);
    }

    @GetMapping("/items/{id}/similar")
    public ApiResponse<?> similar(@PathVariable long id) {
        var item=one(SELECT+" WHERE i.id=? AND "+AVAILABLE,id);
        return ApiResponse.ok(db.queryForList(SELECT+"""
                WHERE i.id<>? AND i.status=1 AND u.status=0 AND i.category_id=?
                ORDER BY ABS(i.condition_lvl-?),ABS(i.price-?),i.view_count DESC LIMIT 5
                """,id,item.get("category_id"),item.get("condition_lvl"),item.get("price")));
    }

    @PostMapping({"/price/estimate","/pricing/quote"})
    public ApiResponse<?> quote(@RequestHeader(value=AUTH,required=false) String auth,@RequestBody Map<String,Object> input) {
        long start=System.nanoTime(),user=sessions.require(auth).id();
        sessions.limit("estimate-hour",Long.toString(user),20,Duration.ofHours(1));
        var quote=pricing.estimate(input);
        return ApiResponse.ok(pricing.response(quote,pricing.save(user,null,quote),(System.nanoTime()-start)/1_000_000));
    }

    @GetMapping("/price/quotes/{id}")
    public ApiResponse<?> getQuote(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        return ApiResponse.ok(pricing.owned(id,sessions.require(auth).id()));
    }

    @PostMapping({"/items","/items/publish"})
    public ApiResponse<?> publish(@RequestHeader(value=AUTH,required=false) String auth,@RequestBody Item input) {
        var account=approved(auth);
        Item item=input;
        if(input.draftId!=null) {
            var draft=owned(account.id(),input.draftId,false);
            item=new Item(((Number)draft.get("category_id")).longValue(),(String)draft.get("title"),(String)draft.get("description"),
                    (String)draft.get("brand"),(BigDecimal)draft.get("original_price"),input.price,
                    ((Number)draft.get("condition_lvl")).intValue(),((Number)draft.get("used_months")).intValue(),
                    ((Number)draft.get("accessories")).intValue(),Boolean.TRUE.equals(draft.get("in_warranty"))
                    || Objects.equals(draft.get("in_warranty"),1),(String)draft.get("campus"),
                    input.images==null?images(input.draftId):input.images,input.draftId,input.quoteId);
        }
        validate(item);
        var estimate=pricing.estimate(features(item,null));
        Item complete=item;
        return tx.execute(status->{
            approved(auth);
            long id;
            if(complete.draftId!=null) {
                var row=owned(account.id(),complete.draftId,true);
                if (((Number)row.get("status")).intValue()!=0) throw new ApiException("仅草稿可提交发布");
                id=complete.draftId;
                update(id,complete,5);
            } else id=insert(account.id(),complete,5);
            replaceImages(id,account.id(),complete.images);
            if(complete.quoteId!=null) {
                pricing.owned(complete.quoteId,account.id());
                if(db.update("UPDATE t_price_quote SET item_id=? WHERE id=? AND user_id=? AND item_id IS NULL",
                        id,complete.quoteId,account.id())!=1) throw new ApiException("该估价已绑定其他商品");
            }
            long quoteId=pricing.save(account.id(),id,estimate);
            db.update("""
                INSERT INTO t_price_candidate(quote_id,item_id,price)
                SELECT q.id,i.id,i.price FROM t_price_quote q JOIN t_item i ON i.id=q.item_id
                WHERE q.id=? AND (i.price<q.p10*0.5 OR i.price>q.p90*1.5)
                """,quoteId);
            return ApiResponse.ok(Map.of("itemId",id,"status",5,"statusText","待审核","quote",pricing.response(estimate,quoteId,0)));
        });
    }

    @PostMapping("/items/draft")
    public ApiResponse<?> draft(@RequestHeader(value=AUTH,required=false) String auth,@RequestBody Item item) {
        long uid=approved(auth).id();
        validate(item);
        return tx.execute(status->{
            long id=insert(uid,item,0);
            replaceImages(id,uid,item.images);
            return ApiResponse.ok(Map.of("draftId",id,"status",0));
        });
    }

    @PutMapping("/items/{id}")
    public ApiResponse<?> edit(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id,@RequestBody Item item) {
        long uid=approved(auth).id();
        owned(uid,id,false);
        validate(item);
        var estimate=pricing.estimate(features(item,id));
        return tx.execute(status->{
            var row=owned(uid,id,true);
            int state=((Number)row.get("status")).intValue();
            if(!Set.of(0,1,4,5,6).contains(state)) throw new ApiException("此商品目前不可编辑");
            update(id,item,state==1||state==6?5:state);
            replaceImages(id,uid,item.images);
            long quoteId=pricing.save(uid,id,estimate);
            db.update("""
                INSERT INTO t_price_candidate(quote_id,item_id,price)
                SELECT q.id,i.id,i.price FROM t_price_quote q JOIN t_item i ON i.id=q.item_id
                WHERE q.id=? AND (i.price<q.p10*0.5 OR i.price>q.p90*1.5)
                """,quoteId);
            return ApiResponse.ok(pricing.response(estimate,quoteId,0));
        });
    }

    @GetMapping("/items/{id}/changes")
    public ApiResponse<?> changes(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        owned(sessions.require(auth).id(),id,false);
        return ApiResponse.ok(db.queryForList("SELECT old_price,new_price,created_at FROM t_price_change WHERE item_id=? ORDER BY id DESC",id));
    }

    @PostMapping("/items/batch-offline")
    public ApiResponse<?> batch(@RequestHeader(value=AUTH,required=false) String auth,@RequestBody List<Long> ids) {
        long uid=sessions.require(auth).id();
        if(ids.isEmpty()||ids.size()>12||ids.contains(null)) throw new ApiException("请选择 1 至 12 件商品");
        return tx.execute(status->{
            for(long id:new TreeSet<>(ids))
                if(db.update("UPDATE t_item SET status=4 WHERE id=? AND seller_id=? AND status=1",id,uid)!=1)
                    throw new ApiException("仅可下架本人在售商品，请刷新后重试");
            return ApiResponse.ok(true);
        });
    }

    @PostMapping("/items/{id}/offline")
    public ApiResponse<?> offline(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        return change(auth,id,1,4);
    }

    @PostMapping("/items/{id}/relist")
    public ApiResponse<?> relist(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        return change(auth,id,4,5);
    }

    @DeleteMapping("/items/{id}")
    public ApiResponse<?> delete(@RequestHeader(value=AUTH,required=false) String auth,@PathVariable long id) {
        long uid=sessions.require(auth).id();
        owned(uid,id,false);
        if(db.update("UPDATE t_item SET status=7 WHERE id=? AND seller_id=? AND status IN(0,4,6)",id,uid)!=1)
            throw new ApiException("仅可删除草稿、下架或审核驳回的商品");
        return ApiResponse.ok(true);
    }

    private ApiResponse<?> change(String auth,long id,int from,int to) {
        long uid=sessions.require(auth).id();
        owned(uid,id,false);
        if(db.update("UPDATE t_item SET status=? WHERE id=? AND seller_id=? AND status=?",to,id,uid,from)!=1)
            throw new ApiException("当前商品状态不支持该操作");
        return ApiResponse.ok(true);
    }

    private Sessions.Account approved(String auth) {
        var account=sessions.require(auth);
        if(account.authStatus()!=2) throw new ApiException(HttpStatus.FORBIDDEN,"需先完成校园认证");
        return account;
    }
    private Map<String,Object> owned(long uid,long id,boolean lock) {
        var row=one("SELECT * FROM t_item WHERE id=? AND status<>7"+(lock?" FOR UPDATE":""),id);
        if(((Number)row.get("seller_id")).longValue()!=uid) throw new ApiException(HttpStatus.FORBIDDEN,"无权操作该商品");
        return row;
    }
    private Map<String,Object> one(String sql,long id) {
        var rows=db.queryForList(sql,id);
        if(rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"商品不存在或不可见");
        return rows.get(0);
    }
    private String like(String text) { return "%"+text.replace("!","!!").replace("%","!%").replace("_","!_")+"%"; }
    private List<String> images(long id) {
        return db.queryForList("SELECT url FROM t_item_image WHERE item_id=? ORDER BY sort_no,id",String.class,id);
    }
    private void validate(Item item) {
        if(item.title==null || item.title.isEmpty()) throw new ApiException("请填写商品标题");
        int length=item.title.codePointCount(0,item.title.length());
        if(length<2 || length>80) throw new ApiException("商品标题须为 2–80 个字符，首尾空白不计");
        if(item.categoryId==null) throw new ApiException("请选择商品品类");
        if(item.originalPrice==null) throw new ApiException("请填写商品原价");
        if(item.originalPrice.compareTo(new BigDecimal("0.01"))<0 || item.originalPrice.compareTo(new BigDecimal("99999999.99"))>0)
            throw new ApiException("原价须在 0.01–99,999,999.99 元之间");
        if(item.price==null) throw new ApiException("请填写商品标价");
        if(item.price.compareTo(new BigDecimal("0.01"))<0 || item.price.compareTo(new BigDecimal("99999"))>0)
            throw new ApiException("标价须在 0.01–99,999 元之间");
        if(item.conditionLvl==null || item.conditionLvl<1 || item.conditionLvl>5)
            throw new ApiException("请选择有效的商品成色");
        if(item.usedMonths!=null && (item.usedMonths<0 || item.usedMonths>240))
            throw new ApiException("使用月数须在 0–240 个月之间");
        if(item.accessories!=null && (item.accessories<0 || item.accessories>2))
            throw new ApiException("请选择有效的配件完整度");
        if(item.campus!=null && item.campus.length()>32) throw new ApiException("校区最多 32 个字符");
        if(item.brand!=null && item.brand.length()>32) throw new ApiException("品牌最多 32 个字符");
        if(item.description!=null && item.description.length()>5000) throw new ApiException("商品描述最多 5000 个字符");
        if(item.images!=null) {
            if(item.images.size()>6) throw new ApiException("商品照片与图片链接合计最多 6 张");
            for(int i=0;i<item.images.size();i++) {
                String url=item.images.get(i);
                if(url==null || url.length()>255 || !url.matches("(https?://[^/\\s]+.*|/(?!/).+)"))
                    throw new ApiException("第 "+(i+1)+" 张图片地址无效，最多 255 个字符");
            }
        }
    }
    private Map<String,Object> features(Item item,Long id) {
        var features=new LinkedHashMap<String,Object>();
        features.put("category_id",item.categoryId); features.put("original_price",item.originalPrice);
        features.put("condition_lvl",item.conditionLvl); features.put("used_months",Objects.requireNonNullElse(item.usedMonths,0));
        features.put("accessories",Objects.requireNonNullElse(item.accessories,2)); features.put("in_warranty",Boolean.TRUE.equals(item.inWarranty));
        features.put("title",item.title); features.put("description",item.description); features.put("brand",item.brand);
        features.put("campus",item.campus);
        features.put("has_photo",item.images!=null ? !item.images.isEmpty() : id!=null && !images(id).isEmpty());
        if(id!=null) features.put("item_id",id);
        return features;
    }
    private long insert(long uid,Item item,int state) {
        if(db.queryForList("SELECT id FROM t_category WHERE id=? FOR SHARE",item.categoryId).isEmpty())
            throw new ApiException("品类不存在");
        var key=new GeneratedKeyHolder();
        db.update(c->{
            var ps=c.prepareStatement("""
                    INSERT INTO t_item(seller_id,category_id,title,description,brand,original_price,price,condition_lvl,used_months,campus,accessories,in_warranty,status)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """,Statement.RETURN_GENERATED_KEYS);
            var fields=fields(item,state);
            ps.setLong(1,uid);
            for(int index=0;index<fields.length;index++) ps.setObject(index+2,fields[index]);
            return ps;
        },key);
        return key.getKey().longValue();
    }
    private Object[] fields(Item item,int state) {
        return new Object[]{item.categoryId,item.title,item.description,item.brand,item.originalPrice,item.price,item.conditionLvl,
                Objects.requireNonNullElse(item.usedMonths,0),item.campus,Objects.requireNonNullElse(item.accessories,2),Boolean.TRUE.equals(item.inWarranty),state};
    }
    private void update(long id,Item item,int state) {
        if(db.queryForList("SELECT id FROM t_category WHERE id=? FOR SHARE",item.categoryId).isEmpty())
            throw new ApiException("品类不存在");
        db.update("INSERT INTO t_price_change(item_id,old_price,new_price) SELECT id,price,? FROM t_item WHERE id=? AND price<>?",item.price,id,item.price);
        var fields=Arrays.copyOf(fields(item,state),13);
        fields[12]=id;
        db.update("""
                UPDATE t_item SET category_id=?,title=?,description=?,brand=?,original_price=?,price=?,condition_lvl=?,
                       used_months=?,campus=?,accessories=?,in_warranty=?,status=? WHERE id=?
                """,fields);
    }
    private void replaceImages(long id,long owner,List<String> urls) {
        if(urls==null) return;
        for(String url:urls) {
            if(url.startsWith(ItemPhotos.PATH)) {
                String photoId=url.substring(ItemPhotos.PATH.length());
                var photos=db.queryForList("SELECT id FROM t_item_photo WHERE id=? AND owner_id=? FOR UPDATE",String.class,photoId,owner);
                if(photos.isEmpty()) throw new ApiException("图片已过期或不属于当前账号，请重新上传");
            }
        }
        db.update("DELETE FROM t_item_image WHERE item_id=?",id);
        for(int i=0;i<urls.size();i++) db.update("INSERT INTO t_item_image(item_id,url,sort_no) VALUES(?,?,?)",id,urls.get(i),i);
    }
}

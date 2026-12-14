package edu.fit.trade.item;

import edu.fit.trade.common.*;
import edu.fit.trade.user.Sessions;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/item-photos")
public class ItemPhotos {
    static final String PATH="/api/v1/item-photos/";
    private final JdbcTemplate db;
    private final Sessions sessions;

    public ItemPhotos(JdbcTemplate db,Sessions sessions) {
        this.db=db; this.sessions=sessions;
    }

    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<?> upload(@RequestHeader(value="Authorization",required=false) String auth,
                                 @RequestPart("photo") MultipartFile upload) {
        var owner=sessions.require(auth);
        if(owner.authStatus()!=2) throw new ApiException(HttpStatus.FORBIDDEN,"需先完成校园认证");
        sessions.limit("item-photos",Long.toString(owner.id()),36,Duration.ofHours(1));
        byte[] photo=PhotoUpload.jpeg(upload);
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO t_item_photo(id,owner_id,photo) VALUES(?,?,?)",id.toString(),owner.id(),photo);
        return ApiResponse.ok(Map.of("url",PATH+id));
    }

    @GetMapping(value="/{id}",produces=MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> read(@PathVariable UUID id,
                                       @RequestHeader(value="Authorization",required=false) String auth) {
        var rows=db.query("""
                SELECT p.owner_id,p.photo,EXISTS(
                    SELECT 1 FROM t_item_image image JOIN t_item i ON i.id=image.item_id
                    WHERE image.url=? AND i.seller_id=p.owner_id AND i.status IN (1,2,3)
                ) AS public_photo FROM t_item_photo p WHERE p.id=?
                """,(rs,index)->new Photo(rs.getLong(1),rs.getBytes(2),rs.getBoolean(3)),PATH+id,id.toString());
        if(rows.isEmpty()) throw unavailable();
        var image=rows.get(0);
        if(!image.publicPhoto) {
            if(auth==null) throw unavailable();
            var account=sessions.require(auth);
            if(account.id()!=image.owner && account.role()!=1) throw unavailable();
        }
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options","nosniff").body(image.bytes);
    }

    @Scheduled(fixedDelay=3_600_000)
    public void expireUnattached() {
        db.update("""
                DELETE FROM t_item_photo WHERE created_at<=NOW()-INTERVAL 1 DAY AND NOT EXISTS (
                    SELECT 1 FROM t_item_image WHERE url=CONCAT('/api/v1/item-photos/',t_item_photo.id)
                ) AND NOT EXISTS (
                    SELECT 1 FROM t_order WHERE JSON_UNQUOTE(JSON_EXTRACT(item_snapshot,'$.cover'))=CONCAT('/api/v1/item-photos/',t_item_photo.id)
                )
                """);
    }

    private record Photo(long owner,byte[] bytes,boolean publicPhoto) {}
    private ApiException unavailable() { return new ApiException(HttpStatus.NOT_FOUND,"商品图片不存在或尚未公开"); }
}

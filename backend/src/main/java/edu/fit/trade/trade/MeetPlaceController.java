package edu.fit.trade.trade;

import edu.fit.trade.common.ApiResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/meet-places")
public class MeetPlaceController {
    private final JdbcTemplate db;

    public MeetPlaceController(JdbcTemplate db) {
        this.db=db;
    }

    @GetMapping
    public ApiResponse<?> list(@RequestParam(defaultValue="") String campus,
                               @RequestParam(defaultValue="") String buyerCampus) {
        return ApiResponse.ok(db.queryForList("""
                SELECT id,name,campus,use_count,CONCAT(campus,' · ',name) address FROM t_meet_place
                WHERE campus IN ('马尾校区','连江校区') AND name IN ('学生服务中心','快递站','食堂正门')
                ORDER BY (campus=?) DESC,(campus=?) DESC,FIELD(campus,'马尾校区','连江校区'),
                         FIELD(name,'学生服务中心','快递站','食堂正门'),id
                """,campus.strip(),buyerCampus.strip()));
    }
}

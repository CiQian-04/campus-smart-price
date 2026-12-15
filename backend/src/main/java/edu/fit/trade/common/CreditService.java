package edu.fit.trade.common;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class CreditService {
    private final JdbcTemplate db;
    public CreditService(JdbcTemplate db) { this.db=db; }

    @Transactional(propagation=Propagation.MANDATORY)
    public void change(long id,int amount,String reason,String type,long reference) {
        int before=db.queryForObject("SELECT credit_score FROM t_user WHERE id=? FOR UPDATE",Integer.class,id);
        int after=Math.max(0,Math.min(120,before+amount));
        db.update("UPDATE t_user SET credit_score=? WHERE id=?",after,id);
        db.update("INSERT INTO t_credit_log(user_id,change_val,after_val,reason,biz_type,biz_id) VALUES(?,?,?,?,?,?)",
                id,after-before,after,reason,type,reference);
        if(after!=before) db.update("INSERT INTO t_notice(user_id,target,content) VALUES(?,'profile',?)",
                id,reason+" · 信用分 "+before+" → "+after);
    }
}

package com.qingzhou.procurement;

import java.math.BigDecimal;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

final class BudgetPolicy {
    private final JdbcTemplate db;
    BudgetPolicy(JdbcTemplate db){this.db=db;}
    Map<String,Object> current(){return db.queryForMap("SELECT employee_cap,manager_cap,admin_cap,admin_threshold,version FROM procurement_budget_policy WHERE id=1");}
    BigDecimal cap(Account a,Map<String,Object> policy){
        return (BigDecimal)policy.get(a.is("ADMIN")?"admin_cap":a.is("EMPLOYEE")?"employee_cap":"manager_cap");
    }
    static int days(Integer n){if(n==null)return 7;if(!Set.of(7,15,30).contains(n))throw new BusinessError(400,"采购周期仅支持7、15或30天");return n;}
    boolean validate(Account actor,String id,BigDecimal budget,long approver){
        var policy=current();var cap=cap(actor,policy);
        BigDecimal amount=db.queryForObject("SELECT COALESCE(SUM(quantity*unit_price),0) FROM request_line WHERE request_id=?",BigDecimal.class,id);
        if(amount.compareTo(new BigDecimal("100000000"))>0)
            throw new BusinessError(400,"单笔申请金额不得超过系统金额上限1亿元");
        // Role thresholds escalate approval; they are not spending budgets.
        boolean elevated=amount.compareTo(cap)>0||amount.compareTo((BigDecimal)policy.get("admin_threshold"))>=0;
        if(elevated&&new EnterpriseProcurement(db).configured(amount).isEmpty())requireAdmin(approver);
        return elevated;
    }
    void requireAdmin(long approver){
        if(!"ADMIN".equals(db.queryForObject("SELECT role FROM app_user WHERE id=?",String.class,approver)))
            throw new BusinessError(400,"达到大额审批门槛，必须指定另一位管理员审批");
    }
    void validateRestock(Account actor,String requestId,int days,Map<Long,BusinessInsights.Demand> demand){
        var items=db.queryForList("""
            SELECT l.product_id,l.quantity,p.name,p.stock,p.min_stock,s.lead_time_days
            FROM request_line l JOIN product p ON p.id=l.product_id JOIN supplier s ON s.id=p.supplier_id
            WHERE l.request_id=?
            """,requestId);
        for(var p:items){
            long id=((Number)p.get("product_id")).longValue();
            int lead=p.get("lead_time_days") instanceof Number n?n.intValue():0;
            long future=demand.getOrDefault(id,BusinessInsights.NO_HISTORY).estimate(Math.max(days,lead));
            long pending=db.queryForObject("""
                SELECT COALESCE(SUM(l.quantity),0) FROM request_line l JOIN purchase_request r ON r.id=l.request_id
                WHERE l.product_id=? AND r.id<>? AND r.lifecycle_state='ACTIVE' AND r.status IN ('PENDING','APPROVED')
                """,Long.class,id,requestId);
            long inbound=db.queryForObject("""
                SELECT COALESCE(SUM(l.quantity-l.received_quantity+l.returned_quantity),0) FROM order_line l
                JOIN purchase_order o ON o.id=l.order_id WHERE l.product_id=? AND o.lifecycle_state='ACTIVE'
                """,Long.class,id);
            long need=Math.max(0,((Number)p.get("min_stock")).longValue()+future-((Number)p.get("stock")).longValue()-pending-inbound);
            if(((Number)p.get("quantity")).longValue()>need)
                throw new BusinessError(409,"商品 "+p.get("name")+" 的补货数量超过当前合理需求或已有采购覆盖，请重新生成计划或核对库存");
        }
    }
}

@RestController @RequestMapping("/api/budget-policy")
class BudgetPolicyController {
    private final Accounts accounts;private final Writes writes;
    BudgetPolicyController(Accounts accounts,Writes writes){this.accounts=accounts;this.writes=writes;}
    @GetMapping Map<String,Object> read(Authentication auth){
        var actor=accounts.current(auth);var service=new BudgetPolicy(writes.db);var policy=service.current();
        if(actor.is("ADMIN"))return policy;
        return Map.of("cap",service.cap(actor,policy),"admin_threshold",policy.get("admin_threshold"));
    }
    record Input(@NotNull @DecimalMin("0.01") @DecimalMax("100000000") @Digits(integer=9,fraction=2) BigDecimal employeeCap,
        @NotNull @DecimalMin("0.01") @DecimalMax("100000000") @Digits(integer=9,fraction=2) BigDecimal managerCap,
        @NotNull @DecimalMin("0.01") @DecimalMax("100000000") @Digits(integer=9,fraction=2) BigDecimal adminCap,
        @NotNull @DecimalMin("0.01") @DecimalMax("100000000") @Digits(integer=9,fraction=2) BigDecimal adminThreshold,
        @NotNull @Min(0) Integer version){}
    @PutMapping @Transactional Map<String,Object> update(Authentication auth,@Valid @RequestBody Input in){
        var actor=accounts.current(auth);actor.require("ADMIN");
        writes.one("SELECT id FROM administration_lock WHERE id=1 FOR UPDATE");
        if(in.employeeCap().compareTo(in.managerCap())>0||in.managerCap().compareTo(in.adminCap())>0)
            throw new BusinessError(400,"额度必须满足员工 ≤ 主管 ≤ 管理员");
        if(writes.db.update("UPDATE procurement_budget_policy SET employee_cap=?,manager_cap=?,admin_cap=?,admin_threshold=?,version=version+1 WHERE id=1 AND version=?",
            in.employeeCap(),in.managerCap(),in.adminCap(),in.adminThreshold(),in.version())!=1)
            throw new BusinessError(409,"预算策略已更新，请刷新后重试");
        writes.audit(actor,"调整采购预算策略","预算策略","员工 "+in.employeeCap()+"；主管 "+in.managerCap()+"；管理员 "+in.adminCap()+"；大额审批 "+in.adminThreshold());
        return new BudgetPolicy(writes.db).current();
    }
}

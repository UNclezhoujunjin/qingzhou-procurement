package com.qingzhou.procurement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

final class EnterpriseProcurement {
    final JdbcTemplate db;
    EnterpriseProcurement(JdbcTemplate db){this.db=db;}
    BigDecimal amount(String id){return db.queryForObject("SELECT COALESCE(SUM(quantity*unit_price),0) FROM request_line WHERE request_id=?",BigDecimal.class,id);}
    List<Long> configured(BigDecimal amount){
        var rows=db.queryForList("SELECT approver_ids FROM approval_rule WHERE min_amount<=? ORDER BY min_amount DESC LIMIT 1",amount);
        if(rows.isEmpty())return List.of();
        return Arrays.stream(rows.get(0).get("approver_ids").toString().split(",")).map(Long::valueOf).toList();
    }
    void assign(Account actor,String id,long first,ApprovalRouting routing,boolean elevated){
        var chain=new ArrayList<Long>();chain.add(first);
        var configured=configured(amount(id));
        for(long configuredId:configured){
            long next=configuredId;
            if(next==actor.id()){
                var replacements=db.queryForList("SELECT id FROM app_user WHERE role='ADMIN' AND enabled=TRUE AND deleted=FALSE AND must_change_password=FALSE AND id<>? ORDER BY id",Long.class,actor.id());
                next=replacements.stream().filter(candidate->!chain.contains(candidate)&&!configured.contains(candidate)).findFirst()
                    .orElseThrow(()->new BusinessError(409,"配置的后续审批人为申请人本人，暂无独立候补管理员。请另设一位管理员，或调整审批策略；不能自行审批"));
            }
            routing.validate(actor,next);
            new BudgetPolicy(db).requireAdmin(next);
            if(chain.contains(next))throw new BusinessError(400,"各级审批负责人必须不同，请重新选择首级审批人或联系管理员调整规则");
            chain.add(next);
        }
        if(elevated)new BudgetPolicy(db).requireAdmin(chain.get(chain.size()-1));
        db.update("UPDATE request_approval_step SET state='CANCELLED' WHERE request_id=? AND state IN ('PENDING','WAITING')",id);
        db.update("UPDATE purchase_request SET approval_round=approval_round+1 WHERE id=?",id);
        int round=db.queryForObject("SELECT approval_round FROM purchase_request WHERE id=?",Integer.class,id);
        for(int i=0;i<chain.size();i++)db.update("INSERT INTO request_approval_step(request_id,round_no,step_no,approver_id,state) VALUES (?,?,?,?,?)",id,round,i+1,chain.get(i),i==0?"PENDING":"WAITING");
    }
    List<Map<String,Object>> steps(String id){
        return db.queryForList("""
            SELECT s.round_no,s.step_no,s.approver_id,u.display_name AS approver_name,s.state,s.note,s.decided_at
            FROM request_approval_step s JOIN app_user u ON u.id=s.approver_id WHERE s.request_id=? ORDER BY s.round_no,s.step_no
            """,id);
    }
    Long decide(String id,int round,long actor,String decision,String note){
        if(round==0)return null;
        if(db.update("UPDATE request_approval_step SET state=?,note=?,decided_at=CURRENT_TIMESTAMP WHERE request_id=? AND round_no=? AND approver_id=? AND state='PENDING'",decision,note,id,round,actor)!=1)
            throw new BusinessError(409,"审批节点已变化，请刷新");
        if("REJECTED".equals(decision)){cancel(id);return null;}
        var next=db.queryForList("SELECT step_no,approver_id FROM request_approval_step WHERE request_id=? AND round_no=? AND state='WAITING' ORDER BY step_no LIMIT 1",id,round);
        if(next.isEmpty())return null;
        var row=next.get(0);
        db.update("UPDATE request_approval_step SET state='PENDING' WHERE request_id=? AND round_no=? AND step_no=?",id,round,row.get("step_no"));
        return ((Number)row.get("approver_id")).longValue();
    }
    void cancel(String id){db.update("UPDATE request_approval_step SET state='CANCELLED' WHERE request_id=? AND state IN ('PENDING','WAITING')",id);}
    void reassign(String id,long next){
        if(db.queryForObject("SELECT COUNT(*) FROM request_approval_step s JOIN purchase_request r ON r.id=s.request_id AND r.approval_round=s.round_no WHERE s.request_id=? AND s.approver_id=? AND s.state<>'PENDING'",Long.class,id,next)>0)
            throw new BusinessError(400,"不能改派给该轮其他审批节点的负责人");
        db.update("UPDATE request_approval_step SET approver_id=? WHERE request_id=? AND state='PENDING'",next,id);
    }
    boolean hasLater(String id){return db.queryForObject("SELECT COUNT(*) FROM request_approval_step WHERE request_id=? AND state='WAITING'",Long.class,id)>0;}
    boolean currentRequiresAdmin(String id,boolean elevated){
        return (elevated&&!hasLater(id))||db.queryForObject("SELECT COUNT(*) FROM request_approval_step s JOIN purchase_request r ON r.id=s.request_id AND r.approval_round=s.round_no WHERE s.request_id=? AND s.state='PENDING' AND s.step_no>1",Long.class,id)>0;
    }
    Set<Long> otherApprovers(String id){
        return new HashSet<>(db.queryForList("SELECT s.approver_id FROM request_approval_step s JOIN purchase_request r ON r.id=s.request_id AND r.approval_round=s.round_no WHERE s.request_id=? AND s.state<>'PENDING'",Long.class,id));
    }
    void lock(){db.queryForObject("SELECT id FROM administration_lock WHERE id=1 FOR UPDATE",Integer.class);}
    void reserve(Account a,String id){
        lock();
        LocalDate today=LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        db.update("UPDATE purchase_request SET budget_department=?,budget_date=? WHERE id=?",a.department(),today,id);
        for(var p:db.queryForList("SELECT * FROM department_budget WHERE department=? AND ((period_kind='MONTH' AND period_start=?) OR (period_kind='YEAR' AND period_start=?))",
            a.department(),today.withDayOfMonth(1),today.withDayOfYear(1))){
            var used=usage(a.department(),toDate(p.get("period_start")),p.get("period_kind").toString(),id);
            if(used.reserved.add(used.executed).add(amount(id)).compareTo((BigDecimal)p.get("amount"))>0)
                throw new BusinessError(409,"部门"+("MONTH".equals(p.get("period_kind"))?"月度":"年度")+"预算不足，请调整采购金额或联系管理员");
        }
    }
    BigDecimal available(Account a){return available(a,"");}
    BigDecimal available(Account a,String exclude){
        LocalDate today=LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        BigDecimal available=null;
        for(var p:db.queryForList("SELECT * FROM department_budget WHERE department=? AND ((period_kind='MONTH' AND period_start=?) OR (period_kind='YEAR' AND period_start=?))",a.department(),today.withDayOfMonth(1),today.withDayOfYear(1))){
            var used=usage(a.department(),toDate(p.get("period_start")),p.get("period_kind").toString(),exclude);
            var remaining=((BigDecimal)p.get("amount")).subtract(used.reserved()).subtract(used.executed()).max(BigDecimal.ZERO);
            available=available==null?remaining:available.min(remaining);
        }
        return available;
    }
    static LocalDate toDate(Object o){return o instanceof java.sql.Date d?d.toLocalDate():LocalDate.parse(o.toString());}
    record Usage(BigDecimal reserved,BigDecimal executed){}
    Usage usage(String department,LocalDate start,String kind,String exclude){
        LocalDate end="YEAR".equals(kind)?start.plusYears(1):start.plusMonths(1);
        var totals=db.queryForMap("""
            SELECT COALESCE(SUM(reserved),0) AS reserved,COALESCE(SUM(executed),0) AS executed FROM (
              SELECT l.quantity*l.unit_price AS reserved,CAST(0 AS DECIMAL(14,2)) AS executed
              FROM request_line l JOIN purchase_request r ON r.id=l.request_id
              WHERE COALESCE(r.budget_department,(SELECT department FROM app_user WHERE id=r.applicant_id))=? AND COALESCE(r.budget_date,CAST(r.created_at AS DATE))>=? AND COALESCE(r.budget_date,CAST(r.created_at AS DATE))<? AND r.id<>? AND r.lifecycle_state='ACTIVE' AND r.status IN ('PENDING','APPROVED')
              UNION ALL
              SELECT CASE WHEN o.lifecycle_state='ACTIVE' THEN (l.quantity-l.received_quantity+l.returned_quantity)*l.unit_price ELSE 0 END,
              (l.received_quantity-l.returned_quantity)*l.unit_price
              FROM order_line l JOIN purchase_order o ON o.id=l.order_id JOIN purchase_request r ON r.id=o.request_id
              WHERE COALESCE(r.budget_department,(SELECT department FROM app_user WHERE id=r.applicant_id))=? AND COALESCE(r.budget_date,CAST(r.created_at AS DATE))>=? AND COALESCE(r.budget_date,CAST(r.created_at AS DATE))<? AND r.id<>?
            ) AS amounts
            """,department,start,end,exclude,department,start,end,exclude);
        return new Usage((BigDecimal)totals.get("reserved"),(BigDecimal)totals.get("executed"));
    }
}

@RestController @RequestMapping("/api/enterprise")
class EnterpriseProcurementController {
    private final Accounts accounts;private final Writes writes;
    EnterpriseProcurementController(Accounts accounts,Writes writes){this.accounts=accounts;this.writes=writes;}
    @GetMapping("/rules") Map<String,Object> rules(Authentication auth){
        accounts.current(auth);
        return Map.of("rules",writes.db.queryForList("SELECT id,min_amount,approver_ids FROM approval_rule ORDER BY min_amount"));
    }
    @GetMapping("/available") Map<String,Object> available(Authentication auth,@RequestParam(defaultValue="") String requestId){
        var a=accounts.current(auth);a.require("ADMIN","MANAGER","EMPLOYEE");
        if(!requestId.isBlank()&&writes.db.queryForObject("SELECT COUNT(*) FROM purchase_request WHERE id=? AND applicant_id=? AND status IN ('PENDING','REJECTED')",Long.class,requestId,a.id())!=1)
            throw new BusinessError(404,"申请不存在或不可修改");
        var amount=new EnterpriseProcurement(writes.db).available(a,requestId);
        return amount==null?Map.of("configured",false):Map.of("configured",true,"available",amount);
    }
    record Rule(@NotNull @DecimalMin("0") @DecimalMax("100000000") @Digits(integer=9,fraction=2) BigDecimal minAmount,@NotEmpty @Size(max=4) List<@NotNull @Positive Long> approverIds){}
    @PutMapping("/rules") @Transactional Map<String,Object> saveRules(Authentication auth,@Valid @RequestBody List<@Valid Rule> rules){
        var a=accounts.current(auth);a.require("ADMIN");var e=new EnterpriseProcurement(writes.db);e.lock();
        if(rules.size()>20)throw new BusinessError(400,"最多20条审批规则");
        var amounts=new TreeSet<BigDecimal>();
        for(var r:rules){
            if(r==null||r.minAmount()==null||r.minAmount().signum()<0||r.approverIds()==null||r.approverIds().isEmpty()||r.approverIds().size()>4||r.approverIds().stream().anyMatch(id->id==null||id<=0))
                throw new BusinessError(400,"审批规则须包含有效的非负金额和1至4位不同管理员");
            if(!amounts.add(r.minAmount())||new HashSet<>(r.approverIds()).size()!=r.approverIds().size())throw new BusinessError(400,"门槛或审批人重复");
            for(long id:r.approverIds())if(writes.db.queryForObject("SELECT COUNT(*) FROM app_user WHERE id=? AND role='ADMIN' AND enabled=TRUE AND deleted=FALSE AND must_change_password=FALSE",Long.class,id)!=1)throw new BusinessError(400,"后续审批节点必须是启用的管理员");
        }
        writes.db.update("DELETE FROM approval_rule");
        for(var r:rules)writes.db.update("INSERT INTO approval_rule(min_amount,approver_ids) VALUES (?,?)",r.minAmount(),String.join(",",r.approverIds().stream().map(String::valueOf).toList()));
        writes.audit(a,"更新多级审批策略","审批规则","共 "+rules.size()+" 条规则");
        return rules(auth);
    }
    @GetMapping("/budgets") List<Map<String,Object>> budgets(Authentication auth){
        var a=accounts.current(auth);a.require("ADMIN","MANAGER");var e=new EnterpriseProcurement(writes.db);
        var rows=a.is("ADMIN")?writes.db.queryForList("SELECT * FROM department_budget ORDER BY department,period_start DESC,period_kind"):writes.db.queryForList("SELECT * FROM department_budget WHERE department=? ORDER BY period_start DESC,period_kind",a.department());
        for(var r:rows){var u=e.usage(r.get("department").toString(),EnterpriseProcurement.toDate(r.get("period_start")),r.get("period_kind").toString(),"");r.put("reserved",u.reserved());r.put("executed",u.executed());r.put("remaining",((BigDecimal)r.get("amount")).subtract(u.reserved()).subtract(u.executed()));}
        return rows;
    }
    record Budget(@NotBlank @Size(max=64) String department,@NotNull LocalDate periodStart,@NotNull @Pattern(regexp="MONTH|YEAR") String periodKind,@NotNull @DecimalMin("0") @DecimalMax("100000000") @Digits(integer=9,fraction=2) BigDecimal amount,Integer version){}
    @PutMapping("/budgets") @Transactional List<Map<String,Object>> saveBudget(Authentication auth,@Valid @RequestBody Budget b){
        var a=accounts.current(auth);a.require("ADMIN");var e=new EnterpriseProcurement(writes.db);e.lock();
        if(b.periodStart().getDayOfMonth()!=1||b.periodKind().equals("YEAR")&&b.periodStart().getMonthValue()!=1)throw new BusinessError(400,"预算起始日应为月初或年初");
        String department=b.department().strip();
        if(writes.db.queryForObject("SELECT COUNT(*) FROM app_user WHERE department=? AND deleted=FALSE",Long.class,department)==0)throw new BusinessError(400,"部门不存在");
        var usage=e.usage(department,b.periodStart(),b.periodKind(),"");
        if(b.amount().compareTo(usage.reserved().add(usage.executed()))<0)throw new BusinessError(400,"预算不得低于已占用及已执行金额");
        if(b.version()==null){if(writes.db.queryForObject("SELECT COUNT(*) FROM department_budget WHERE department=? AND period_start=? AND period_kind=?",Long.class,department,b.periodStart(),b.periodKind())>0)throw new BusinessError(409,"预算已存在，请刷新后编辑");writes.db.update("INSERT INTO department_budget(department,period_start,period_kind,amount) VALUES (?,?,?,?)",department,b.periodStart(),b.periodKind(),b.amount());}
        else if(writes.db.update("UPDATE department_budget SET amount=?,version=version+1 WHERE department=? AND period_start=? AND period_kind=? AND version=?",b.amount(),department,b.periodStart(),b.periodKind(),b.version())!=1)throw new BusinessError(409,"预算已变化，请刷新");
        writes.audit(a,"调整部门预算",department,b.periodKind()+" "+b.periodStart()+" "+b.amount());
        return budgets(auth);
    }
}

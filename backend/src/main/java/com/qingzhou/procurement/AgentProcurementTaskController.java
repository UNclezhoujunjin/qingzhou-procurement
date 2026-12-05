package com.qingzhou.procurement;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Resumable deterministic tool workflow; the model never receives permission to submit. */
@RestController @RequestMapping("/api/agent/procurement-tasks")
class AgentProcurementTaskController {
    private final Accounts accounts;private final Writes writes;private final InventoryAgentController agent;
    private final ProcurementService procurement;private final ObjectMapper json;private final Environment env;
    AgentProcurementTaskController(Accounts accounts,Writes writes,InventoryAgentController agent,ProcurementService procurement,ObjectMapper json,Environment env){
        this.accounts=accounts;this.writes=writes;this.agent=agent;this.procurement=procurement;this.json=json;this.env=env;
    }
    record Owner(Account actor,int epoch,String scope){}
    private Owner owner(Authentication auth,HttpServletRequest req){
        var a=accounts.current(auth);a.require("ADMIN","EMPLOYEE","MANAGER","BUYER");
        int epoch=writes.db.queryForObject("SELECT auth_epoch FROM app_user WHERE id=?",Integer.class,a.id());
        String scope="PRIVATE";
        if(env.acceptsProfiles(org.springframework.core.env.Profiles.of("public-demo"))){
            var session=req.getSession();synchronized(session){if(session.getAttribute("agentTaskScope")==null)session.setAttribute("agentTaskScope",UUID.randomUUID().toString());scope=session.getAttribute("agentTaskScope").toString();}
        }
        return new Owner(a,epoch,scope);
    }
    record Input(@NotNull @DecimalMin("0.01") @DecimalMax("100000000") @Digits(integer=9,fraction=2) BigDecimal budget,@NotNull Integer days,@NotNull @Size(max=80) String product){}
    record Version(@NotNull @Min(0) Integer version){}
    record Confirm(@NotNull @Min(0) Integer version,@NotNull @Positive Long approverId,@NotBlank @Size(max=400) String reason){}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private Map<String,Object> decode(String value){try{return json.readValue(value,new TypeReference<Map<String,Object>>(){});}catch(Exception e){throw new IllegalStateException(e);}}
    private Map<String,Object> row(Owner o,String id,boolean lock){return writes.one("SELECT * FROM agent_procurement_task WHERE id=? AND user_id=? AND auth_epoch=? AND scope_key=?"+(lock?" FOR UPDATE":""),id,o.actor.id(),o.epoch,o.scope);}
    private Map<String,Object> plan(Owner o,BigDecimal budget,int days,String product){return agent.plan(o.actor,"预算 "+budget.toPlainString()+" 元",new InventoryAgentController.PlanOptions(days,product,"",""));}
    @SuppressWarnings("unchecked") private List<Map<String,Object>> selected(Map<String,Object> plan){
        return ((List<Map<String,Object>>)plan.getOrDefault("rows",List.of())).stream().filter(r->((Number)r.get("quantity")).intValue()>0).toList();
    }
    private Map<String,Object> view(Owner o,String id){
        var r=row(o,id,false);var v=new LinkedHashMap<String,Object>();for(String k:List.of("id","version","state","budget","days","product_filter","request_id","updated_at"))v.put(k,r.get(k));
        v.put("plan",decode(r.get("plan_json").toString()));v.put("comparison",decode(r.get("quotes_json").toString()));
        if(r.get("request_id")!=null){var request=writes.one("SELECT id,number,status FROM purchase_request WHERE id=? AND applicant_id=?",r.get("request_id"),o.actor.id());v.put("request",request);}
        return v;
    }
    @GetMapping List<Map<String,Object>> list(Authentication auth,HttpServletRequest req){
        var o=owner(auth,req);return writes.db.queryForList("SELECT id,state,budget,days,product_filter,updated_at FROM agent_procurement_task WHERE user_id=? AND auth_epoch=? AND scope_key=? ORDER BY updated_at DESC,id LIMIT 30",o.actor.id(),o.epoch,o.scope);
    }
    @GetMapping("/{id}") Map<String,Object> get(Authentication auth,HttpServletRequest req,@PathVariable String id){return view(owner(auth,req),id);}
    @PostMapping @Transactional Map<String,Object> create(Authentication auth,HttpServletRequest req,@Valid @RequestBody Input in,@RequestHeader("Idempotency-Key") String key){
        var o=owner(auth,req);if(!Set.of(7,15,30).contains(in.days()))throw new BusinessError(400,"采购周期无效");
        var id=UUID.randomUUID().toString();var existing=writes.claim(o.actor,"AGENT_TASK_CREATE",key,in.toString()+o.scope,id);if(existing!=null)return view(o,existing);
        if(writes.db.queryForObject("SELECT COUNT(*) FROM agent_procurement_task WHERE user_id=? AND auth_epoch=? AND scope_key=? AND state IN ('PLANNED','COMPARED')",Long.class,o.actor.id(),o.epoch,o.scope)>=30)throw new BusinessError(409,"未完成任务已达上限，请继续或结束已有任务");
        var p=plan(o,in.budget(),in.days(),in.product());if(!p.containsKey("rows"))throw new BusinessError(400,"无法生成补货计划");
        writes.db.update("INSERT INTO agent_procurement_task(id,user_id,auth_epoch,scope_key,state,budget,days,product_filter,plan_json,quotes_json) VALUES (?,?,?,?,'PLANNED',?,?,?,?,?)",id,o.actor.id(),o.epoch,o.scope,in.budget(),in.days(),in.product(),encode(p),"{}");
        return view(o,id);
    }
    @PostMapping("/{id}/compare") @Transactional Map<String,Object> compare(Authentication auth,HttpServletRequest req,@PathVariable String id,@Valid @RequestBody Version in){
        var o=owner(auth,req);var r=row(o,id,true);check(r,in.version());var p=plan(o,(BigDecimal)r.get("budget"),((Number)r.get("days")).intValue(),r.get("product_filter").toString());
        var entries=new ArrayList<Map<String,Object>>();
        if(o.actor.is("ADMIN","BUYER"))for(var line:selected(p).stream().limit(20).toList()){
            var q=new SupplierQuotes(writes.db).compare(o.actor,((Number)line.get("productId")).longValue(),((Number)line.get("quantity")).intValue(),90);
            entries.add(Map.of("productId",line.get("productId"),"name",line.get("name"),"quotes",q.get("quotes"),"summary",q.get("summary")));
        }
        var comparison=Map.of("available",o.actor.is("ADMIN","BUYER"),"items",entries,"note","报价仅供比较（最多前20项），实际申请仍按商品档案的当前供应商与参考单价提交。");
        writes.db.update("UPDATE agent_procurement_task SET state='COMPARED',plan_json=?,quotes_json=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",encode(p),encode(comparison),id);
        return view(o,id);
    }
    private void check(Map<String,Object> row,int version){if(!Set.of("PLANNED","COMPARED").contains(row.get("state"))||((Number)row.get("version")).intValue()!=version)throw new BusinessError(409,"任务已变化，请重新加载");}
    @PostMapping("/{id}/cancel") @Transactional Map<String,Object> cancel(Authentication auth,HttpServletRequest req,@PathVariable String id,@Valid @RequestBody Version in){
        var o=owner(auth,req);var r=row(o,id,true);check(r,in.version());
        writes.db.update("UPDATE agent_procurement_task SET state='CANCELLED',version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",id);
        return view(o,id);
    }
    private List<String> signature(Map<String,Object> p){return selected(p).stream().map(r->r.get("productId")+":"+r.get("supplierId")+":"+r.get("quantity")+":"+new BigDecimal(r.get("price").toString()).stripTrailingZeros().toPlainString()).sorted().toList();}
    @PostMapping("/{id}/submit") @Transactional Map<String,Object> submit(Authentication auth,HttpServletRequest req,@PathVariable String id,@Valid @RequestBody Confirm in,@RequestHeader("Idempotency-Key") String key){
        var o=owner(auth,req);o.actor.require("ADMIN","EMPLOYEE","MANAGER");
        var previous=writes.claim(o.actor,"AGENT_TASK_SUBMIT",key,id+in.toString()+o.scope,id);
        if(previous!=null)return view(o,id);
        var r=row(o,id,true);check(r,in.version());if(!"COMPARED".equals(r.get("state")))throw new BusinessError(409,"请先完成需求及报价比较");
        var previousPlan=decode(r.get("plan_json").toString());
        for(long product:selected(previousPlan).stream().mapToLong(l->((Number)l.get("productId")).longValue()).sorted().toArray())writes.one("SELECT id FROM product WHERE id=? FOR UPDATE",product);
        var budget=(BigDecimal)r.get("budget");int days=((Number)r.get("days")).intValue();var p=plan(o,budget,days,r.get("product_filter").toString());
        if(!signature(p).equals(signature(previousPlan)))throw new BusinessError(409,"库存、预算、价格或供应商已变化，请重新比较并确认方案");
        var items=selected(p).stream().map(l->new ApiController.RequestLineInput(((Number)l.get("productId")).longValue(),((Number)l.get("quantity")).intValue())).toList();
        if(items.isEmpty())throw new BusinessError(409,"暂无新增采购需求");
        var result=procurement.createRequest(o.actor,new ApiController.RequestInput(null,null,in.reason(),items,in.approverId(),"RESTOCK",budget,days),key);
        writes.db.update("UPDATE agent_procurement_task SET state='SUBMITTED',request_id=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",result.get("id"),id);
        return view(o,id);
    }
}

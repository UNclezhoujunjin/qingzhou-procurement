package com.qingzhou.procurement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Accounting records only: no transfer of funds, no automatic financial approval. */
@RestController @RequestMapping("/api/finance")
class ProcurementFinanceController {
    private final Accounts accounts;
    private final Writes writes;
    private final Notifications notifications;
    ProcurementFinanceController(Accounts accounts,Writes writes,Notifications notifications){this.accounts=accounts;this.writes=writes;this.notifications=notifications;}
    private Account actor(Authentication auth){var a=accounts.current(auth);FinanceQuery.readAccess(a);return a;}
    private Map<String,Object> order(String id,boolean lock){
        return writes.one("SELECT o.*,s.name AS supplier_name FROM purchase_order o JOIN supplier s ON s.id=o.supplier_id WHERE o.id=?"+(lock?" FOR UPDATE":""),id);
    }
    private BigDecimal total(String table,String id){
        var original=writes.db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM "+table+" WHERE order_id=?",BigDecimal.class,id);
        String kinds=table.equals("finance_invoice")?"('INVOICE_CREDIT')":"('REFUND','PAYMENT_REVERSAL')";
        return original.subtract(writes.db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM finance_adjustment WHERE order_id=? AND kind IN "+kinds,BigDecimal.class,id));
    }
    private BigDecimal net(String id){return writes.db.queryForObject("SELECT COALESCE(SUM(unit_price*(received_quantity-returned_quantity)),0) FROM order_line WHERE order_id=?",BigDecimal.class,id);}
    private List<Map<String,Object>> reconciliation(String id){return writes.db.queryForList("SELECT * FROM finance_reconciliation WHERE order_id=?",id);}
    private int adjustmentCount(String id){return writes.db.queryForObject("SELECT COUNT(*) FROM finance_adjustment WHERE order_id=?",Integer.class,id);}
    private boolean current(Map<String,Object> o,BigDecimal net,List<Map<String,Object>> rec){
        return !rec.isEmpty()&&((Number)rec.get(0).get("order_version")).intValue()==((Number)o.get("version")).intValue()
            &&net.compareTo((BigDecimal)rec.get(0).get("net_amount"))==0
            &&((Number)rec.get(0).get("adjustment_count")).intValue()==adjustmentCount(o.get("id").toString());
    }
    private Map<String,Object> detail(String id){
        var o=order(id,false);var due=net(id);var invoices=total("finance_invoice",id);var paid=total("finance_payment",id);var rec=reconciliation(id);
        var result=new LinkedHashMap<String,Object>();
        result.put("id",id);result.put("number",o.get("number"));result.put("supplier_name",o.get("supplier_name"));result.put("version",o.get("version"));result.put("fulfillment_status",o.get("fulfillment_status"));
        result.put("order_amount",writes.db.queryForObject("SELECT COALESCE(SUM(unit_price*quantity),0) FROM order_line WHERE order_id=?",BigDecimal.class,id));
        result.put("net_amount",due);result.put("invoiced",invoices);result.put("paid",paid);result.put("remaining",due.subtract(paid));
        boolean matched=current(o,due,rec);
        boolean hadReceipt=writes.db.queryForObject("SELECT COALESCE(SUM(received_quantity),0) FROM order_line WHERE order_id=?",Long.class,id)>0;
        result.put("reconciliation",rec.isEmpty()?null:rec.get(0));result.put("reconciled",matched);
        result.put("status",FinanceQuery.status(due,invoices,paid,hadReceipt,matched));
        result.put("due_date",rec.isEmpty()?null:rec.get(0).get("due_date"));
        result.put("lines",writes.db.queryForList("SELECT product_name,sku,quantity,unit_price,received_quantity,returned_quantity,(received_quantity-returned_quantity)*unit_price AS net_amount FROM order_line WHERE order_id=? ORDER BY id",id));
        result.put("invoices",writes.db.queryForList("SELECT i.id,i.invoice_number,i.amount,i.invoice_date,i.created_at,i.amount-COALESCE((SELECT SUM(a.amount) FROM finance_adjustment a WHERE a.invoice_id=i.id),0) AS available FROM finance_invoice i WHERE i.order_id=? ORDER BY i.created_at,i.id",id));
        result.put("payments",writes.db.queryForList("SELECT p.id,p.reference,p.amount,p.payment_date,p.created_at,p.amount-COALESCE((SELECT SUM(a.amount) FROM finance_adjustment a WHERE a.payment_id=p.id),0) AS available FROM finance_payment p WHERE p.order_id=? ORDER BY p.created_at,p.id",id));
        result.put("adjustments",writes.db.queryForList("SELECT a.*,u.display_name AS actor_name,COALESCE(i.invoice_number,p.reference) AS original_reference FROM finance_adjustment a JOIN app_user u ON u.id=a.actor_id LEFT JOIN finance_invoice i ON i.id=a.invoice_id LEFT JOIN finance_payment p ON p.id=a.payment_id WHERE a.order_id=? ORDER BY a.created_at,a.id",id));
        result.put("payment_requests",writes.db.queryForList("""
            SELECT r.*,a.display_name AS applicant_name,u.display_name AS reviewer_name,c.display_name AS confirmed_by_name,p.reference AS payment_reference
            FROM finance_payment_request r JOIN app_user a ON a.id=r.applicant_id JOIN app_user u ON u.id=r.reviewer_id
            LEFT JOIN app_user c ON c.id=r.confirmed_by LEFT JOIN finance_payment p ON p.id=r.payment_id
            WHERE r.order_id=? ORDER BY r.created_at DESC,r.id
            """,id));
        result.put("reserved_payment",reserved(id,null));
        return result;
    }
    @GetMapping @Transactional(readOnly=true) Map<String,Object> list(Authentication auth,@RequestParam(defaultValue="") String q,
        @RequestParam(defaultValue="ALL") String status,@RequestParam(required=false) Long supplierId,
        @RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to,
        @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size){
        return new FinanceQuery(writes.db).browse(actor(auth),new FinanceQuery.Filter(q,status,supplierId,from,to),page,size);
    }
    @GetMapping("/{id}") @Transactional(readOnly=true) Map<String,Object> get(Authentication auth,@PathVariable String id){actor(auth);return detail(id);}
    record Reconcile(@NotNull @Min(0) Integer version,@NotBlank @Size(max=300) String note,LocalDate dueDate){}
    record Entry(@NotNull @Min(0) Integer version,@NotBlank @Size(max=80) String reference,
                 @NotNull @DecimalMin("0.01") @Digits(integer=14,fraction=2) BigDecimal amount,@NotNull @PastOrPresent LocalDate date){}
    private void requireVersion(Map<String,Object> order,Integer version){if(((Number)order.get("version")).intValue()!=version)throw new BusinessError(409,"收货或订单状态已变化，请刷新后重新对账");}
    @PostMapping("/{id}/reconcile") @Transactional Map<String,Object> reconcile(Authentication auth,@PathVariable String id,@Valid @RequestBody Reconcile input,@RequestHeader("Idempotency-Key") String key){
        var a=actor(auth);
        if(writes.claim(a,"FINANCE_RECONCILE",key,id+input,id)!=null)return detail(id);
        var o=order(id,true);requireVersion(o,input.version());var due=net(id);
        if(writes.db.queryForObject("SELECT COALESCE(SUM(received_quantity),0) FROM order_line WHERE order_id=?",Long.class,id)==0)throw new BusinessError(409,"未实际收货，暂不能对账");
        var invoiced=total("finance_invoice",id);var paid=total("finance_payment",id);
        if(invoiced.compareTo(due)>0||paid.compareTo(due)>0||paid.compareTo(invoiced)>0)throw new BusinessError(409,"净开票或付款金额存在差异，请先登记红冲、退款或付款冲销");
        int count=adjustmentCount(id);
        int changed=writes.db.update("UPDATE finance_reconciliation SET order_version=?,net_amount=?,note=?,due_date=?,adjustment_count=?,actor_id=?,updated_at=CURRENT_TIMESTAMP WHERE order_id=?",input.version(),due,input.note(),input.dueDate(),count,a.id(),id);
        if(changed==0)writes.db.update("INSERT INTO finance_reconciliation(order_id,order_version,net_amount,note,due_date,adjustment_count,actor_id) VALUES (?,?,?,?,?,?,?)",id,input.version(),due,input.note(),input.dueDate(),count,a.id());
        writes.audit(a,"采购对账",id,"净收货金额 "+due+"；账期 "+input.dueDate()+"；"+input.note());return detail(id);
    }
    @PostMapping("/{id}/invoice") @Transactional Map<String,Object> invoice(Authentication auth,@PathVariable String id,@Valid @RequestBody Entry input,@RequestHeader("Idempotency-Key") String key){var a=actor(auth);FinanceQuery.financialAccess(a);return entry(a,id,input,key);}
    @PostMapping("/{id}/payment") @Transactional Map<String,Object> payment(Authentication auth,@PathVariable String id,@Valid @RequestBody Entry input,@RequestHeader("Idempotency-Key") String key){
        var a=actor(auth);FinanceQuery.financialAccess(a);throw new BusinessError(409,"付款必须经过付款申请、审核和确认，不能直接登记");
    }
    private Map<String,Object> entry(Account a,String id,Entry input,String key){
        String record=UUID.randomUUID().toString();
        if(writes.claim(a,"FINANCE_INVOICE",key,id+input,record)!=null)return detail(id);
        var o=order(id,true);requireVersion(o,input.version());var due=net(id);
        if(!current(o,due,reconciliation(id)))throw new BusinessError(409,"请先完成当前收货版本的对账");
        var invoiced=total("finance_invoice",id);var paid=total("finance_payment",id);
        if(invoiced.compareTo(due)>0||paid.compareTo(due)>0||paid.compareTo(invoiced)>0)throw new BusinessError(409,"存在财务差异，暂停新增记录");
        if(invoiced.add(input.amount()).compareTo(due)>0)throw new BusinessError(409,"发票金额不得超过净收货对账余额");
        if(writes.db.queryForObject("SELECT COUNT(*) FROM finance_invoice WHERE supplier_id=? AND invoice_number=?",Long.class,o.get("supplier_id"),input.reference().strip())>0)throw new BusinessError(409,"该供应商发票号已存在");
        writes.db.update("INSERT INTO finance_invoice(id,order_id,supplier_id,invoice_number,amount,invoice_date,actor_id) VALUES (?,?,?,?,?,?,?)",record,id,o.get("supplier_id"),input.reference().strip(),input.amount(),input.date(),a.id());
        writes.audit(a,"登记采购发票",id,"金额 "+input.amount()+"；凭证 "+input.reference());return detail(id);
    }
    private BigDecimal reserved(String orderId,String excluded){
        return excluded==null?writes.db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM finance_payment_request WHERE order_id=? AND state IN ('PENDING','APPROVED')",BigDecimal.class,orderId):
            writes.db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM finance_payment_request WHERE order_id=? AND state IN ('PENDING','APPROVED') AND id<>?",BigDecimal.class,orderId,excluded);
    }
    private void validatePayable(Map<String,Object> o,BigDecimal amount,String excluded){
        String id=o.get("id").toString();var due=net(id);var invoiced=total("finance_invoice",id);var paid=total("finance_payment",id);
        if(!current(o,due,reconciliation(id)))throw new BusinessError(409,"请先完成当前收货及调整版本的对账");
        if(invoiced.compareTo(due)>0||paid.compareTo(due)>0||paid.compareTo(invoiced)>0)throw new BusinessError(409,"财务差异未处理，不能申请或确认付款");
        if(amount.compareTo(invoiced.min(due).subtract(paid).subtract(reserved(id,excluded)))>0)throw new BusinessError(409,"付款金额超过已开票的可用余额（包含其他待处理付款申请）");
    }
    @GetMapping("/payment-reviewers") List<Map<String,Object>> reviewers(Authentication auth){
        var a=actor(auth);FinanceQuery.financialAccess(a);
        return writes.db.queryForList("SELECT id,display_name,username,role FROM app_user WHERE enabled=TRUE AND deleted=FALSE AND role IN ('FINANCE','ADMIN') AND id<>? ORDER BY display_name,id",a.id());
    }
    @GetMapping("/payment-requests") List<Map<String,Object>> paymentQueue(Authentication auth){
        var a=actor(auth);FinanceQuery.financialAccess(a);
        return writes.db.queryForList("""
            SELECT r.id,r.order_id,r.amount,r.state,r.applicant_id,r.reviewer_id,r.created_at,o.number,s.name AS supplier_name,
              u.display_name AS applicant_name,v.display_name AS reviewer_name
            FROM finance_payment_request r JOIN purchase_order o ON o.id=r.order_id JOIN supplier s ON s.id=o.supplier_id
            JOIN app_user u ON u.id=r.applicant_id JOIN app_user v ON v.id=r.reviewer_id
            WHERE (r.state='PENDING' AND r.reviewer_id=?) OR (r.state IN ('PENDING','APPROVED') AND r.applicant_id=?)
              OR (r.state='APPROVED' AND ?=TRUE)
            ORDER BY r.created_at DESC,r.id LIMIT 100
            """,a.id(),a.id(),a.is("ADMIN"));
    }
    record PayRequest(@NotNull @Min(0) Integer orderVersion,@NotNull @Positive Long reviewerId,
        @NotNull @DecimalMin("0.01") @Digits(integer=14,fraction=2) BigDecimal amount,@NotBlank @Size(max=300) String reason){}
    record PayReview(@NotNull @Min(0) Integer version,@NotNull @Pattern(regexp="APPROVED|REJECTED") String decision,@NotBlank @Size(max=300) String note){}
    record PayConfirm(@NotNull @Min(0) Integer version,@NotBlank @Size(max=80) String reference,@NotNull @PastOrPresent LocalDate date){}
    record PayCancel(@NotNull @Min(0) Integer version,@NotBlank @Size(max=300) String note){}
    @PostMapping("/{id}/payment-requests") @Transactional Map<String,Object> requestPayment(Authentication auth,@PathVariable String id,@Valid @RequestBody PayRequest in,@RequestHeader("Idempotency-Key") String key){
        var a=actor(auth);FinanceQuery.financialAccess(a);String request=UUID.randomUUID().toString();
        if(writes.claim(a,"PAY_REQUEST",key,id+in,request)!=null)return detail(id);
        var o=order(id,true);requireVersion(o,in.orderVersion());
        if(in.reviewerId()==a.id()||writes.db.queryForObject("SELECT COUNT(*) FROM app_user WHERE id=? AND role IN ('ADMIN','FINANCE') AND enabled=TRUE AND deleted=FALSE",Long.class,in.reviewerId())!=1)throw new BusinessError(400,"请选择其他有效财务人员或管理员审批");
        validatePayable(o,in.amount(),null);
        writes.db.update("INSERT INTO finance_payment_request(id,order_id,amount,reason,applicant_id,reviewer_id,order_version,adjustment_count,state) VALUES (?,?,?,?,?,?,?,?,'PENDING')",
            request,id,in.amount(),in.reason().strip(),a.id(),in.reviewerId(),in.orderVersion(),adjustmentCount(id));
        writes.audit(a,"提交付款申请",request,"订单 "+id+"；金额 "+in.amount()+"；"+in.reason());
        notifications.user(in.reviewerId(),"待审核付款申请",o.get("number")+" · "+in.amount()+" 元","finance");
        return detail(id);
    }
    private Map<String,Object> paymentRequest(String orderId,String request,int version){
        var r=writes.one("SELECT * FROM finance_payment_request WHERE id=? AND order_id=? FOR UPDATE",request,orderId);
        if(((Number)r.get("version")).intValue()!=version)throw new BusinessError(409,"付款申请已变化，请刷新");
        return r;
    }
    private void checkPaymentSnapshot(Map<String,Object> o,Map<String,Object> r){
        if(((Number)o.get("version")).intValue()!=((Number)r.get("order_version")).intValue()||
            adjustmentCount(o.get("id").toString())!=((Number)r.get("adjustment_count")).intValue())throw new BusinessError(409,"付款申请依据已变化，请取消或驳回后重新申请");
    }
    @PostMapping("/{id}/payment-requests/{request}/review") @Transactional Map<String,Object> reviewPayment(Authentication auth,@PathVariable String id,@PathVariable String request,@Valid @RequestBody PayReview in,@RequestHeader("Idempotency-Key") String key){
        var a=actor(auth);FinanceQuery.financialAccess(a);
        if(writes.claim(a,"PAY_REVIEW",key,id+request+in,request)!=null)return detail(id);
        var o=order(id,true);var r=paymentRequest(id,request,in.version());
        if(((Number)r.get("reviewer_id")).longValue()!=a.id()||((Number)r.get("applicant_id")).longValue()==a.id())throw new BusinessError(403,"仅指定独立审核人可审核");
        if(!"PENDING".equals(r.get("state")))throw new BusinessError(409,"付款申请不在待审核状态");
        if("APPROVED".equals(in.decision())){checkPaymentSnapshot(o,r);validatePayable(o,(BigDecimal)r.get("amount"),request);}
        writes.db.update("UPDATE finance_payment_request SET state=?,review_note=?,reviewed_at=CURRENT_TIMESTAMP,updated_at=CURRENT_TIMESTAMP,version=version+1 WHERE id=?",in.decision(),in.note().strip(),request);
        writes.audit(a,"审核付款申请",request,in.decision()+"；"+in.note());
        notifications.user(((Number)r.get("applicant_id")).longValue(),"付款申请已审核",o.get("number")+" · "+("APPROVED".equals(in.decision())?"通过，待确认付款":"驳回"),"finance");
        return detail(id);
    }
    @PostMapping("/{id}/payment-requests/{request}/confirm") @Transactional Map<String,Object> confirmPayment(Authentication auth,@PathVariable String id,@PathVariable String request,@Valid @RequestBody PayConfirm in,@RequestHeader("Idempotency-Key") String key){
        var a=actor(auth);FinanceQuery.financialAccess(a);
        if(writes.claim(a,"PAY_CONFIRM",key,id+request+in,request)!=null)return detail(id);
        var o=order(id,true);var r=paymentRequest(id,request,in.version());
        if(!a.is("ADMIN")&&((Number)r.get("applicant_id")).longValue()!=a.id())throw new BusinessError(403,"仅申请人或管理员可确认付款");
        if(!"APPROVED".equals(r.get("state")))throw new BusinessError(409,"付款申请必须先审核通过");
        checkPaymentSnapshot(o,r);var amount=(BigDecimal)r.get("amount");validatePayable(o,amount,request);
        if(r.get("reviewed_at")!=null&&in.date().isBefore(LocalDate.parse(r.get("reviewed_at").toString().substring(0,10))))throw new BusinessError(409,"付款日期不能早于审核通过日期");
        if(writes.db.queryForObject("SELECT COUNT(*) FROM finance_payment WHERE reference=?",Long.class,in.reference().strip())>0)throw new BusinessError(409,"付款凭证号已存在");
        String payment=UUID.randomUUID().toString();
        writes.db.update("INSERT INTO finance_payment(id,order_id,reference,amount,payment_date,actor_id) VALUES (?,?,?,?,?,?)",payment,id,in.reference().strip(),amount,in.date(),a.id());
        writes.db.update("UPDATE finance_payment_request SET state='CONFIRMED',payment_id=?,confirmed_by=?,updated_at=CURRENT_TIMESTAMP,version=version+1 WHERE id=?",payment,a.id(),request);
        writes.audit(a,"确认已付款",request,"订单 "+id+"；金额 "+amount+"；凭证 "+in.reference());return detail(id);
    }
    @PostMapping("/{id}/payment-requests/{request}/cancel") @Transactional Map<String,Object> cancelPayment(Authentication auth,@PathVariable String id,@PathVariable String request,@Valid @RequestBody PayCancel in,@RequestHeader("Idempotency-Key") String key){
        var a=actor(auth);FinanceQuery.financialAccess(a);
        if(writes.claim(a,"PAY_CANCEL",key,id+request+in,request)!=null)return detail(id);
        order(id,true);var r=paymentRequest(id,request,in.version());
        if(!a.is("ADMIN")&&((Number)r.get("applicant_id")).longValue()!=a.id())throw new BusinessError(403,"仅申请人或管理员可取消申请");
        if(!Set.of("PENDING","APPROVED").contains(r.get("state")))throw new BusinessError(409,"该付款申请不能取消");
        writes.db.update("UPDATE finance_payment_request SET state='CANCELLED',cancel_note=?,updated_at=CURRENT_TIMESTAMP,version=version+1 WHERE id=?",in.note().strip(),request);
        writes.audit(a,"取消付款申请",request,in.note());return detail(id);
    }
    record Adjustment(@NotNull @Min(0) Integer version,@NotNull @Pattern(regexp="REFUND|INVOICE_CREDIT|PAYMENT_REVERSAL") String kind,
        @NotBlank @Size(max=36) String sourceId,@NotBlank @Size(max=80) String reference,
        @NotNull @DecimalMin("0.01") @Digits(integer=14,fraction=2) BigDecimal amount,
        @NotNull @PastOrPresent LocalDate date,@NotBlank @Size(max=300) String reason){}
    @PostMapping("/{id}/adjustment") @Transactional Map<String,Object> adjust(Authentication auth,@PathVariable String id,@Valid @RequestBody Adjustment in,@RequestHeader("Idempotency-Key") String key){
        var a=actor(auth);FinanceQuery.financialAccess(a);String adjustment=UUID.randomUUID().toString();
        if(writes.claim(a,"FINANCE_ADJUSTMENT",key,id+in,adjustment)!=null)return detail(id);
        var o=order(id,true);requireVersion(o,in.version());
        boolean credit=in.kind().equals("INVOICE_CREDIT");String table=credit?"finance_invoice":"finance_payment",column=credit?"invoice_id":"payment_id";
        var original=writes.one("SELECT amount,"+(credit?"invoice_date":"payment_date")+" AS document_date FROM "+table+" WHERE id=? AND order_id=?",in.sourceId(),id);
        if(in.date().isBefore(LocalDate.parse(original.get("document_date").toString())))throw new BusinessError(400,"调整日期不能早于原始凭证日期");
        var used=writes.db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM finance_adjustment WHERE "+column+"=?",BigDecimal.class,in.sourceId());
        if(used.add(in.amount()).compareTo((BigDecimal)original.get("amount"))>0)throw new BusinessError(409,"调整金额超过原始凭证的剩余可调整金额");
        if(in.kind().equals("REFUND")&&in.amount().compareTo(total("finance_payment",id).subtract(net(id)).max(BigDecimal.ZERO))>0)
            throw new BusinessError(409,"退货退款金额不能超过净收货后的实际多付款；错误付款请使用付款冲销");
        if(writes.db.queryForObject("SELECT COUNT(*) FROM finance_adjustment WHERE reference=?",Long.class,in.reference().strip())>0)throw new BusinessError(409,"调整凭证号已存在");
        writes.db.update("INSERT INTO finance_adjustment(id,order_id,kind,invoice_id,payment_id,reference,amount,adjustment_date,reason,actor_id) VALUES (?,?,?,?,?,?,?,?,?,?)",
            adjustment,id,in.kind(),credit?in.sourceId():null,credit?null:in.sourceId(),in.reference().strip(),in.amount(),in.date(),in.reason().strip(),a.id());
        writes.audit(a,"采购财务差异调整",id,in.kind()+"；原凭证 "+in.sourceId()+"；金额 "+in.amount()+"；"+in.reason());
        return detail(id);
    }
}

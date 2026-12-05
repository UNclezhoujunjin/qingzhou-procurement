package com.qingzhou.procurement;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:integration;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}","app.demo=true"})
@ActiveProfiles("test") @AutoConfigureMockMvc @Transactional
class ProcurementClosureTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    String key(){return UUID.randomUUID().toString();}
    JsonNode read(String path,String actor)throws Exception{return json.readTree(mvc.perform(get(path).with(user(actor))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());}
    JsonNode write(String path,String actor,Object body,String key)throws Exception{return json.readTree(mvc.perform(post(path).with(user(actor)).with(csrf()).header("Idempotency-Key",key).contentType("application/json").content(json.writeValueAsString(body))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());}
    void rejected(String path,String actor,Object body,int status)throws Exception{mvc.perform(post(path).with(user(actor)).with(csrf()).header("Idempotency-Key",key()).contentType("application/json").content(json.writeValueAsString(body))).andExpect(status().is(status));}
    JsonNode confirmViaApproval(String path,int version,java.math.BigDecimal amount)throws Exception{
        long reviewer=db.queryForObject("SELECT id FROM app_user WHERE username='admin'",Long.class);
        var request=write(path+"/payment-requests","finance",Map.of("orderVersion",version,"reviewerId",reviewer,"amount",amount,"reason","按收货凭证付款"),key());
        var row=request.path("payment_requests").findValues("id");assertFalse(row.isEmpty());
        var pending=java.util.stream.StreamSupport.stream(request.path("payment_requests").spliterator(),false).filter(r->r.path("state").asText().equals("PENDING")).findFirst().orElseThrow();
        String url=path+"/payment-requests/"+pending.path("id").asText();
        var approve=Map.of("version",pending.path("version").asInt(),"decision","APPROVED","note","独立复核通过");
        rejected(url+"/review","finance",approve,403);
        var confirm=Map.of("version",pending.path("version").asInt(),"reference","PAY-"+key(),"date",LocalDate.now().minusDays(1).toString());
        rejected(url+"/confirm","finance",confirm,409);
        var approved=write(url+"/review","admin",approve,key());assertTrue(java.util.stream.StreamSupport.stream(approved.path("payment_requests").spliterator(),false).anyMatch(r->r.path("id").asText().equals(pending.path("id").asText())&&r.path("state").asText().equals("APPROVED")));
        rejected(url+"/confirm","finance",Map.of("version",pending.path("version").asInt()+1,"reference","PAY-"+key(),"date",LocalDate.now().minusDays(1).toString()),409);
        var finalPayload=Map.of("version",pending.path("version").asInt()+1,"reference","PAY-"+key(),"date",LocalDate.now().toString());
        String confirmKey=key();var done=write(url+"/confirm","finance",finalPayload,confirmKey);
        assertEquals(done.path("payments").size(),write(url+"/confirm","finance",finalPayload,confirmKey).path("payments").size());
        return done;
    }
    @Test void financeRoleCanBeCreatedAndCannotPerformProcurementMutations() throws Exception {
        String username="finance-"+UUID.randomUUID().toString().substring(0,8);
        write("/api/users","admin",Map.of("username",username,"password","FinanceTest123","name","财务测试","department","财务部","role","FINANCE"),key());
        assertEquals("FINANCE",db.queryForObject("SELECT role FROM app_user WHERE username=?",String.class,username));
        mvc.perform(get("/api/finance").with(user(username))).andExpect(status().isOk()).andExpect(jsonPath("$.metrics").exists());
        mvc.perform(get("/api/orders/demo-order-1").with(user(username))).andExpect(status().isOk());
        mvc.perform(post("/api/requests/demo-request-4/order").with(user(username)).with(csrf()).header("Idempotency-Key",key())).andExpect(status().isForbidden());
        mvc.perform(get("/api/finance").with(user("warehouse"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/finance").param("status","WRONG").with(user(username))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/finance").param("q","PO-202610-001").param("page","2").param("size","1").with(user(username))).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0)).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/finance").param("q","PO-202610-001").param("from","2099-01-01").param("to","2099-12-31").with(user(username))).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
    }
    @Test void paymentReservationRejectionAndStaleConfirmationAreControlled()throws Exception{
        String id="demo-order-1",path="/api/finance/"+id;
        var order=read("/api/orders/"+id,"warehouse");var line=order.path("lines").get(0);
        var receipt=Map.of("lines",List.of(Map.of("orderLineId",line.path("id").asText(),"quantity",2)),"reason","付款审批测试","version",order.path("version").asInt(),"warehouseId",1);
        write("/api/orders/"+id+"/receive","warehouse",receipt,key());
        var d=read(path,"finance");int version=d.path("version").asInt();var net=d.path("net_amount").decimalValue();
        write(path+"/reconcile","buyer",Map.of("version",version,"note","口径确认","dueDate",LocalDate.now().minusDays(15).toString()),key());
        write(path+"/invoice","finance",Map.of("version",version,"reference","INV-"+key(),"amount",net,"date",LocalDate.now().toString()),key());
        long admin=db.queryForObject("SELECT id FROM app_user WHERE username='admin'",Long.class);
        var payload=Map.of("orderVersion",version,"reviewerId",admin,"amount",net,"reason","全额申请");
        String reqKey=key();d=write(path+"/payment-requests","finance",payload,reqKey);String request=d.path("payment_requests").get(0).path("id").asText();
        assertEquals(net.doubleValue(),d.path("reserved_payment").asDouble(),0.001);
        assertEquals(1,write(path+"/payment-requests","finance",payload,reqKey).path("payment_requests").size());
        rejected(path+"/payment-requests","finance",Map.of("orderVersion",version,"reviewerId",admin,"amount",1,"reason","重复申请"),409);
        assertTrue(java.util.stream.StreamSupport.stream(read("/api/finance/payment-requests","admin").spliterator(),false).anyMatch(r->r.path("id").asText().equals(request)));
        assertTrue(db.queryForObject("SELECT COUNT(*) FROM app_notification WHERE user_id=? AND target_type='finance' AND target_id=?",Long.class,admin,id)>0);
        String url=path+"/payment-requests/"+request;
        d=write(url+"/review","admin",Map.of("version",0,"decision","REJECTED","note","凭证不完整"),key());
        assertEquals(0,d.path("reserved_payment").asInt());assertEquals(0,d.path("payments").size());
        d=write(path+"/payment-requests","finance",payload,key());
        var pending=java.util.stream.StreamSupport.stream(d.path("payment_requests").spliterator(),false).filter(r->r.path("state").asText().equals("PENDING")).findFirst().orElseThrow();
        String approvedUrl=path+"/payment-requests/"+pending.path("id").asText();
        write(approvedUrl+"/review","admin",Map.of("version",0,"decision","APPROVED","note","核对通过"),key());
        write("/api/orders/"+id+"/receive","warehouse",Map.of("lines",List.of(Map.of("orderLineId",line.path("id").asText(),"quantity",1)),"reason","订单再次收货","version",version,"warehouseId",1),key());
        rejected(approvedUrl+"/confirm","finance",Map.of("version",1,"reference","PAY-"+key(),"date",LocalDate.now().toString()),409);
        assertEquals(0,write(approvedUrl+"/cancel","finance",Map.of("version",1,"note","订单版本变化"),key()).path("reserved_payment").asInt());
        assertEquals(0,read(path,"finance").path("payments").size());
    }
    @Test void monthlySupplierStatementAndExcelUseActualEventDatesAndExactAmounts()throws Exception{
        String id="demo-order-1",path="/api/finance/"+id;var order=read("/api/orders/"+id,"warehouse");var line=order.path("lines").get(0);
        long supplier=db.queryForObject("SELECT supplier_id FROM purchase_order WHERE id=?",Long.class,id);
        String month=java.time.YearMonth.now().toString(),statement="/api/finance/reports/supplier-statement?month="+month+"&supplierId="+supplier;
        var before=read(statement,"finance").path("items").get(0);
        write("/api/orders/"+id+"/receive","warehouse",Map.of("lines",List.of(Map.of("orderLineId",line.path("id").asText(),"quantity",2)),"reason","对账测试","version",order.path("version").asInt(),"warehouseId",1),key());
        var d=read(path,"finance");int version=d.path("version").asInt();var net=d.path("net_amount").decimalValue();
        write(path+"/reconcile","buyer",Map.of("version",version,"note","对账","dueDate",LocalDate.now().minusDays(15).toString()),key());
        var overdue=read("/api/finance/reports/aging?q=PO-202610-001","finance");
        assertEquals(net.doubleValue(),overdue.path("buckets").path("逾期1-30天").asDouble(),0.001);
        write(path+"/invoice","finance",Map.of("version",version,"reference","INV-"+key(),"amount",net,"date",LocalDate.now().toString()),key());
        long admin=db.queryForObject("SELECT id FROM app_user WHERE username='admin'",Long.class);
        var request=write(path+"/payment-requests","finance",Map.of("orderVersion",version,"reviewerId",admin,"amount",net,"reason","结算"),key()).path("payment_requests").get(0);
        String url=path+"/payment-requests/"+request.path("id").asText();
        write(url+"/review","admin",Map.of("version",0,"decision","APPROVED","note","审核通过"),key());
        var paid=write(url+"/confirm","finance",Map.of("version",1,"reference","PAY-"+key(),"date",LocalDate.now().toString()),key());
        var after=read(statement,"finance").path("items").get(0);
        for(String name:List.of("receipt_amount","invoice_amount","payment_amount"))assertEquals(net.doubleValue(),after.path(name).asDouble()-before.path(name).asDouble(),0.001,name);
        assertEquals(before.path("closing_payable").asDouble(),after.path("closing_payable").asDouble(),0.001);
        write("/api/orders/"+id+"/return","warehouse",Map.of("lines",List.of(Map.of("orderLineId",line.path("id").asText(),"quantity",1)),"reason","退货测试","version",version,"warehouseId",1),key());
        int returnedVersion=read(path,"finance").path("version").asInt();var half=net.divide(java.math.BigDecimal.valueOf(2));
        var adjusted=write(path+"/adjustment","finance",Map.of("version",returnedVersion,"kind","REFUND","sourceId",paid.path("payments").get(0).path("id").asText(),"reference","REF-"+key(),"amount",half,"date",LocalDate.now().toString(),"reason","退货退款"),key());
        assertEquals(1,adjusted.path("adjustments").size());
        var finalStatement=read(statement,"finance").path("items").get(0);
        assertEquals(half.doubleValue(),finalStatement.path("return_amount").asDouble()-before.path("return_amount").asDouble(),0.001);
        assertEquals(half.doubleValue(),finalStatement.path("refund_amount").asDouble()-before.path("refund_amount").asDouble(),0.001);
        assertEquals(before.path("closing_payable").asDouble(),finalStatement.path("closing_payable").asDouble(),0.001);
        byte[] xlsx=mvc.perform(get("/api/finance/reports/supplier-statement.xlsx").param("month",month).param("supplierId",String.valueOf(supplier)).with(user("buyer"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try(var wb=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx))){assertEquals("供应商月度对账",wb.getSheetAt(0).getSheetName());assertEquals(finalStatement.path("refund_amount").asDouble(),wb.getSheetAt(0).getRow(1).getCell(8).getNumericCellValue(),0.001);}
        var aging=read("/api/finance/reports/aging?q=PO-202610-001","finance");assertEquals(1,aging.path("orderCount").asInt());
        byte[] report=mvc.perform(get("/api/finance/reports/settlement.xlsx").param("q","PO-202610-001").with(user("finance"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try(var wb=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(report))){assertEquals(3,wb.getNumberOfSheets());assertEquals("应付账龄",wb.getSheetAt(1).getSheetName());assertEquals("PO-202610-001",wb.getSheetAt(0).getRow(1).getCell(0).getStringCellValue());}
        mvc.perform(get("/api/finance/reports/settlement.xlsx").with(user("employee"))).andExpect(status().isForbidden());
    }
    @Test void reconciliationInvoiceAndPaymentMustFollowActualReceipts()throws Exception{
        String id="demo-order-1",path="/api/finance/"+id;
        mvc.perform(get(path).with(user("employee"))).andExpect(status().isForbidden());
        var order=read("/api/orders/"+id,"warehouse");var line=order.path("lines").get(0);
        assertEquals("NO_RECEIPT",read(path,"admin").path("status").asText());
        write("/api/orders/"+id+"/receive","warehouse",Map.of("lines",List.of(Map.of("orderLineId",line.path("id").asText(),"quantity",2)),"reason","财务测试","version",order.path("version").asInt(),"warehouseId",1),key());
        var detail=read(path,"buyer");assertEquals("UNRECONCILED",detail.path("status").asText());
        assertEquals("UNRECONCILED",read("/api/finance?q=PO-202610-001","buyer").path("items").get(0).path("status").asText());
        int version=detail.path("version").asInt();var net=detail.path("net_amount").decimalValue();
        var reconciled=write(path+"/reconcile","buyer",Map.of("version",version,"note","确认实际收货","dueDate",LocalDate.now().minusDays(1).toString()),key());
        assertEquals("AWAITING_INVOICE",reconciled.path("status").asText());
        var dashboard=read("/api/finance?status=AWAITING_INVOICE&page=1&size=1","finance");
        assertEquals(1,dashboard.path("total").asInt());assertEquals(1,dashboard.path("metrics").path("overdue").asInt());assertEquals(1,dashboard.path("items").size());
        var earlyPayment=Map.of("version",version,"reference","PAY-"+key(),"amount",1,"date",LocalDate.now().minusDays(1).toString());
        mvc.perform(post(path+"/payment").with(user("admin")).with(csrf()).header("Idempotency-Key",key()).contentType("application/json").content(json.writeValueAsString(earlyPayment))).andExpect(status().isConflict());
        var invoice=Map.of("version",version,"reference","INV-"+key(),"amount",net,"date",LocalDate.now().minusDays(1).toString());
        mvc.perform(post(path+"/invoice").with(user("buyer")).with(csrf()).header("Idempotency-Key",key()).contentType("application/json").content(json.writeValueAsString(invoice))).andExpect(status().isForbidden());
        String invoiceKey=key();var issued=write(path+"/invoice","finance",invoice,invoiceKey);assertEquals("UNPAID",issued.path("status").asText());
        var replay=write(path+"/invoice","finance",invoice,invoiceKey);assertEquals(1,replay.path("invoices").size());
        var payment=Map.of("version",version,"reference","PAY-"+key(),"amount",net,"date",LocalDate.now().minusDays(1).toString());
        mvc.perform(post(path+"/payment").with(user("buyer")).with(csrf()).header("Idempotency-Key",key()).contentType("application/json").content(json.writeValueAsString(payment))).andExpect(status().isForbidden());
        var overpayment=Map.of("version",version,"reference","PAY-"+key(),"amount",net.add(java.math.BigDecimal.ONE),"date",LocalDate.now().minusDays(1).toString());
        mvc.perform(post(path+"/payment").with(user("admin")).with(csrf()).header("Idempotency-Key",key()).contentType("application/json").content(json.writeValueAsString(overpayment))).andExpect(status().isConflict());
        var half=net.divide(java.math.BigDecimal.valueOf(2));
        long admin=db.queryForObject("SELECT id FROM app_user WHERE username='admin'",Long.class),finance=db.queryForObject("SELECT id FROM app_user WHERE username='finance'",Long.class);
        rejected(path+"/payment-requests","finance",Map.of("orderVersion",version,"reviewerId",finance,"amount",half,"reason","本人审核"),400);
        rejected(path+"/payment-requests","finance",Map.of("orderVersion",version,"reviewerId",admin,"amount",net.add(java.math.BigDecimal.ONE),"reason","超额申请"),409);
        assertEquals("PARTIAL",confirmViaApproval(path,version,half).path("status").asText());
        assertEquals("PAID",confirmViaApproval(path,version,half).path("status").asText());
        assertEquals("PAID",read("/api/finance?q=PO-202610-001","admin").path("items").get(0).path("status").asText());
        var fresh=read("/api/orders/"+id,"warehouse");
        write("/api/orders/"+id+"/return","warehouse",Map.of("lines",List.of(Map.of("orderLineId",line.path("id").asText(),"quantity",1)),"reason","退回一件","version",fresh.path("version").asInt(),"warehouseId",1),key());
        var exception=read(path,"finance");assertEquals("EXCEPTION",exception.path("status").asText());
        var report=write("/api/inventory/agent","finance",Map.of("question","哪些采购订单发票金额存在差异？","mode","deep"),key());
        assertEquals("finance",report.path("results").get(0).path("tool").asText());
        assertEquals(1,report.path("results").get(0).path("metrics").path("exceptions").asInt());
        assertEquals(id,report.path("results").get(0).path("exceptionOrders").get(0).path("id").asText());
        assertEquals("verified",report.path("verification").path("status").asText());
        var denied=write("/api/inventory/agent","employee",Map.of("question","本月还有多少采购款未支付？","mode","deep"),key());
        assertFalse(denied.path("results").get(0).has("metrics"));
        int afterVersion=exception.path("version").asInt();
        String invoiceId=exception.path("invoices").get(0).path("id").asText(),paymentId=exception.path("payments").get(0).path("id").asText();
        var refund=Map.of("version",afterVersion,"kind","REFUND","sourceId",paymentId,"reference","REF-"+key(),"amount",half,"date",LocalDate.now().toString(),"reason","退货退款");
        mvc.perform(post(path+"/adjustment").with(user("buyer")).with(csrf()).header("Idempotency-Key",key()).contentType("application/json").content(json.writeValueAsString(refund))).andExpect(status().isForbidden());
        String refundKey=key();var refundResult=write(path+"/adjustment","finance",refund,refundKey);
        assertEquals(1,refundResult.path("adjustments").size());assertEquals(1,write(path+"/adjustment","finance",refund,refundKey).path("adjustments").size());
        var credit=Map.of("version",afterVersion,"kind","INVOICE_CREDIT","sourceId",invoiceId,"reference","RED-"+key(),"amount",half,"date",LocalDate.now().minusDays(1).toString(),"reason","退货红冲");
        var corrected=write(path+"/adjustment","finance",credit,key());assertEquals("UNRECONCILED",corrected.path("status").asText());
        assertEquals("PAID",write(path+"/reconcile","finance",Map.of("version",afterVersion,"note","差异处理完成"),key()).path("status").asText());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM finance_invoice WHERE order_id=?",Integer.class,id));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM finance_payment WHERE order_id=?",Integer.class,id));
        String activePayment=exception.path("payments").get(1).path("id").asText();
        var reversal=Map.of("version",afterVersion,"kind","PAYMENT_REVERSAL","sourceId",activePayment,"reference","REV-"+key(),"amount",half,"date",LocalDate.now().toString(),"reason","错误付款冲回");
        assertEquals("UNRECONCILED",write(path+"/adjustment","finance",reversal,key()).path("status").asText());
        assertEquals("UNPAID",write(path+"/reconcile","finance",Map.of("version",afterVersion,"note","冲销后重新对账"),key()).path("status").asText());
        var tooMuch=Map.of("version",afterVersion,"kind","PAYMENT_REVERSAL","sourceId",activePayment,"reference","REV-"+key(),"amount",1,"date",LocalDate.now().toString(),"reason","超额冲销");
        mvc.perform(post(path+"/adjustment").with(user("finance")).with(csrf()).header("Idempotency-Key",key()).contentType("application/json").content(json.writeValueAsString(tooMuch))).andExpect(status().isConflict());
        mvc.perform(post("/api/orders/"+id+"/receive").with(user("finance")).with(csrf()).header("Idempotency-Key",key()).contentType("application/json").content(json.writeValueAsString(Map.of("lines",List.of(Map.of("orderLineId",line.path("id").asText(),"quantity",1)),"reason","不允许收货","version",afterVersion,"warehouseId",1)))).andExpect(status().isForbidden());
    }
    @Test void agentTaskTracksRealRequestAndRejectsOtherAccounts()throws Exception{
        String sku="TASK-"+UUID.randomUUID().toString().substring(0,8),base="/api/agent/procurement-tasks";
        write("/api/products","admin",Map.of("sku",sku,"name","任务测试商品","category","测试","unit","件","price",25,"minStock",8,"supplierId",1),key());
        var task=write(base,"admin",Map.of("budget",500,"days",7,"product",sku),key());
        assertEquals("PLANNED",task.path("state").asText());String url=base+"/"+task.path("id").asText();
        mvc.perform(get(url).with(user("employee"))).andExpect(status().isNotFound());
        task=write(url+"/compare","admin",Map.of("version",task.path("version").asInt()),key());
        assertEquals("COMPARED",task.path("state").asText());assertTrue(task.path("comparison").path("available").asBoolean());
        long manager=db.queryForObject("SELECT id FROM app_user WHERE username='manager'",Long.class);
        var confirm=Map.of("version",task.path("version").asInt(),"approverId",manager,"reason","确认任务补货");
        String submitKey=key();task=write(url+"/submit","admin",confirm,submitKey);
        assertEquals("SUBMITTED",task.path("state").asText());assertEquals("PENDING",task.path("request").path("status").asText());
        String request=task.path("request").path("id").asText();
        assertEquals(request,write(url+"/submit","admin",confirm,submitKey).path("request").path("id").asText());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM purchase_request WHERE id=?",Integer.class,request));
    }
    @Test void stalePlanCannotBeSubmittedAndUnsubmittedTasksCanBeClosed()throws Exception{
        String sku="TASK-"+UUID.randomUUID().toString().substring(0,8),base="/api/agent/procurement-tasks";
        write("/api/products","admin",Map.of("sku",sku,"name","计划变化测试","category","测试","unit","件","price",25,"minStock",8,"supplierId",1),key());
        var task=write(base,"admin",Map.of("budget",500,"days",7,"product",sku),key());String url=base+"/"+task.path("id").asText();
        task=write(url+"/compare","admin",Map.of("version",task.path("version").asInt()),key());
        db.update("UPDATE product SET price=26 WHERE sku=?",sku);
        long manager=db.queryForObject("SELECT id FROM app_user WHERE username='manager'",Long.class);
        var confirm=Map.of("version",task.path("version").asInt(),"approverId",manager,"reason","测试计划变化");
        mvc.perform(post(url+"/submit").with(user("admin")).with(csrf()).header("Idempotency-Key",key()).contentType("application/json").content(json.writeValueAsString(confirm))).andExpect(status().isConflict());
        assertEquals("CANCELLED",write(url+"/cancel","admin",Map.of("version",task.path("version").asInt()),key()).path("state").asText());
    }
}

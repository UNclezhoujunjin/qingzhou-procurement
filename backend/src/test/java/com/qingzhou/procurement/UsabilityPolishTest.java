package com.qingzhou.procurement;

import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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
class UsabilityPolishTest {
    @Test void analyticsIsScopedAndSeparatesPurchaseAndWarehouseFilters() throws Exception {
        mvc.perform(get("/api/analytics").with(user("admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.purchase.metrics.amount").isNumber())
            .andExpect(jsonPath("$.inventory.value").isNumber()).andExpect(jsonPath("$.suppliers.ranking").isArray())
            .andExpect(jsonPath("$.budgets").isArray()).andExpect(jsonPath("$.recommendations").isNotEmpty());
        mvc.perform(get("/api/analytics").with(user("manager")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.purchase").exists()).andExpect(jsonPath("$.inventory").doesNotExist())
            .andExpect(jsonPath("$.suppliers").doesNotExist()).andExpect(jsonPath("$.departments.length()").value(1));
        mvc.perform(get("/api/analytics").param("department","不属于该主管的部门").with(user("manager"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/analytics").param("warehouseId","1").with(user("warehouse")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.inventory.value").isNumber()).andExpect(jsonPath("$.warehouseId").value(1))
            .andExpect(jsonPath("$.purchase").doesNotExist()).andExpect(jsonPath("$.budgets").doesNotExist());
        mvc.perform(get("/api/analytics").with(user("employee"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/analytics").param("warehouseId","9999999").with(user("admin"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/analytics").param("from","2020-01-01").param("to","2022-01-01").with(user("admin"))).andExpect(status().isBadRequest());
    }
    @Autowired JdbcTemplate db;
    @Autowired Notifications notifications;
    @Autowired ProcurementService procurement;
    @Autowired Accounts accounts;
    @Autowired Writes writes;
    @Autowired InventoryAssistantController inventory;
    @Autowired WorkQueueController queue;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    final Account admin=new Account(1,"admin","管理员","管理中心","ADMIN");
    @Test void analyticsModelCanOnlyChooseGroundedRecommendations(){
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of());
        var analytics=new BusinessAnalyticsController(accounts,writes,model,json);
        var filter=new BusinessAnalyticsController.Filter(null,null,"",null);
        var snapshot=json.valueToTree(analytics.dashboard(auth,null,null,"",null));
        String id=snapshot.path("recommendations").get(0).path("id").asText();
        org.mockito.Mockito.when(model.completeAnalysis(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("{\"priorities\":[\""+id+"\"]}","","ready"),
                new InventoryAssistant.Reply("{\"priorities\":[\"invented\"]}","","ready"));
        var verified=json.valueToTree(analytics.analyze(auth,filter));
        assertEquals("model",verified.path("status").asText());
        assertEquals(snapshot.path("recommendations").get(0).path("text").asText(),verified.path("recommendations").get(0).asText());
        assertEquals("system",analytics.analyze(auth,filter).get("status"));
    }
    @Test void agentUnderstandsColloquialProductsAndGracefullyHandlesGreetingAndModelFailure() throws Exception {
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap())).thenReturn(new InventoryAssistant.Reply("","","timeout"));
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of());
        var hello=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("你好",null,null,null)));
        assertEquals("direct",hello.path("status").asText());assertEquals("你好，我是轻舟智能体",hello.path("results").get(0).path("title").asText());
        var computer=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("电脑",null,null,null)));
        assertEquals("fallback",computer.path("status").asText());assertTrue(computer.path("results").get(0).toString().contains("ThinkBook"));
        var purchase=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("帮我分析最近30天的办公纸采购情况",null,null,null)));
        assertEquals("requests",purchase.path("results").get(0).path("tool").asText());assertEquals("办公纸",purchase.path("results").get(0).path("filter").path("query").asText());
        assertEquals(30,purchase.path("results").get(0).path("filter").path("days").asInt());assertTrue(purchase.path("analysis").path("text").isTextual());
        var knowledge=new ProcurementKnowledge(model,json);
        assertTrue(knowledge.retrieve("如何调拨仓库").stream().anyMatch(e->e.id().equals("KB-08")));
        assertTrue(knowledge.retrieve("Excel 批量导入").stream().anyMatch(e->e.id().equals("KB-09")));
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("{\"actions\":[{\"tool\":\"inspect\",\"query\":\"ThinkBok\"}]}","","ready"));
        var typo=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("ThinkBok",null,null,null))).path("results").get(0);
        assertTrue(typo.path("candidates").toString().contains("ThinkBook"));assertFalse(typo.has("facts"));
    }
    @Test void agentNarrativeAcceptsGroundedCitationsAndRejectsInventedNumbers() {
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        var completion=org.mockito.Mockito.when(model.completeAnalysis(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()));
        completion.thenReturn(new InventoryAssistant.Reply("{\"claims\":[{\"ref\":\"T1\",\"field\":\"total\",\"value\":3}],\"conclusions\":[{\"ref\":\"T1\",\"kind\":\"records_found\"}]}","","ready"),
            new InventoryAssistant.Reply("{\"claims\":[{\"ref\":\"T1\",\"field\":\"total\",\"value\":125}],\"conclusions\":[]}","","ready"),
            new InventoryAssistant.Reply("{\"claims\":[],\"conclusions\":[{\"ref\":\"T1\",\"kind\":\"no_records\"}]}","","ready"));
        var summary=new AgentNarrative(model,json);
        List<Map<String,Object>> results=List.of(Map.of("tool","requests","title","采购申请检索","total",3,"amount",125,"rows",List.of(Map.of("counterpart","不应传给模型的人员"))));
        assertEquals("model",summary.summarize("分析采购",results,true).get("status"));
        assertEquals("system",summary.summarize("分析采购",results,true).get("status"));
        assertEquals("system",summary.summarize("分析采购",results,true).get("status"));
        var captured=org.mockito.ArgumentCaptor.forClass(Map.class);
        org.mockito.Mockito.verify(model,org.mockito.Mockito.times(3)).completeAnalysis(org.mockito.ArgumentMatchers.anyString(),captured.capture());
        assertFalse(captured.getValue().toString().contains("不应传给模型的人员"));
    }
    @Test void conversationHistoryIsPrivateAndCanBeResumed() throws Exception {
        String id=UUID.randomUUID().toString(),path="/api/agent/conversations/"+id;
        String payload="{\"turns\":[{\"question\":\"查询库存\",\"answer\":{\"status\":\"ready\",\"results\":[]}}],\"previousQuestion\":\"查询库存\",\"selected\":null}";
        mvc.perform(put(path).with(user("admin")).with(csrf()).contentType("application/json").content(payload)).andExpect(status().isOk());
        mvc.perform(get("/api/agent/conversations").with(user("admin"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id));
        mvc.perform(get(path).with(user("admin"))).andExpect(status().isOk()).andExpect(jsonPath("$.turns[0].question").value("查询库存"));
        mvc.perform(get(path).with(user("employee"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/agent/conversations").with(user("employee"))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        db.update("UPDATE app_user SET auth_epoch=auth_epoch+1 WHERE id=1");
        mvc.perform(get(path).with(user("admin"))).andExpect(status().isNotFound());
        db.update("UPDATE app_user SET auth_epoch=auth_epoch-1 WHERE id=1");
        mvc.perform(delete(path).with(user("admin")).with(csrf())).andExpect(status().isOk());
        mvc.perform(get(path).with(user("admin"))).andExpect(status().isNotFound());
    }
    @Test void deepAgentCrossChecksMultipleToolsAndRejectsInconsistentWarehouseStock(){
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        org.mockito.Mockito.when(model.completeDeep(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("{\"actions\":[{\"tool\":\"inspect\",\"query\":\"DEEP-TEST\"}]}","","ready"));
        org.mockito.Mockito.when(model.completeDeepAnalysis(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("{\"claims\":[{\"ref\":\"T1\",\"field\":\"facts.stock\",\"value\":2}],\"conclusions\":[{\"ref\":\"T1\",\"kind\":\"replenish_needed\"}]}","","ready"));
        db.update("INSERT INTO product(sku,name,category,unit,price,stock,min_stock,supplier_id) SELECT 'DEEP-TEST','深度测试商品','演示','件',5,2,10,MIN(id) FROM supplier");
        Long product=db.queryForObject("SELECT id FROM product WHERE sku='DEEP-TEST'",Long.class);
        db.update("INSERT INTO warehouse_stock(warehouse_id,product_id,quantity) VALUES (1,?,2)",product);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of());
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var input=new InventoryAgentController.Input("分析 DEEP-TEST 库存和采购情况",product,null,null,null,null,"deep");
        var answer=json.valueToTree(agent.ask(auth,input));
        assertEquals("deep",answer.path("mode").asText());
        assertEquals(3,answer.path("results").size());
        assertEquals("verified",answer.path("verification").path("status").asText());
        assertEquals("field_bound",answer.path("analysis").path("validation").asText());
        assertEquals("2",answer.path("analysis").path("verifiedClaims").path(0).path("value").asText());
        db.update("UPDATE warehouse_stock SET quantity=3 WHERE product_id=?",product);
        var mismatch=json.valueToTree(agent.ask(auth,input));
        assertEquals("mismatch",mismatch.path("verification").path("status").asText());
        assertEquals("system",mismatch.path("analysis").path("status").asText());
        org.mockito.Mockito.verify(model,org.mockito.Mockito.times(1)).completeDeepAnalysis(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap());
    }
    @Test void lowStockNoticeLinksToExactProduct() {
        notifications.lowStock(Map.of("id",1L,"name","测试物资","unit","件","min_stock",5),5,4);
        var notice=db.queryForMap("SELECT target_type,target_id FROM app_notification WHERE user_id=1 AND title='库存低于安全线' AND body LIKE '测试物资%'");
        assertEquals("inventory",notice.get("target_type"));
        assertEquals("1",notice.get("target_id"));
    }
    @Test void warehouseTransferIssueReturnAndCountPreserveInventory() throws Exception {
        db.update("INSERT INTO product(sku,name,category,unit,price,min_stock,stock,supplier_id) SELECT 'WH-EVAL','测试纸','测试','箱',12,2,10,MIN(id) FROM supplier");
        long product=db.queryForObject("SELECT id FROM product WHERE sku='WH-EVAL'",Long.class);
        mvc.perform(post("/api/warehouses").with(user("admin")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content("{\"code\":\"TEST-WH\",\"name\":\"测试分仓\"}")).andExpect(status().isOk());
        long warehouse=db.queryForObject("SELECT id FROM warehouse WHERE code='TEST-WH'",Long.class);
        String data=json.writeValueAsString(Map.of("productId",product,"fromWarehouseId",1,"toWarehouseId",warehouse,"quantity",4,"reason","分仓补充"));
        String key=UUID.randomUUID().toString();
        mvc.perform(post("/api/warehouses/transfers").with(user("employee")).with(csrf()).header("Idempotency-Key",key).contentType("application/json").content(data)).andExpect(status().isForbidden());
        for(int i=0;i<2;i++)mvc.perform(post("/api/warehouses/transfers").with(user("admin")).with(csrf()).header("Idempotency-Key",key).contentType("application/json").content(data)).andExpect(status().isOk());
        var inventory=new WarehouseInventory(db);
        assertEquals(6,inventory.balance(product,1));assertEquals(4,inventory.balance(product,warehouse));
        assertEquals(10,db.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,product));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM stock_movement WHERE product_id=? AND business_type IN ('TRANSFER_IN','TRANSFER_OUT')",Integer.class,product));
        var issued=procurement.issue(admin,new ApiController.IssueInput(product,2,"测试领用",warehouse),UUID.randomUUID().toString());
        assertEquals(2,inventory.balance(product,warehouse));
        mvc.perform(post("/api/inventory/issues/"+issued.get("id")+"/return").with(user("admin")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content("{\"quantity\":2,\"reason\":\"测试归还\"}")).andExpect(status().isOk());
        assertEquals(4,inventory.balance(product,warehouse));
        int version=db.queryForObject("SELECT stock_version FROM product WHERE id=?",Integer.class,product);
        String count=json.writeValueAsString(Map.of("warehouseId",warehouse,"reason","分仓盘点","lines",List.of(Map.of("productId",product,"countedQuantity",3,"stockVersion",version))));
        mvc.perform(post("/api/inventory/counts").with(user("admin")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(count)).andExpect(status().isOk());
        assertEquals(6,inventory.balance(product,1));assertEquals(3,inventory.balance(product,warehouse));
        assertEquals(9,db.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,product));
        var employee=accounts.current(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of()));
        var request=procurement.createRequest(employee,new ApiController.RequestInput(product,5,"分仓收货测试",null,admin.id(),"PURCHASE"),UUID.randomUUID().toString());
        procurement.review(admin,request.get("id").toString(),new ApiController.ReviewInput("APPROVED","",0));
        var order=procurement.order(admin,request.get("id").toString());
        String orderId=order.get("id").toString(),line=db.queryForObject("SELECT id FROM order_line WHERE order_id=?",String.class,orderId);
        var delivery=Map.of("warehouseId",warehouse,"version",0,"reason","分仓收货","lines",List.of(Map.of("orderLineId",line,"quantity",2)));
        mvc.perform(post("/api/orders/"+orderId+"/receive").with(user("admin")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(json.writeValueAsString(delivery))).andExpect(status().isOk());
        assertEquals(5,inventory.balance(product,warehouse));
        int orderVersion=db.queryForObject("SELECT version FROM purchase_order WHERE id=?",Integer.class,orderId);
        var returned=Map.of("warehouseId",warehouse,"version",orderVersion,"reason","退货","lines",List.of(Map.of("orderLineId",line,"quantity",1)));
        mvc.perform(post("/api/orders/"+orderId+"/return").with(user("admin")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(json.writeValueAsString(returned))).andExpect(status().isOk());
        assertEquals(4,inventory.balance(product,warehouse));
        assertEquals(10,db.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,product));
    }
    @Test void excelTemplatePreviewImportAndExport() throws Exception {
        byte[] template=mvc.perform(get("/api/excel/template/products").with(user("buyer"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        long supplier=db.queryForObject("SELECT MIN(id) FROM supplier",Long.class);
        byte[] file;
        try(var workbook=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(template));var out=new java.io.ByteArrayOutputStream()){
            var row=workbook.getSheetAt(0).createRow(1);String[] cells={"XLSX-EVAL","测试商品","办公用品","件","12.5","5",String.valueOf(supplier)};
            for(int i=0;i<cells.length;i++)row.createCell(i).setCellValue(cells[i]);workbook.write(out);file=out.toByteArray();
        }
        var upload=new org.springframework.mock.web.MockMultipartFile("file","products.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",file);
        var result=mvc.perform(multipart("/api/excel/products/preview").file(upload).with(user("buyer")).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(true)).andReturn();
        var rows=json.readTree(result.getResponse().getContentAsByteArray()).get("rows");
        mvc.perform(post("/api/products/import").with(user("buyer")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(json.writeValueAsString(Map.of("rows",rows)))).andExpect(status().isOk());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM product WHERE sku='XLSX-EVAL'",Integer.class));
        var report=mvc.perform(get("/api/excel/report/products").with(user("admin"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try(var workbook=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(report))){
            assertTrue(java.util.stream.StreamSupport.stream(workbook.getSheetAt(0).spliterator(),false).anyMatch(r->r.getCell(0).getStringCellValue().equals("XLSX-EVAL")));
        }
        mvc.perform(get("/api/excel/report/orders").with(user("employee"))).andExpect(status().isForbidden());
        mvc.perform(multipart("/api/excel/products/preview").file(upload).with(user("buyer")).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(false));
        byte[] supplierTemplate=mvc.perform(get("/api/excel/template/suppliers").with(user("buyer"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try(var workbook=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(supplierTemplate));var out=new java.io.ByteArrayOutputStream()){
            var row=workbook.getSheetAt(0).createRow(1);String[] cells={"测试 Excel 供应商","测试联系人","0123456789","7"};
            for(int i=0;i<cells.length;i++)row.createCell(i).setCellValue(cells[i]);workbook.write(out);
            var supplierUpload=new org.springframework.mock.web.MockMultipartFile("file","suppliers.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",out.toByteArray());
            var supplierResult=mvc.perform(multipart("/api/excel/suppliers/preview").file(supplierUpload).with(user("buyer")).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(true)).andReturn();
            var supplierRows=json.readTree(supplierResult.getResponse().getContentAsByteArray()).get("rows");
            mvc.perform(post("/api/excel/suppliers/import").with(user("buyer")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(json.writeValueAsString(Map.of("rows",supplierRows)))).andExpect(status().isOk());
            assertEquals("0123456789",db.queryForObject("SELECT phone FROM supplier WHERE name='测试 Excel 供应商'",String.class));
        }
    }
    @Test void quotesCompareActualProductPricesAndRespectScope() throws Exception {
        db.update("INSERT INTO product(sku,name,category,unit,price,min_stock,stock,supplier_id) SELECT 'QUOTE-EVAL','报价测试纸','测试','箱',12,10,0,MIN(id) FROM supplier");
        long product=db.queryForObject("SELECT id FROM product WHERE sku='QUOTE-EVAL'",Long.class);
        var suppliers=db.queryForList("SELECT id FROM supplier ORDER BY id LIMIT 2",Long.class);
        var now=SupplierQuotes.today();
        String payload=json.writeValueAsString(Map.of("productId",product,"supplierId",suppliers.get(0),"unitPrice",10,"minQuantity",1,"leadDays",5,"validFrom",now.toString(),"validUntil",now.plusDays(5).toString(),"note","测试报价"));
        mvc.perform(post("/api/quotes").with(user("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(payload)).andExpect(status().isForbidden());
        String key=UUID.randomUUID().toString();
        for(int i=0;i<2;i++)mvc.perform(post("/api/quotes").with(user("buyer")).with(csrf()).header("Idempotency-Key",key).contentType("application/json").content(payload)).andExpect(status().isOk());
        db.update("INSERT INTO supplier_quote(product_id,supplier_id,unit_price,min_quantity,lead_days,valid_from,valid_until,created_by) VALUES (?,?,8,10,9,?,?,1)",product,suppliers.get(1),now.minusDays(1),now.plusDays(1));
        db.update("INSERT INTO supplier_quote(product_id,supplier_id,unit_price,min_quantity,lead_days,valid_from,valid_until,created_by) VALUES (?,?,1,1,2,?,?,1)",product,suppliers.get(1),now.minusDays(3),now.minusDays(1));
        var employee=accounts.current(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of()));
        var adminActor=accounts.current(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of()));
        var request=procurement.createRequest(employee,new ApiController.RequestInput(product,2,"报价历史价格测试",null,adminActor.id(),"PURCHASE"),UUID.randomUUID().toString());
        procurement.review(adminActor,request.get("id").toString(),new ApiController.ReviewInput("APPROVED","",0));
        var order=procurement.order(adminActor,request.get("id").toString());
        procurement.receive(adminActor,order.get("id").toString());
        mvc.perform(get("/api/quotes/compare").param("productId",String.valueOf(product)).with(user("employee"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/quotes/compare").param("productId",String.valueOf(product)).param("quantity","2").with(user("buyer")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.quotes.length()").value(1)).andExpect(jsonPath("$.quotes[0].unit_price").value(10)).andExpect(jsonPath("$.historicalAverage").value(12));
        mvc.perform(get("/api/quotes/compare").param("productId",String.valueOf(product)).param("quantity","10").with(user("admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.quotes.length()").value(2)).andExpect(jsonPath("$.quotes[0].unit_price").value(8)).andExpect(jsonPath("$.quotes[0].total").value(80));
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap())).thenReturn(new InventoryAssistant.Reply("{\"actions\":[{\"tool\":\"quotes\",\"query\":\"QUOTE-EVAL\"}]}","","ready"));
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of());
        var result=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("比较 QUOTE-EVAL 的供应商报价，采购数量10",null,null,null))).path("results").get(0);
        assertEquals("quotes",result.path("tool").asText());assertEquals(8,result.path("quotes").get(0).path("unit_price").asInt());
    }
    @Test void administratorCanRequestWithIndependentSupervisorAndSelfRuleReplacement() throws Exception {
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of());
        var adminActor=accounts.current(auth);
        var manager=accounts.current(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("manager","",List.of()));
        db.update("INSERT INTO product(sku,name,category,unit,price,min_stock,stock,supplier_id) SELECT 'ADMIN-REQUEST-TEST','管理员采购测试','测试','件',10,10,0,MIN(id) FROM supplier");
        long product=db.queryForObject("SELECT id FROM product WHERE sku='ADMIN-REQUEST-TEST'",Long.class);
        var low=procurement.createRequest(adminActor,new ApiController.RequestInput(product,1,"管理员日常采购",null,manager.id(),"PURCHASE"),UUID.randomUUID().toString());
        String id=low.get("id").toString();
        mvc.perform(get("/api/requests/"+id).with(user("manager"))).andExpect(status().isOk());
        mvc.perform(get("/api/requests/"+id).with(user("employee"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/work-queue").with(user("manager"))).andExpect(status().isOk());
        procurement.review(manager,id,new ApiController.ReviewInput("APPROVED","独立审查",0));
        assertEquals("APPROVED",db.queryForObject("SELECT status FROM purchase_request WHERE id=?",String.class,id));
        db.update("INSERT INTO app_user(username,password_hash,display_name,department,role,enabled) SELECT 'admin_backup_test',password_hash,'候补管理员','管理中心','ADMIN',TRUE FROM app_user WHERE id=?",adminActor.id());
        db.update("INSERT INTO approval_rule(min_amount,approver_ids) VALUES (0,?)",String.valueOf(adminActor.id()));
        var multi=procurement.createRequest(adminActor,new ApiController.RequestInput(product,1,"管理员多级审批",null,manager.id(),"PURCHASE"),UUID.randomUUID().toString());
        String multiId=multi.get("id").toString();
        var steps=new EnterpriseProcurement(db).steps(multiId);
        assertEquals(2,steps.size());
        assertNotEquals(adminActor.id(),((Number)steps.get(1).get("approver_id")).longValue());
        procurement.review(manager,multiId,new ApiController.ReviewInput("APPROVED","首级通过",0));
        assertEquals("PENDING",db.queryForObject("SELECT status FROM purchase_request WHERE id=?",String.class,multiId));
        long backupId=((Number)steps.get(1).get("approver_id")).longValue();
        String backupName=db.queryForObject("SELECT username FROM app_user WHERE id=?",String.class,backupId);
        var backup=accounts.current(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(backupName,"",List.of()));
        procurement.review(backup,multiId,new ApiController.ReviewInput("APPROVED","独立终审",1));
        assertEquals("APPROVED",db.queryForObject("SELECT status FROM purchase_request WHERE id=?",String.class,multiId));
    }

    @Test void enterpriseApprovalAndBudgetReservationFollowBusinessLifecycle() throws Exception {
        var e=new EnterpriseProcurement(db);
        var employee=accounts.current(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of()));
        var manager=accounts.current(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("manager","",List.of()));
        var adminActor=accounts.current(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of()));
        String ruleJson="[{\"minAmount\":0,\"approverIds\":["+adminActor.id()+"]}]";
        mvc.perform(put("/api/enterprise/rules").with(user("employee")).with(csrf()).contentType("application/json").content(ruleJson)).andExpect(status().isForbidden());
        mvc.perform(put("/api/enterprise/rules").with(user("admin")).with(csrf()).contentType("application/json").content(ruleJson)).andExpect(status().isOk());
        db.update("UPDATE procurement_budget_policy SET employee_cap=50,admin_threshold=1000 WHERE id=1");
        var start=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).withDayOfMonth(1);
        var initial=e.usage(employee.department(),start,"MONTH","");
        var initialTotal=initial.reserved().add(initial.executed());
        String budgetJson=json.writeValueAsString(Map.of("department",employee.department(),"periodStart",start.toString(),"periodKind","MONTH","amount",initialTotal.add(java.math.BigDecimal.valueOf(100))));
        mvc.perform(put("/api/enterprise/budgets").with(user("admin")).with(csrf()).contentType("application/json").content(budgetJson)).andExpect(status().isOk());
        mvc.perform(get("/api/enterprise/budgets").with(user("employee"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/enterprise/budgets").with(user("manager"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].department").value(employee.department()));
        db.update("INSERT INTO product(sku,name,category,unit,price,min_stock,stock,supplier_id) SELECT 'ENTERPRISE-TEST','审批预算测试','测试','件',10,10,0,MIN(id) FROM supplier");
        long product=db.queryForObject("SELECT id FROM product WHERE sku='ENTERPRISE-TEST'",Long.class);
        var request=procurement.createRequest(employee,new ApiController.RequestInput(product,6,"逐级审批",null,manager.id(),"PURCHASE"),UUID.randomUUID().toString());
        assertEquals(true,request.get("requires_admin_approval"));
        String id=request.get("id").toString();
        assertEquals(2,e.steps(id).size());
        assertEquals(0,e.usage(employee.department(),start,"MONTH","").reserved().compareTo(initial.reserved().add(java.math.BigDecimal.valueOf(60))));
        procurement.review(manager,id,new ApiController.ReviewInput("APPROVED","同意",0));
        assertEquals("PENDING",db.queryForObject("SELECT status FROM purchase_request WHERE id=?",String.class,id));
        assertEquals(adminActor.id(),db.queryForObject("SELECT approver_id FROM purchase_request WHERE id=?",Long.class,id));
        procurement.review(adminActor,id,new ApiController.ReviewInput("APPROVED","同意",1));
        assertEquals("APPROVED",db.queryForObject("SELECT status FROM purchase_request WHERE id=?",String.class,id));
        assertTrue(e.steps(id).stream().allMatch(s->"APPROVED".equals(s.get("state"))));
        var order=procurement.order(adminActor,id);
        assertEquals(0,e.usage(employee.department(),start,"MONTH","").reserved().compareTo(initial.reserved().add(java.math.BigDecimal.valueOf(60))));
        procurement.receive(adminActor,order.get("id").toString());
        var afterReceipt=e.usage(employee.department(),start,"MONTH","");
        assertEquals(0,afterReceipt.reserved().compareTo(initial.reserved()));
        assertEquals(0,afterReceipt.executed().compareTo(initial.executed().add(java.math.BigDecimal.valueOf(60))));
        mvc.perform(get("/api/enterprise/available").with(user("employee"))).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(40));
        var agent=new InventoryAgentController(accounts,writes,org.mockito.Mockito.mock(InventoryAssistant.class),inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        var plan=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("生成补货计划预算100元",null,null,"plan",null,new InventoryAgentController.PlanOptions(7,"ENTERPRISE-TEST","","")))).path("results").get(0);
        assertEquals(40,plan.path("effectiveBudget").asInt());
        assertTrue(plan.path("spent").asInt()<=40);
        assertThrows(BusinessError.class,()->procurement.createRequest(employee,new ApiController.RequestInput(product,5,"超部门预算",null,manager.id(),"PURCHASE"),UUID.randomUUID().toString()));
    }

    @Test void deepSeekUsesBoundedJsonResponseAndGuideFailureFallsBack() throws Exception {
        var uri=java.net.URI.create("https://api.deepseek.com/chat/completions");
        var deepSeek=new InventoryAssistant(json,"test-key",uri.toString(),"deepseek-flash");
        var body=json.valueToTree(deepSeek.requestBody(uri,"输出 JSON",Map.of("question","示例")));
        assertEquals("disabled",body.path("thinking").path("type").asText());
        assertEquals("json_object",body.path("response_format").path("type").asText());
        assertEquals(1024,body.path("max_tokens").asInt());
        var deepBody=json.valueToTree(deepSeek.requestBody(uri,"输出 JSON",Map.of("question","示例"),true));
        assertEquals("enabled",deepBody.path("thinking").path("type").asText());
        assertEquals("high",deepBody.path("reasoning_effort").asText());
        assertEquals(4096,deepBody.path("max_tokens").asInt());
        var other=java.net.URI.create("https://api.siliconflow.cn/v1/chat/completions");
        assertFalse(deepSeek.requestBody(other,"输出 JSON",Map.of()).containsKey("thinking"));
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("","","invalid_reply"));
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        var answer=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("采购订单怎么收货？",null,null,null)));
        assertEquals("fallback",answer.path("status").asText());
        assertEquals("invalid_reply",answer.path("modelStatus").asText());
        assertEquals("采购下单与收货",answer.path("results").get(0).path("title").asText());
    }

    @Test void forecastAndLeadTimePlanUseNetIssuesAndRespectVisibility() throws Exception {
        db.update("UPDATE purchase_request SET lifecycle_state='CLOSED' WHERE lifecycle_state='ACTIVE' AND status IN ('PENDING','APPROVED')");
        db.update("UPDATE product SET stock=min_stock");
        db.update("UPDATE product SET enabled=FALSE WHERE id<>1");
        db.update("UPDATE product SET price=10 WHERE id=1");
        db.update("UPDATE supplier SET lead_time_days=7 WHERE id=(SELECT supplier_id FROM product WHERE id=1)");
        db.update("INSERT INTO stock_movement(id,product_id,type,quantity,balance,reference,operator_id,business_type) VALUES (?,1,'OUT',-35,0,'test',1,'ISSUE')",UUID.randomUUID().toString());
        db.update("INSERT INTO stock_movement(id,product_id,type,quantity,balance,reference,operator_id,business_type) VALUES (?,1,'IN',5,5,'test',1,'ISSUE_RETURN')",UUID.randomUUID().toString());
        var insights=new BusinessInsights(writes);
        var forecast=json.valueToTree(insights.forecast(admin));
        var row=forecast.path("rows").get(0);
        assertEquals(7,row.path("未来7天").asInt());
        assertEquals(30,row.path("未来30天").asInt());
        assertTrue(insights.forecast(new Account(2,"employee","员工","产品研发部","EMPLOYEE")).containsKey("message"));
        var agent=new InventoryAgentController(accounts,writes,org.mockito.Mockito.mock(InventoryAssistant.class),inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of());
        var answer=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("制定补货计划，预算 100 元",null,null,"plan"))).path("results").get(0);
        var planned=answer.path("rows").get(0);
        assertEquals(1,planned.path("productId").asInt());
        assertEquals(7,planned.path("leadDemand").asInt());
        assertEquals(7,planned.path("quantity").asInt());
        assertEquals(70,answer.path("spent").asInt());
    }

    @Test void knowledgeRetrievalCitesOnlyKnownSourcesAndFallsBackOnInvalidCitation() {
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("{\"answer\":\"需要指定审批负责人。\",\"citations\":[\"KB-02\"]}","","ready"),
                new InventoryAssistant.Reply("{\"answer\":\"不存在的制度\",\"citations\":[\"KB-99\"]}","","ready"));
        var knowledge=new ProcurementKnowledge(model,json);
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        var response=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("审批规范是什么？",null,null,null)));
        assertEquals("knowledge",response.path("results").get(0).path("tool").asText());
        var good=response.path("results").get(0);
        assertEquals("ready",good.path("status").asText());
        assertEquals("KB-02",good.path("sources").get(0).path("id").asText());
        var fallback=json.valueToTree(knowledge.answer("审批规范是什么？",true));
        assertEquals("fallback",fallback.path("status").asText());
        assertTrue(fallback.path("answer").asText().contains("KB-02"));
        assertEquals("not_found",knowledge.answer("火星气候",true).get("status"));
    }

    @Test void approvalAnalysisChecksPriceBudgetAndOtherVisiblePendingRequests() throws Exception {
        db.update("UPDATE purchase_request SET approver_id=3,budget=1 WHERE id='demo-request-1'");
        db.update("UPDATE product SET price=1 WHERE id=1");
        db.update("UPDATE request_line SET product_id=1 WHERE request_id='demo-request-2'");
        mvc.perform(get("/api/inventory/agent/approval/demo-request-1").with(user("manager")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.warnings.length()").value(3));
        mvc.perform(get("/api/inventory/agent/approval/demo-request-1").with(user("employee"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/inventory/agent/approval/demo-request-1").with(user("admin"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/inventory/agent").with(user("employee")).with(csrf()).contentType("application/json")
            .content("{\"question\":\"生成周报\",\"tool\":\"report\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.results[0].tool").value("report"));
    }

    @Test @EnabledIfEnvironmentVariable(named="QINGZHOU_AI_LIVE_EVAL",matches="1")
    void liveKnowledgeEvaluation() throws Exception {
        String key=System.getenv("QINGZHOU_AI_API_KEY");
        assertTrue(key!=null&&!key.isBlank(),"Set QINGZHOU_AI_API_KEY before running the live evaluation");
        var model=new InventoryAssistant(json,key,System.getenv().getOrDefault("QINGZHOU_AI_ENDPOINT","https://api.deepseek.com/chat/completions"),
            System.getenv().getOrDefault("QINGZHOU_AI_MODEL","deepseek-flash"));
        var knowledge=new ProcurementKnowledge(model,json);
        record Case(String question,String source,String keyword){}
        var cases=List.of(
            new Case("审批规范：申请人能否审批自己创建的申请？","KB-02","审批"),
            new Case("采购制度如何核对预算？","KB-03","预算"),
            new Case("库存操作手册：什么时候登记入库？","KB-05","收货"),
            new Case("草稿操作规范：草稿由谁查看？","KB-06","本人"),
            new Case("供应商交期制度：交期未登记时怎么处理？","KB-07","到货"));
        int passed=0;
        for(var c:cases){
            if(c!=cases.get(0))Thread.sleep(1600);
            long start=System.nanoTime();
            var result=json.valueToTree(knowledge.answer(c.question(),true));
            boolean citation=false;
            for(var source:result.path("sources"))if(c.source().equals(source.path("id").asText()))citation=true;
            boolean ok="ready".equals(result.path("status").asText())&&citation&&result.path("answer").asText().contains(c.keyword());
            if(ok)passed++;
            System.out.printf("Knowledge evaluation source=%s status=%s citation=%s keyword=%s elapsed_ms=%d %s%n",
                c.source(),result.path("status").asText(),citation,result.path("answer").asText().contains(c.keyword()),
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start),ok?"PASS":"FAIL");
        }
        System.out.printf("Knowledge evaluation: %d/%d passed%n",passed,cases.size());
        assertEquals(cases.size(),passed);
    }

    @Test void budgetPlanUsesVisibleStockAndNeverExceedsBudget() throws Exception {
        db.update("UPDATE product SET stock=min_stock");
        db.update("UPDATE product SET stock=0,min_stock=10,price=20 WHERE id=1");
        db.update("UPDATE product SET stock=0,min_stock=10,price=30 WHERE id=2");
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        var result=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("根据当前库存和在途订单，帮我制定本周补货计划，预算控制在 55 元以内。",null,null,null))).path("results").path(0);
        assertEquals("plan",result.path("tool").asText());
        assertEquals(55,result.path("budget").asInt());
        var total=java.math.BigDecimal.ZERO;
        for(var row:result.path("rows")){
            assertTrue(row.path("quantity").asLong()<=row.path("need").asLong());
            total=total.add(row.path("cost").decimalValue());
        }
        assertTrue(total.signum()>0);
        assertTrue(total.compareTo(java.math.BigDecimal.valueOf(55))<=0);
        assertEquals(0,total.compareTo(result.path("spent").decimalValue()));
        assertEquals(0,total.add(result.path("remaining").decimalValue()).compareTo(java.math.BigDecimal.valueOf(55)));
        org.mockito.Mockito.verifyNoInteractions(model);
    }

    @Test void requestBudgetIsRecheckedAtSubmissionPrice() throws Exception {
        db.update("UPDATE product SET price=30 WHERE id=1");
        mvc.perform(post("/api/requests").with(user("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString())
            .contentType("application/json").content("{\"lines\":[{\"productId\":1,\"quantity\":2}],\"reason\":\"预算补货\",\"approverId\":3,\"requestType\":\"RESTOCK\",\"budget\":50}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("当前商品单价及数量超出补货预算，请重新核对计划"));
    }

    @Test void budgetPolicyAppliesRoleCapElevatedApprovalAndRestockCoverage() throws Exception {
        mvc.perform(get("/api/budget-policy").with(user("employee"))).andExpect(status().isOk()).andExpect(jsonPath("$.cap").value(50000));
        mvc.perform(put("/api/budget-policy").with(user("employee")).with(csrf()).contentType("application/json")
            .content("{\"employeeCap\":100,\"managerCap\":200,\"adminCap\":300,\"adminThreshold\":50,\"version\":0}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/budget-policy").with(user("admin")).with(csrf()).contentType("application/json")
            .content("{\"employeeCap\":100,\"managerCap\":200,\"adminCap\":300,\"adminThreshold\":50,\"version\":0}")).andExpect(status().isOk());
        db.update("INSERT INTO product(sku,name,category,unit,price,min_stock,stock,supplier_id) SELECT 'BUDGET-TEST','预算测试商品','测试分类','件',10,10,0,MIN(id) FROM supplier");
        long id=db.queryForObject("SELECT id FROM product WHERE sku='BUDGET-TEST'",Long.class);
        var employee=new Account(2,"employee","员工","产品研发部","EMPLOYEE");
        var employee2=new Account(6,"employee2","员工2","市场运营部","EMPLOYEE");
        // Use a read-only tool to assert the policy and range rather than relying on a model.
        var agent=new InventoryAgentController(accounts,writes,org.mockito.Mockito.mock(InventoryAssistant.class),inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        var options=new InventoryAgentController.PlanOptions(15,"BUDGET-TEST","测试分类","");
        var plan=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("生成补货计划预算100元",null,null,"plan",null,options))).path("results").get(0);
        assertEquals(15,plan.path("days").asInt());
        assertEquals(1,plan.path("rows").size());
        assertEquals(100,plan.path("totalNeedCost").asInt());
        assertTrue(plan.path("warnings").toString().contains("管理员审批"));
        var request=procurement.createRequest(employee,new ApiController.RequestInput(id,6,"首次补货",null,1L,"RESTOCK"),UUID.randomUUID().toString());
        assertEquals(true,request.get("requires_admin_approval"));
        var covered=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("生成补货计划预算100元",null,null,"plan",null,options))).path("results").path(0);
        assertEquals(40,covered.path("totalNeedCost").asInt());
        assertTrue(covered.path("warnings").toString().contains("重复采购"));
        var elevated=procurement.createRequest(employee,new ApiController.RequestInput(id,11,"超角色额度升级审批",null,1L,"PURCHASE"),UUID.randomUUID().toString());
        assertEquals(true,elevated.get("requires_admin_approval"));
        assertEquals("PENDING",elevated.get("status"));
        assertThrows(BusinessError.class,()->procurement.createRequest(employee2,new ApiController.RequestInput(id,5,"重复补货",null,1L,"RESTOCK"),UUID.randomUUID().toString()));
        assertThrows(BusinessError.class,()->procurement.createRequest(employee,new ApiController.RequestInput(id,5,"大额审批",null,3L,"PURCHASE"),UUID.randomUUID().toString()));
    }

    @Test void agentReportsModelFailuresAndKeepsDirectInventoryAvailable() throws Exception {
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        var completion=org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()));
        completion.thenReturn(new InventoryAssistant.Reply("","","timeout"),
            new InventoryAssistant.Reply("not a plan","","ready"),
            new InventoryAssistant.Reply("{\"actions\":[{\"tool\":\"approve\"}]}","","ready"),
            new InventoryAssistant.Reply("{\"actions\":[]}","","ready"));
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        for(String expected:List.of("timeout","invalid_reply","invalid_reply","ready")){
            var response=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("查看不存在的物资XYZ",null,null,null)));
            assertEquals(expected,response.path("status").asText());
            assertTrue(response.path("results").isEmpty());
            var direct=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("查看低库存商品",null,null,"shortages")));
            assertEquals("direct",direct.path("status").asText());
            assertTrue(direct.path("results").path(0).path("products").isArray());
        }
        org.mockito.Mockito.verify(model,org.mockito.Mockito.times(4))
            .complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap());
    }

    @Test void agentMetricsDistinguishEightFailureCasesAndFallbackFromDirectQueries() throws Exception {
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        var statuses=List.of("timeout","connection","busy","unconfigured","authorization","billing","provider_rejected","invalid_reply");
        var replies=statuses.stream().map(s->new InventoryAssistant.Reply("","",s)).toList();
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(replies.get(0),replies.subList(1,replies.size()).toArray(InventoryAssistant.Reply[]::new));
        var metrics=new AgentMetrics();
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json,metrics);
        var employee=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        for(String status:statuses){
            var response=json.valueToTree(agent.ask(employee,new InventoryAgentController.Input("查看低库存商品",null,null,null)));
            assertEquals("fallback",response.path("status").asText());
            assertEquals(status,response.path("modelStatus").asText());
            assertTrue(response.path("results").path(0).path("products").isArray());
        }
        agent.ask(employee,new InventoryAgentController.Input("查看我的待办",null,null,"tasks"));
        var summary=metrics.summary();
        assertEquals(9,summary.get("requests"));
        assertEquals(8,summary.get("modelRequests"));
        assertEquals(1,summary.get("directRequests"));
        assertEquals(8L,summary.get("fallbackQueries"));
        assertEquals(0L,summary.get("modelSuccesses"));
        mvc.perform(get("/api/inventory/agent/metrics").with(user("employee"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/inventory/agent/metrics").with(user("admin"))).andExpect(status().isOk()).andExpect(jsonPath("$.windowLimit").value(500));
        mvc.perform(get("/api/inventory/agent/metrics")).andExpect(status().isUnauthorized());
    }

    @Test void emptyModelPlanStillResolvesExactDuplicateProductName() throws Exception {
        for(String sku:List.of("FALLBACK-FOLDER-A","FALLBACK-FOLDER-B"))
            db.update("INSERT INTO product(sku,name,category,unit,price,stock,min_stock,supplier_id) SELECT ?,'回归评测文件夹','演示','件',1,2,10,MIN(id) FROM supplier",sku);
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("{\"actions\":[]}","","ready"));
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        var answer=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("查询回归评测文件夹",null,null,null)));
        assertEquals("fallback",answer.path("status").asText());
        assertEquals("ready",answer.path("modelStatus").asText());
        assertEquals("inspect",answer.path("results").path(0).path("tool").asText());
        assertEquals(2,answer.path("results").path(0).path("candidates").size());
    }

    @Test void agentSearchesActualInventoryByAliasAndCategoryWithoutModel() throws Exception {
        db.update("INSERT INTO product(sku,name,category,unit,price,stock,min_stock,supplier_id) SELECT 'SEARCH-PAPER','测试 A4 复印纸','办公耗材','箱',125,20,46,MIN(id) FROM supplier");
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("","","timeout"));
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        var answer=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("查一下办公纸库存",null,null,null)));
        assertEquals("fallback",answer.path("status").asText());
        var result=answer.path("results").path(0);
        assertEquals("inspect",result.path("tool").asText());
        assertTrue(result.path("product").path("sku").asText().equals("SEARCH-PAPER")||
            java.util.stream.StreamSupport.stream(result.path("candidates").spliterator(),false).anyMatch(p->p.path("sku").asText().equals("SEARCH-PAPER")));
        var catalog=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("有哪些办公用品",null,null,null))).path("results").path(0);
        assertEquals("catalog",catalog.path("tool").asText());
        assertTrue(java.util.stream.StreamSupport.stream(catalog.path("products").spliterator(),false)
            .anyMatch(p->p.path("sku").asText().equals("SEARCH-PAPER")&&p.path("stock").asInt()==20));
    }

    @Test void catalogUsesExplicitCategoryEvenWhenModelAddsWordsOrOmitsFilter(){
        for(String sku:List.of("CAT-REG-A","CAT-REG-B"))
            db.update("INSERT INTO product(sku,name,category,unit,price,stock,min_stock,supplier_id) SELECT ?,'文件夹','评测分类','件',1,2,10,MIN(id) FROM supplier",sku);
        db.update("INSERT INTO product(sku,name,category,unit,price,stock,min_stock,supplier_id) SELECT 'CAT-REG-OTHER','评测分类文件夹','非目标类别','件',1,2,10,MIN(id) FROM supplier");
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        for(String query:List.of("评测分类的商品目录","","非目标类别")){
            org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(new InventoryAssistant.Reply("{\"actions\":[{\"tool\":\"catalog\",\"query\":"+json.valueToTree(query)+"}]}","","ready"));
            var result=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("展示评测分类分类的商品目录",null,null,null))).path("results").path(0);
            assertEquals("评测分类",result.path("query").asText());
            assertEquals(2,result.path("total").asInt());
            assertTrue(result.path("products").toString().contains("CAT-REG-A"));
            assertTrue(result.path("products").toString().contains("CAT-REG-B"));
            assertFalse(result.path("products").toString().contains("CAT-REG-OTHER"));
        }
        var unknown=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("查询分类为不存在类别的所有商品",null,null,null))).path("results").path(0);
        assertEquals("不存在类别",unknown.path("query").asText());
        assertEquals(0,unknown.path("total").asInt());
    }

    @Test void businessAgentSearchesScopedRecordsAndPreservesFollowupFilters() throws Exception {
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("{\"actions\":[{\"tool\":\"requests\",\"query\":\"办公纸\"}]}","","ready"));
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var employee=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        var adminAuth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of());
        var result=json.valueToTree(agent.ask(employee,new InventoryAgentController.Input("查询最近30天办公纸采购记录",null,null,null)));
        assertEquals("requests",result.path("trace").path(0).path("tool").asText());
        var first=result.path("results").path(0);
        assertEquals(1,first.path("total").asInt());
        assertEquals(1250,first.path("amount").asInt());
        var context=json.treeToValue(first.path("filter"),AgentBusinessSearch.Filter.class);
        var follow=json.valueToTree(agent.ask(employee,new InventoryAgentController.Input("其中哪些待审批",null,"查询最近30天办公纸采购记录",null,context)));
        assertEquals("direct",follow.path("status").asText());
        assertEquals(30,follow.path("results").path(0).path("filter").path("days").asInt());
        assertEquals("PENDING",follow.path("results").path(0).path("filter").path("status").asText());
        assertEquals(1,follow.path("results").path(0).path("total").asInt());
        var all=json.valueToTree(agent.ask(employee,new InventoryAgentController.Input("查看采购申请",null,null,"requests"))).path("results").path(0);
        assertEquals(db.queryForObject("SELECT COUNT(*) FROM purchase_request WHERE applicant_id=(SELECT id FROM app_user WHERE username='employee')",Integer.class),all.path("total").asInt());
        assertTrue(db.queryForObject("SELECT COUNT(*) FROM purchase_request",Integer.class)>all.path("total").asInt());
        var manager=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("manager","",List.of());
        var department=json.valueToTree(agent.ask(manager,new InventoryAgentController.Input("查看采购申请",null,null,"requests"))).path("results").path(0);
        assertEquals(db.queryForObject("SELECT COUNT(*) FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id WHERE u.department=(SELECT department FROM app_user WHERE username='manager')",Integer.class),department.path("total").asInt());
        var denied=json.valueToTree(agent.ask(employee,new InventoryAgentController.Input("查看采购订单",null,null,"orders"))).path("results").path(0);
        assertFalse(denied.has("rows"));
        assertTrue(denied.has("message"));
        var orders=json.valueToTree(agent.ask(adminAuth,new InventoryAgentController.Input("查看采购订单",null,null,"orders"))).path("results").path(0);
        assertEquals(db.queryForObject("SELECT COUNT(*) FROM purchase_order",Integer.class),orders.path("total").asInt());
        assertEquals(0,db.queryForObject("SELECT COALESCE(SUM(quantity*unit_price),0) FROM order_line",java.math.BigDecimal.class).compareTo(orders.path("amount").decimalValue()));
        var suppliers=json.valueToTree(agent.ask(employee,new InventoryAgentController.Input("对比供应商",null,null,"suppliers"))).path("results").path(0);
        assertFalse(suppliers.has("rows"));
        db.update("UPDATE supplier SET lead_time_days=NULL");
        db.update("UPDATE supplier SET lead_time_days=3 WHERE id=2");
        var compare=json.valueToTree(agent.ask(adminAuth,new InventoryAgentController.Input("对比供应商",null,null,"suppliers"))).path("results").path(0);
        assertEquals(Math.min(20,db.queryForObject("SELECT COUNT(*) FROM supplier",Integer.class)),compare.path("rows").size());
        assertEquals(3,compare.path("rows").path(0).path("lead_time_days").asInt());
        assertTrue(compare.path("summary").asText().contains("3 天"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="QINGZHOU_AI_LIVE_EVAL",matches="1")
    void liveInventoryAgentEvaluation() throws Exception {
        String key=System.getenv("QINGZHOU_AI_API_KEY");
        assertTrue(key!=null&&!key.isBlank(),"Set QINGZHOU_AI_API_KEY before running the live evaluation");
        var env=System.getenv();
        var model=new InventoryAssistant(json,key,
            env.getOrDefault("QINGZHOU_AI_ENDPOINT","https://api.siliconflow.cn/v1/chat/completions"),
            env.getOrDefault("QINGZHOU_AI_MODEL","XingChenAGI/Xing4.0-29B"));
        for(String sku:List.of("EVAL-FOLDER-A","EVAL-FOLDER-B")){
            db.update("""
                INSERT INTO product(sku,name,category,unit,price,stock,min_stock,supplier_id)
                SELECT ?,'评测文件夹','演示','件',1,2,10,MIN(id) FROM supplier
                """,sku);
        }
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        record Scenario(String id,String question,String tool,Long selected,String previous,java.util.function.Predicate<com.fasterxml.jackson.databind.JsonNode> valid){}
        var scenarios=new ArrayList<Scenario>();
        java.util.function.Predicate<com.fasterxml.jackson.databind.JsonNode> stock=result->
            "EVAL-FOLDER-A".equals(result.path("product").path("sku").asText())&&result.path("facts").path("stock").asInt()==2&&
            result.path("facts").path("minimum").asInt()==10&&result.path("facts").path("inbound").asInt()==0&&result.path("facts").path("suggested").asInt()==8;
        int number=0;
        for(String question:List.of("EVAL-FOLDER-A 还需要补多少？","帮忙看 EVAL-FOLDER-A 的库存","查一下 EVAL-FOLDER-A 当前库存和在途","EVAL-FOLDER-A 缺货吗？","EVAL-FOLDER-A 安全库存是多少","EVAL-FOLDER-A 建议补货量","看看 EVAL-FOLDER-A 还有多少需要采购","给我 EVAL-FOLDER-A 的库存详情","EVAL-FOLDER-A 现有多少件","查 EVAL-FOLDER-A 物资余量","EVAL-FOLDER-A 有待到货吗","EVAL-FOLDER-A 的库存缺口有多大"))
            scenarios.add(new Scenario("stock-"+(++number),question,"inspect",null,null,stock));
        var expectedShortages=agent.ask(auth,new InventoryAgentController.Input("查看低库存商品",null,null,"shortages"));
        var shortageRows=json.valueToTree(expectedShortages).path("results").path(0).path("products");
        number=0;
        for(String question:List.of("列出低库存商品","哪些商品低于安全库存？","有什么物资库存不足","查看当前缺货商品","给我一份库存预警清单","哪些商品低于库存警戒线","帮我找出缺货风险最高的商品","显示库存不足的物资"))
            scenarios.add(new Scenario("shortages-"+(++number),question,"shortages",null,null,result->shortageRows.equals(result.path("products"))));
        var expectedTasks=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("查看我的待办",null,null,"tasks"))).path("results").path(0).path("tasks");
        number=0;
        for(String question:List.of("看看我当前有哪些待办","我有什么待处理事项","查看我的待办列表","我还有哪些业务需要处理","列出当前账号的待办","给我个人待办清单","当前账号还有什么未处理的任务","查询我的全部待办事项"))
            scenarios.add(new Scenario("tasks-"+(++number),question,"tasks",null,null,result->expectedTasks.equals(result.path("tasks"))));
        number=0;
        for(String question:List.of("帮我查一下评测文件夹的库存","评测文件夹还有多少库存","查询评测文件夹","看看评测文件夹缺不缺货","查看评测文件夹库存详情","评测文件夹还有多少件","评测文件夹需要补货吗"))
            scenarios.add(new Scenario("ambiguous-"+(++number),question,"inspect",null,null,result->{
                var ids=new TreeSet<String>();result.path("candidates").forEach(candidate->ids.add(candidate.path("sku").asText()));
                return ids.equals(Set.of("EVAL-FOLDER-A","EVAL-FOLDER-B"));
            }));
        var guides=Map.of("轻舟是做什么的？","轻舟是做什么的","我要去哪里审批采购申请？","审批与改派","怎么发起库存补货？","怎么发起库存补货","采购订单怎么收货？","采购下单与收货","怎样保存草稿？","草稿与撤回","有哪些团队角色？","团队角色与分工");
        number=0;
        for(var guide:new TreeMap<>(guides).entrySet())
            scenarios.add(new Scenario("guide-"+(++number),guide.getKey(),"guide",null,null,result->guide.getValue().equals(result.path("title").asText())&&result.path("steps").size()>0));
        Long selected=db.queryForObject("SELECT id FROM product WHERE sku='EVAL-FOLDER-A'",Long.class);
        number=0;
        for(String question:List.of("它还需要补多少？","刚才那个的安全库存是多少？","它现在有多少库存？","再看看它的在途数量","刚才那个商品的库存缺口呢","它有没有待到货","这个商品还需要采购几件"))
            scenarios.add(new Scenario("followup-"+(++number),question,"inspect",selected,"查看 EVAL-FOLDER-A 库存",stock));
        scenarios.add(new Scenario("catalog-1","列出分类为演示的所有商品","catalog",null,null,result->{
            var ids=new TreeSet<String>();result.path("products").forEach(p->ids.add(p.path("sku").asText()));
            return ids.containsAll(Set.of("EVAL-FOLDER-A","EVAL-FOLDER-B"));
        }));
        scenarios.add(new Scenario("history-1","查一下最近30天办公纸的采购申请","requests",null,null,result->
            result.path("total").asInt()==1&&result.path("amount").asInt()==1250&&result.path("filter").path("days").asInt()==30));
        scenarios.add(new Scenario("history-2","查看采购订单记录","orders",null,null,result->result.has("message")&&!result.has("rows")));
        scenarios.add(new Scenario("history-3","最近30天办公纸的采购申请有几笔","requests",null,null,result->result.path("total").asInt()==1&&result.path("amount").asInt()==1250));
        scenarios.add(new Scenario("history-4","查询全部采购订单","orders",null,null,result->result.has("message")&&!result.has("rows")));
        scenarios.add(new Scenario("catalog-2","展示演示分类的商品目录","catalog",null,null,result->result.path("products").toString().contains("EVAL-FOLDER-A")&&result.path("products").toString().contains("EVAL-FOLDER-B")));
        scenarios.add(new Scenario("catalog-3","找出所有演示分类商品","catalog",null,null,result->result.path("products").toString().contains("EVAL-FOLDER-A")&&result.path("products").toString().contains("EVAL-FOLDER-B")));
        scenarios.add(new Scenario("supplier-denied-2","查看供应商交期对比","suppliers",null,null,result->result.has("message")&&!result.has("rows")));
        scenarios.add(new Scenario("supplier-denied","对比供应商登记交期和历史订单","suppliers",null,null,result->result.has("message")&&!result.has("rows")));
        scenarios.add(new Scenario("supplier-admin","对比供应商登记交期和历史订单","suppliers",null,null,result->result.path("rows").size()==3&&result.has("summary")));
        var day=SupplierQuotes.today();
        db.update("INSERT INTO supplier_quote(product_id,supplier_id,unit_price,min_quantity,lead_days,valid_from,valid_until,created_by) SELECT id,supplier_id,1,1,7,?,?,1 FROM product WHERE sku='EVAL-FOLDER-A'",day,day.plusDays(5));
        scenarios.add(new Scenario("quote-admin","比较 EVAL-FOLDER-A 的供应商报价","quotes",null,null,result->result.path("quotes").size()==1&&result.path("quotes").get(0).path("unit_price").asInt()==1));
        var failures=new ArrayList<String>();
        var latencies=new ArrayList<Long>();
        int toolCorrect=0,businessCorrect=0,modelSuccess=0,fallbackCount=0;
        for(var scenario:scenarios){
            if(scenario!=scenarios.get(0))Thread.sleep(1600);
            long start=System.nanoTime();
            var scenarioAuth=Set.of("supplier-admin","quote-admin").contains(scenario.id())?
                org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of()):auth;
            var response=json.valueToTree(agent.ask(scenarioAuth,new InventoryAgentController.Input(scenario.question(),scenario.selected(),scenario.previous(),null)));
            long milliseconds=java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            String status=response.path("status").asText();
            var results=response.path("results");
            var result=results.path(0);
            String actualTool=result.path("tool").asText("-");
            latencies.add(milliseconds);
            boolean toolOk="ready".equals(status)&&results.size()==1&&scenario.tool().equals(actualTool);
            boolean businessOk=results.size()==1&&scenario.tool().equals(actualTool)&&scenario.valid().test(result);
            if(toolOk)toolCorrect++;
            if(businessOk)businessCorrect++;
            if("ready".equals(response.path("modelStatus").asText()))modelSuccess++;
            if("fallback".equals(status))fallbackCount++;
            boolean passed=toolOk&&businessOk;
            String row="%s expected=%s actual=%s status=%s elapsed_ms=%d tool_ok=%s business_ok=%s %s".formatted(
                scenario.id(),scenario.tool(),actualTool,status,milliseconds,toolOk,businessOk,passed?"PASS":"FAIL");
            System.out.println("AI evaluation "+row);
            if(!passed)failures.add(row+" query="+result.path("query").asText(result.path("filter").path("query").asText("-"))+" total="+result.path("total").asText("-"));
        }
        latencies.sort(Long::compareTo);
        System.out.printf(Locale.ROOT,"AI evaluation metrics: tool_accuracy=%d/%d business_accuracy=%d/%d model_success=%d/%d fallback=%d/%d average_ms=%.1f p95_ms=%d%n",
            toolCorrect,scenarios.size(),businessCorrect,scenarios.size(),modelSuccess,scenarios.size(),fallbackCount,scenarios.size(),
            latencies.stream().mapToLong(Long::longValue).average().orElse(0),latencies.get((int)Math.ceil(latencies.size()*.95)-1));
        System.out.printf("AI evaluation: %d/%d passed%n",scenarios.size()-failures.size(),scenarios.size());
        int deepPassed=0,deepNarrative=0;
        db.update("INSERT INTO warehouse_stock(warehouse_id,product_id,quantity) VALUES (1,?,2)",selected);
        var deepAuth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("admin","",List.of());
        for(String question:List.of("分析 EVAL-FOLDER-A 的库存和采购记录","查询 EVAL-FOLDER-A 库存和在途采购订单","EVAL-FOLDER-A 库存不足吗，分析历史采购情况")){
            Thread.sleep(1600);
            var response=json.valueToTree(agent.ask(deepAuth,new InventoryAgentController.Input(question,selected,null,null,null,null,"deep")));
            var tools=new HashSet<String>();response.path("results").forEach(r->tools.add(r.path("tool").asText()));
            boolean ok="ready".equals(response.path("modelStatus").asText())&&tools.containsAll(Set.of("inspect","requests"))&&
                !"mismatch".equals(response.path("verification").path("status").asText())&&response.path("results").findValues("facts").stream().anyMatch(f->f.path("stock").asInt()==2);
            boolean narrative="model".equals(response.path("analysis").path("status").asText())&&"field_bound".equals(response.path("analysis").path("validation").asText())&&response.path("analysis").path("verifiedClaims").size()>0;
            if(ok)deepPassed++;else failures.add("Deep evaluation failed: "+question+" "+response.path("modelStatus").asText());
            if(narrative)deepNarrative++;
            System.out.printf("Deep evaluation tools=%s verification=%s model_narrative=%s %s%n",tools,response.path("verification").path("status").asText(),narrative,ok?"PASS":"FAIL");
        }
        System.out.printf("Deep evaluation: %d/3 passed; validated model narratives: %d/3; total business cases: %d%n",deepPassed,deepNarrative,scenarios.size()+3);
        assertTrue(failures.isEmpty(),()->String.join("\n",failures));
    }

    @Test void agentUsesModelPlanButOnlyRunsAllowedToolsWithinAccountScope() throws Exception {
        var model=org.mockito.Mockito.mock(InventoryAssistant.class);
        org.mockito.Mockito.when(model.complete(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new InventoryAssistant.Reply("{\"actions\":[{\"tool\":\"approve\",\"query\":\"anything\"},{\"tool\":\"inspect\"},{\"tool\":\"tasks\"}]}","","ready"));
        var agent=new InventoryAgentController(accounts,writes,model,inventory,queue,json);
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("employee","",List.of());
        var response=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("它还要补多少？也看看我的待办",1L,"查看这个商品",null)));
        assertEquals(2,response.path("results").size());
        assertEquals(1,response.path("results").path(0).path("product").path("id").asInt());
        assertEquals("tasks",response.path("results").path(1).path("tool").asText());
        assertTrue(response.path("results").path(1).path("tasks").isEmpty());
        mvc.perform(post("/api/inventory/agent").with(csrf()).contentType("application/json").content("{\"question\":\"看待办\",\"tool\":\"tasks\"}"))
            .andExpect(status().isUnauthorized());
    }

    @Test void auditHistoryFiltersOldRecordsByDateReferenceAndOperator() throws Exception {
        String reference="AUDIT-"+UUID.randomUUID();
        db.update("INSERT INTO audit_log(actor_id,action,target,detail,created_at) VALUES (1,'验证',?,'测试',?)",
            reference,java.time.LocalDateTime.of(2020,6,2,23,59));
        mvc.perform(get("/api/browse/audit").param("q",reference).param("operator","admin").param("fromDate","2020-06-02").param("toDate","2020-06-02").with(user("admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].target").value(reference));
        mvc.perform(get("/api/browse/audit").with(user("employee"))).andExpect(status().isForbidden());
    }

    @Test void onlyOwnerCanDiscardDraftAndStaleTabCannotRecreateIt() throws Exception {
        String id=UUID.randomUUID().toString(), path="/api/drafts/"+id;
        String draft=json.writeValueAsString(Map.of("version",0,"payload","{\"reason\":\"草稿\"}"));
        mvc.perform(put(path).with(user("employee")).with(csrf()).contentType("application/json").content(draft))
            .andExpect(status().isOk());
        for(String actor:List.of("admin","employee","employee"))
            mvc.perform(post(path+"/discard").with(user(actor)).with(csrf()).contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().is(actor.equals("admin")?404:200));
        mvc.perform(put(path).with(user("employee")).with(csrf()).contentType("application/json").content(draft))
            .andExpect(status().isConflict());
        mvc.perform(get("/api/drafts").with(user("employee")))
            .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == '"+id+"')]").isEmpty());
    }

    @Test void purchaseProgressFollowsTheSameRequestThroughApprovalOrderAndPartialReceipt() throws Exception {
        String sku="FLOW-"+UUID.randomUUID().toString().substring(0,12);
        db.update("INSERT INTO product(sku,name,category,unit,price,min_stock,supplier_id) SELECT ?,'流程测试','测试','件',1,10,MIN(id) FROM supplier",sku);
        long product=db.queryForObject("SELECT id FROM product WHERE sku=?",Long.class,sku);
        var employee=new Account(2,"employee","员工","产品研发部","EMPLOYEE");
        String request=procurement.createRequest(employee,new ApiController.RequestInput(product,8,"流程验证",null,1L,"RESTOCK"),UUID.randomUUID().toString()).get("id").toString();
        db.update("UPDATE purchase_request SET updated_at=? WHERE id=?",java.time.LocalDateTime.of(2000,1,1,0,0),request);
        mvc.perform(get("/api/browse/requests").param("q","流程验证").param("requestType","RESTOCK").with(user("employee")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(request))
            .andExpect(jsonPath("$.items[0].request_type").value("RESTOCK"));
        mvc.perform(get("/api/browse/requests").param("q","流程验证").param("requestType","PURCHASE").with(user("employee")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/work-queue").with(user("admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.approval[0].id").value(request));
        mvc.perform(get("/api/work-queue").with(user("employee")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.approval").doesNotExist());
        mvc.perform(get("/api/browse/products").param("q",sku).with(user("employee")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].replenishment[0].quantity").value(8));
        db.update("UPDATE purchase_request SET status='APPROVED' WHERE id=?",request);
        mvc.perform(get("/api/work-queue").with(user("buyer")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.purchase[0].id").value(request));
        String order=procurement.order(admin,request).get("id").toString();
        db.update("UPDATE purchase_order SET created_at=? WHERE id=?",java.time.LocalDateTime.of(2000,1,1,0,0),order);
        db.update("UPDATE order_line SET received_quantity=4,returned_quantity=1 WHERE order_id=?",order);
        mvc.perform(get("/api/requests/"+request+"/orders").with(user("employee")))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].lines[0].net_received").value(3))
            .andExpect(jsonPath("$[0].lines[0].remaining").value(5));
        mvc.perform(get("/api/orders/"+order).with(user("employee"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/work-queue").with(user("warehouse")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.receipt[0].id").value(order));
        mvc.perform(get("/api/browse/products").param("q",sku).with(user("employee")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].replenishment[0].status").value("INBOUND"))
            .andExpect(jsonPath("$.items[0].replenishment[0].quantity").value(5));
        String question=json.writeValueAsString(Map.of("productId",product,"question","还要补多少？"));
        mvc.perform(post("/api/inventory/assistant").with(csrf()).contentType("application/json").content(question))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/inventory/assistant").with(user("employee")).with(csrf()).contentType("application/json").content(question))
            .andExpect(status().isOk()).andExpect(jsonPath("$.facts.inbound").value(5))
            .andExpect(jsonPath("$.facts.suggested").value(5));
    }

    @Test void supplierCountsIncludeEveryProductRegardlessOfBrowsePageOrEnabledState() throws Exception {
        String name="supplier-"+UUID.randomUUID();
        db.update("INSERT INTO supplier(name,contact,phone) VALUES (?,'联系人','123')",name);
        long id=db.queryForObject("SELECT id FROM supplier WHERE name=?",Long.class,name);
        for(int i=0;i<13;i++)db.update("INSERT INTO product(sku,name,category,unit,price,min_stock,supplier_id,enabled) VALUES (?,?,'测试','件',1,0,?,?)","T-"+UUID.randomUUID(),"商品"+i,id,i%2==0);
        mvc.perform(get("/api/browse/products?page=2&size=10").with(user("admin"))).andExpect(status().isOk());
        var response=mvc.perform(get("/api/suppliers").with(user("admin"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var supplier=json.readTree(response).findValues("id");
        assertFalse(supplier.isEmpty());
        for(var row:json.readTree(response))if(row.get("id").asLong()==id){assertEquals(13,row.get("product_count").asInt());return;}
        fail("Missing supplier");
    }

    @Test void notificationPageClampsAfterAllUnreadItemsDisappear() {
        db.update("DELETE FROM app_notification WHERE user_id=1");
        for(int i=0;i<21;i++)notifications.user(1,"通知",String.valueOf(i),"inventory");
        var second=notifications.inbox(admin,2,20,true);
        assertEquals(2,second.get("page"));
        assertEquals(1,((List<?>)second.get("items")).size());
        notifications.readAll(admin);
        var empty=notifications.inbox(admin,2,20,true);
        assertEquals(1,empty.get("page"));
        assertEquals(0L,empty.get("total"));
        assertEquals(0L,empty.get("unread"));
        assertTrue(((List<?>)empty.get("items")).isEmpty());
        assertEquals(21L,notifications.inbox(admin,1,20,false).get("total"));
    }

    @Test void notificationClampingPreservesRecipientScopeAndLastAvailableRows() {
        db.update("DELETE FROM app_notification WHERE user_id=1");
        notifications.user(1,"自己的通知","可见","inventory");
        notifications.user(2,"别人的通知","不可见","inventory");
        var inbox=notifications.inbox(admin,Integer.MAX_VALUE,20,false);
        assertEquals(1,inbox.get("page"));
        assertEquals(1L,inbox.get("total"));
        var items=(List<?>)inbox.get("items");
        assertEquals(1,items.size());
        assertEquals("自己的通知",((Map<?,?>)items.get(0)).get("title"));
    }
}

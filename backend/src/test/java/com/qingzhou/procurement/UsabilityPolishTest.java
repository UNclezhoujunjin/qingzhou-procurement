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

    @Test void deepSeekUsesBoundedJsonResponseAndGuideFailureFallsBack() throws Exception {
        var uri=java.net.URI.create("https://api.deepseek.com/chat/completions");
        var deepSeek=new InventoryAssistant(json,"test-key",uri.toString(),"deepseek-flash");
        var body=json.valueToTree(deepSeek.requestBody(uri,"输出 JSON",Map.of("question","示例")));
        assertEquals("disabled",body.path("thinking").path("type").asText());
        assertEquals("json_object",body.path("response_format").path("type").asText());
        assertEquals(1024,body.path("max_tokens").asInt());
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
            var response=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("查看办公纸",null,null,null)));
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
        for(String question:List.of("EVAL-FOLDER-A 还需要补多少？","帮忙看 EVAL-FOLDER-A 的库存","查一下 EVAL-FOLDER-A 当前库存和在途","EVAL-FOLDER-A 缺货吗？","EVAL-FOLDER-A 安全库存是多少","EVAL-FOLDER-A 建议补货量","看看 EVAL-FOLDER-A 还有多少需要采购","给我 EVAL-FOLDER-A 的库存详情"))
            scenarios.add(new Scenario("stock-"+(++number),question,"inspect",null,null,stock));
        var expectedShortages=agent.ask(auth,new InventoryAgentController.Input("查看低库存商品",null,null,"shortages"));
        var shortageRows=json.valueToTree(expectedShortages).path("results").path(0).path("products");
        number=0;
        for(String question:List.of("列出低库存商品","哪些商品低于安全库存？","有什么物资库存不足","查看当前缺货商品","给我一份库存预警清单"))
            scenarios.add(new Scenario("shortages-"+(++number),question,"shortages",null,null,result->shortageRows.equals(result.path("products"))));
        var expectedTasks=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input("查看我的待办",null,null,"tasks"))).path("results").path(0).path("tasks");
        number=0;
        for(String question:List.of("看看我当前有哪些待办","我有什么待处理事项","查看我的待办列表","我还有哪些业务需要处理","列出当前账号的待办"))
            scenarios.add(new Scenario("tasks-"+(++number),question,"tasks",null,null,result->expectedTasks.equals(result.path("tasks"))));
        number=0;
        for(String question:List.of("帮我查一下评测文件夹的库存","评测文件夹还有多少库存","查询评测文件夹","看看评测文件夹缺不缺货"))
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
        for(String question:List.of("它还需要补多少？","刚才那个的安全库存是多少？","它现在有多少库存？","再看看它的在途数量"))
            scenarios.add(new Scenario("followup-"+(++number),question,"inspect",selected,"查看 EVAL-FOLDER-A 库存",stock));
        var failures=new ArrayList<String>();
        var latencies=new ArrayList<Long>();
        int toolCorrect=0,businessCorrect=0,modelSuccess=0,fallbackCount=0;
        for(var scenario:scenarios){
            if(scenario!=scenarios.get(0))Thread.sleep(1600);
            long start=System.nanoTime();
            var response=json.valueToTree(agent.ask(auth,new InventoryAgentController.Input(scenario.question(),scenario.selected(),scenario.previous(),null)));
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
            if(!passed)failures.add(row);
        }
        latencies.sort(Long::compareTo);
        System.out.printf(Locale.ROOT,"AI evaluation metrics: tool_accuracy=%d/%d business_accuracy=%d/%d model_success=%d/%d fallback=%d/%d average_ms=%.1f p95_ms=%d%n",
            toolCorrect,scenarios.size(),businessCorrect,scenarios.size(),modelSuccess,scenarios.size(),fallbackCount,scenarios.size(),
            latencies.stream().mapToLong(Long::longValue).average().orElse(0),latencies.get((int)Math.ceil(latencies.size()*.95)-1));
        System.out.printf("AI evaluation: %d/%d passed%n",scenarios.size()-failures.size(),scenarios.size());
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

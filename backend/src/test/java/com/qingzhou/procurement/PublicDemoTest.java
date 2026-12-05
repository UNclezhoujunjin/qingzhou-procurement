package com.qingzhou.procurement;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"DB_URL=","DB_PASSWORD=","QINGZHOU_AI_API_KEY=","spring.datasource.driver-class-name=org.h2.Driver"}) @ActiveProfiles("public-demo") @AutoConfigureMockMvc
class PublicDemoTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Test @org.springframework.transaction.annotation.Transactional
    void agentTaskIsPrivateToTheVisitorSessionEvenWithSharedDemoAccount() throws Exception {
        var first=new org.springframework.mock.web.MockHttpSession();var second=new org.springframework.mock.web.MockHttpSession();
        String base="/api/agent/procurement-tasks";
        var response=mvc.perform(post(base).session(first).with(user("demo")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString())
            .contentType("application/json").content("{\"budget\":500,\"days\":7,\"product\":\"\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String id=json.readTree(response).path("id").asText();
        mvc.perform(get(base+"/"+id).session(first).with(user("demo"))).andExpect(status().isOk());
        mvc.perform(get(base+"/"+id).session(second).with(user("demo"))).andExpect(status().isNotFound());
        mvc.perform(get(base).session(second).with(user("demo"))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
    @Test void isolatedDemoLoginAndPrivilegedWritesBlocked() throws Exception {
        mvc.perform(get("/api/auth/config")).andExpect(status().isOk()).andExpect(jsonPath("$.runtimeMode").value("public-demo"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM app_user WHERE username='admin'",Integer.class));
        mvc.perform(post("/api/auth/login").with(csrf()).param("username","demo").param("password","Demo@2026")).andExpect(status().isOk());
        mvc.perform(get("/api/overview").with(user("demo"))).andExpect(status().isOk());
        mvc.perform(get("/api/agent/conversations").with(user("demo"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/quotes/compare").param("productId","3").param("quantity","10").with(user("demo")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.quotes.length()").value(2));
        mvc.perform(post("/api/profile/password").with(user("demo")).with(csrf()).contentType("application/json").content("{}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/users").with(user("demo")).with(csrf()).contentType("application/json").content("{}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/backups").with(user("demo"))).andExpect(status().isForbidden());
    }
    @Test @org.springframework.transaction.annotation.Transactional
    void guidedDemoUsesActualRolesAndCompletesInventoryToReceipt() throws Exception {
        String sku="TOUR-"+UUID.randomUUID().toString().substring(0,8),key=UUID.randomUUID().toString();
        mvc.perform(post("/api/products").with(user("demo")).with(csrf()).header("Idempotency-Key",key+"-product")
            .contentType("application/json").content(json.writeValueAsString(Map.of("sku",sku,"name","体验专用资料夹","category","体验物资","unit","件","price",25,"minStock",8,"supplierId",1))))
            .andExpect(status().isOk());
        long product=db.queryForObject("SELECT id FROM product WHERE sku=?",Long.class,sku);
        mvc.perform(post("/api/inventory/agent").with(user("employee")).with(csrf()).contentType("application/json")
            .content(json.writeValueAsString(Map.of("question","查询 "+sku+" 库存与补货需求","productId",product,"tool","inspect","mode","deep"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.results[0].facts.stock").value(0)).andExpect(jsonPath("$.results[0].facts.suggested").value(8));
        long manager=db.queryForObject("SELECT id FROM app_user WHERE username='manager'",Long.class);
        String payload=json.writeValueAsString(Map.of("lines",List.of(Map.of("productId",product,"quantity",8)),"reason","公开体验补货","approverId",manager,"requestType","RESTOCK","budget",200));
        String request=mvc.perform(post("/api/requests").with(user("employee")).with(csrf()).header("Idempotency-Key",key+"-request").contentType("application/json").content(payload))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING")).andReturn().getResponse().getContentAsString();
        var req=json.readTree(request);String requestId=req.path("id").asText();
        mvc.perform(post("/api/requests").with(user("employee")).with(csrf()).header("Idempotency-Key",key+"-request").contentType("application/json").content(payload))
            .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(requestId));
        String review=json.writeValueAsString(Map.of("decision","APPROVED","note","核对需求","version",req.path("version").asInt()));
        mvc.perform(post("/api/requests/"+requestId+"/review").with(user("employee")).with(csrf()).header("Idempotency-Key",key+"-denied").contentType("application/json").content(review))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/requests/"+requestId+"/review").with(user("manager")).with(csrf()).header("Idempotency-Key",key+"-approve").contentType("application/json").content(review))
            .andExpect(status().isOk());
        String orderResponse=mvc.perform(post("/api/requests/"+requestId+"/order").with(user("buyer")).with(csrf()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var order=json.readTree(orderResponse).path("orders").get(0);
        String orderId=order.path("id").asText();
        assertEquals(0,db.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,product));
        String receipt=json.writeValueAsString(Map.of("lines",List.of(Map.of("orderLineId",order.path("lines").get(0).path("id").asText(),"quantity",8)),"reason","引导演示收货","warehouseId",1,"version",order.path("version").asInt()));
        mvc.perform(post("/api/orders/"+orderId+"/receive").with(user("warehouse")).with(csrf()).header("Idempotency-Key",key+"-receive").contentType("application/json").content(receipt)).andExpect(status().isOk());
        mvc.perform(post("/api/orders/"+orderId+"/receive").with(user("warehouse")).with(csrf()).header("Idempotency-Key",key+"-receive").contentType("application/json").content(receipt)).andExpect(status().isOk());
        assertEquals(8,db.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,product));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM stock_movement WHERE product_id=? AND business_type='PURCHASE_RECEIPT'",Integer.class,product));
        mvc.perform(get("/api/orders/"+orderId).with(user("warehouse"))).andExpect(status().isOk()).andExpect(jsonPath("$.fulfillment_status").value("RECEIVED"));
        mvc.perform(get("/api/requests/"+requestId).with(user("warehouse"))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RECEIVED"));
    }
}

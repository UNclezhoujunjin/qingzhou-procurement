package com.qingzhou.procurement;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"DB_URL=","DB_PASSWORD=","QINGZHOU_AI_API_KEY=","spring.datasource.driver-class-name=org.h2.Driver"}) @ActiveProfiles("public-demo") @AutoConfigureMockMvc
class PublicDemoTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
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
}

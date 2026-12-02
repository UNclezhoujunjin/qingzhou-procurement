package com.qingzhou.procurement;

import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** History is a display snapshot, never a source of authorization or tool execution. */
@RestController @RequestMapping("/api/agent/conversations")
class AgentConversationController {
    private final Accounts accounts; private final JdbcTemplate db; private final ObjectMapper json; private final Environment env;
    AgentConversationController(Accounts accounts,JdbcTemplate db,ObjectMapper json,Environment env){this.accounts=accounts;this.db=db;this.json=json;this.env=env;}
    private Account actor(Authentication auth){
        var a=accounts.current(auth);
        if(a.mustChangePassword()||env.acceptsProfiles(org.springframework.core.env.Profiles.of("public-demo")))throw new BusinessError(403,"当前环境不保存服务器对话");
        return a;
    }
    private int epoch(Authentication auth,Account a,boolean lock){
        int epoch=db.queryForObject("SELECT auth_epoch FROM app_user WHERE id=?"+(lock?" FOR UPDATE":""),Integer.class,a.id());
        if(auth.getPrincipal() instanceof StoredUser user&&user.version!=epoch)throw new BusinessError(401,"账号权限已变化，请重新登录");
        return epoch;
    }
    private String id(String raw){try{return UUID.fromString(raw).toString();}catch(IllegalArgumentException e){throw new BusinessError(400,"无效对话编号");}}
    @GetMapping List<Map<String,Object>> list(Authentication auth){
        var a=actor(auth);return db.queryForList("SELECT id,title,updated_at FROM agent_conversation WHERE user_id=? AND auth_epoch=? ORDER BY updated_at DESC,id LIMIT 12",a.id(),epoch(auth,a,false));
    }
    @GetMapping("/{raw}") JsonNode read(Authentication auth,@PathVariable String raw) throws Exception{
        var a=actor(auth);var rows=db.queryForList("SELECT payload FROM agent_conversation WHERE id=? AND user_id=? AND auth_epoch=?",String.class,id(raw),a.id(),epoch(auth,a,false));
        if(rows.isEmpty())throw new BusinessError(404,"对话不存在");
        return json.readTree(rows.get(0));
    }
    @PutMapping("/{raw}") @Transactional Map<String,String> save(Authentication auth,@PathVariable String raw,@RequestBody JsonNode body){
        var a=actor(auth);String id=id(raw);int epoch=epoch(auth,a,true);
        if(body==null||!body.isObject())throw new BusinessError(400,"无效对话内容");
        var turns=body.path("turns");
        if(!turns.isArray()||turns.isEmpty()||turns.size()>20)throw new BusinessError(400,"每个对话支持 1 至 20 轮");
        for(var turn:turns){if(!turn.path("question").isTextual()||turn.path("question").asText().isBlank()||turn.path("question").asText().length()>300)throw new BusinessError(400,"无效对话内容");}
        String payload=body.toString();
        if(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>200000)throw new BusinessError(400,"对话内容过长，请开启新对话");
        String title=Notifications.clip(turns.get(0).path("question").asText(),120);
        int updated=db.update("UPDATE agent_conversation SET title=?,payload=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND user_id=? AND auth_epoch=?",title,payload,id,a.id(),epoch);
        if(updated==0){
            if(db.queryForObject("SELECT COUNT(*) FROM agent_conversation WHERE user_id=? AND auth_epoch=?",Integer.class,a.id(),epoch)>=12)throw new BusinessError(409,"历史对话已满，请删除不需要的对话");
            if(db.queryForObject("SELECT COUNT(*) FROM agent_conversation WHERE id=?",Integer.class,id)>0)throw new BusinessError(404,"对话不存在");
            db.update("INSERT INTO agent_conversation(id,user_id,auth_epoch,title,payload) VALUES (?,?,?,?,?)",id,a.id(),epoch,title,payload);
        }
        return Map.of("id",id);
    }
    @DeleteMapping("/{raw}") @Transactional Map<String,String> delete(Authentication auth,@PathVariable String raw){
        var a=actor(auth);
        if(db.update("DELETE FROM agent_conversation WHERE id=? AND user_id=? AND auth_epoch=?",id(raw),a.id(),epoch(auth,a,true))!=1)throw new BusinessError(404,"对话不存在");
        return Map.of("message","已删除对话");
    }
}

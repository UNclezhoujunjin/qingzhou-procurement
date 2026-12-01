package com.qingzhou.procurement;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

@Configuration @Profile("public-demo")
class PublicDemoSafety {
    @Bean static BeanFactoryPostProcessor demoIsolation(Environment env){
        return factory->{
            if(!env.getProperty("spring.datasource.url","").equals("jdbc:h2:mem:qingzhou_public_demo;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
                ||!env.getProperty("spring.datasource.driver-class-name","").equals("org.h2.Driver")
                ||!env.getProperty("spring.datasource.username","").equals("sa")
                ||!env.getProperty("spring.datasource.password","").isEmpty()
                ||!env.getProperty("server.address","").equals("127.0.0.1")
                ||!env.getProperty("app.demo",Boolean.class,false)
                ||!env.getProperty("app.runtime-mode","").equals("public-demo"))
                throw new IllegalStateException("Public demo must use its isolated in-memory database and loopback listener.");
            if(!env.getProperty("QINGZHOU_AI_API_KEY","").isBlank()||!env.getProperty("DB_URL","").isBlank()||!env.getProperty("DB_PASSWORD","").isBlank())
                throw new IllegalStateException("Never provide production database configuration or a model key to the public demo.");
        };
    }
}

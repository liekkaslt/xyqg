package org.javaup.orders;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.*;
import java.lang.reflect.InvocationTargetException;
import java.util.*;

/** Executes the same transaction/routing cases in a freshly created random MySQL schema. */
public final class ReplayMySqlIntegrationHarness {
    static class Cases extends ReplayIntegrationTest {
        final String url,user,password;
        Cases(String url,String user,String password){this.url=url;this.user=user;this.password=password;}
        @Override HikariDataSource physicalSource(){var ds=new HikariDataSource();ds.setJdbcUrl(url);ds.setUsername(user);ds.setPassword(password);ds.setMaximumPoolSize(8);ds.setMinimumIdle(1);return ds;}
    }
    public static void main(String[] args) throws Exception {
        if(args.length!=3 || !args[0].matches("[a-zA-Z0-9.-]+") || !args[1].matches("[0-9]{1,5}"))throw new IllegalArgumentException("host port username required");
        String password=System.getenv("XYQG_MYSQL_CHECK_PASSWORD");if(password==null)throw new IllegalStateException("Missing test password environment");
        String schema="xyqg_test_replay_"+UUID.randomUUID().toString().replace("-","");
        String prefix="jdbc:mysql://"+args[0]+":"+args[1]+"/",query="?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=15000";
        try(var admin=DriverManager.getConnection(prefix+"mysql"+query,args[2],password)){
            var resources=java.nio.file.Path.of(".work/recovery-mysql/resources.properties");java.nio.file.Files.createDirectories(resources.getParent());
            java.nio.file.Files.writeString(resources,"schema="+schema+"\nstate=RUNNING\n");
            try(var statement=admin.createStatement()){statement.execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4");}
            Cases cases=new Cases(prefix+schema+query,args[2],password);
            try{
                cases.init();int total=0;
                var methods=Arrays.stream(ReplayIntegrationTest.class.getDeclaredMethods()).filter(m->m.isAnnotationPresent(org.junit.jupiter.api.Test.class)).sorted(Comparator.comparing(java.lang.reflect.Method::getName)).toList();
                for(var method:methods){cases.reset();try{method.invoke(cases);}catch(InvocationTargetException e){throw new AssertionError("MySQL recovery case failed: "+method.getName(),e.getCause());}total++;System.out.println("MYSQL_RECOVERY_PASS "+method.getName());}
                System.out.println("MYSQL_RECOVERY_TOTAL "+total);
            }finally{
                try{if(cases.runtime!=null)cases.runtime.close();}finally{if(cases.source!=null)cases.source.close();}
                if(!schema.matches("xyqg_test_replay_[a-f0-9]{32}"))throw new AssertionError("Unsafe cleanup schema");
                try(var statement=admin.createStatement()){statement.execute("DROP DATABASE "+schema);}
                java.nio.file.Files.writeString(resources,"schema="+schema+"\nstate=REMOVED\n");
                System.out.println("MYSQL_RECOVERY_TEMP_SCHEMA_REMOVED");
            }
        }
    }
}

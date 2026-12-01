package org.javaup.web;

import org.javaup.activity.ActivityCacheProperties;
import org.javaup.config.MvcConfig;
import org.javaup.config.WebExceptionAdvice;
import org.javaup.controller.*;
import org.javaup.dto.Result;
import org.javaup.security.MaintenanceAccess;
import org.javaup.service.IShopService;
import org.javaup.upload.BlogImageStorage;
import org.javaup.utils.UserHolder;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.redis.core.*;
import org.springframework.mock.web.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UploadHttpTest {
    @Configuration @EnableWebMvc @Import({MvcConfig.class,WebExceptionAdvice.class})
    static class Config {
        @Bean StringRedisTemplate redis() { return mock(StringRedisTemplate.class); }
        @Bean BlogImageStorage storage(@Value("${xyqg.upload.directory}") String directory) { return new BlogImageStorage(directory); }
        @Bean UploadController uploads(BlogImageStorage storage) { return new UploadController(storage); }
        @Bean ActivityCacheProperties access() { var p=new ActivityCacheProperties();p.setManagerUserIds(List.of(17L));return p; }
        @Bean MaintenanceAccess maintenance(ActivityCacheProperties p) { return new MaintenanceAccess(p); }
        @Bean IShopService shops() { return mock(IShopService.class); }
        @Bean ShopController controller(IShopService shops,MaintenanceAccess maintenance) { return new ShopController(shops,maintenance); }
    }
    @TempDir Path directory;
    AnnotationConfigWebApplicationContext context;
    MockMvc mvc;
    StringRedisTemplate redis;
    HashOperations<String,Object,Object> hashes;
    @BeforeEach void setup() {
        context=new AnnotationConfigWebApplicationContext();context.setServletContext(new MockServletContext());
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("uploads",Map.of("xyqg.upload.directory",directory.toString())));
        context.register(Config.class);context.refresh();redis=context.getBean(StringRedisTemplate.class);
        hashes=mock(HashOperations.class);when(redis.opsForHash()).thenReturn(hashes);
        when(hashes.entries("login:token:owner")).thenReturn(Map.of("id","17"));
        when(hashes.entries("login:token:other")).thenReturn(Map.of("id","18"));
        mvc=MockMvcBuilders.webAppContextSetup(context).build();clearInvocations(redis,hashes);
    }
    @AfterEach void close() { UserHolder.removeUser();context.close(); }
    static MockMultipartFile png() throws Exception {
        var bytes=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(1,1,BufferedImage.TYPE_INT_RGB),"png",bytes);
        return new MockMultipartFile("file","../../fake.html","text/html",bytes.toByteArray());
    }
    String upload() throws Exception {
        var result=mvc.perform(multipart("/upload/blog").file(png()).header("Authorization","owner"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true)).andReturn();
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getResponse().getContentAsString()).get("data").asText();
    }
    @Test void anonymousUploadAndDeletionAreRejected() throws Exception {
        mvc.perform(multipart("/upload/blog").file(png())).andExpect(status().isUnauthorized());
        mvc.perform(delete("/upload/blog/delete").param("name","../pom.xml")).andExpect(status().isUnauthorized());
        assertFalse(Files.exists(directory.resolve("uploads")));
    }
    @Test void realImageUsesServerOwnedNameAndIsPubliclyReadableWithoutRedis() throws Exception {
        String name=upload();assertTrue(name.matches("/uploads/17/[0-9a-f-]+\\.png"));
        clearInvocations(redis,hashes);
        mvc.perform(get("/imgs"+name)).andExpect(status().isOk()).andExpect(content().contentType("image/png"));
        verifyNoInteractions(redis,hashes);
    }
    @Test void onlyOwnerCanDeleteAndRepeatedDeletionIsHarmless() throws Exception {
        String name=upload();Path file=directory.resolve(name.substring(1));assertTrue(Files.exists(file));
        mvc.perform(delete("/upload/blog/delete").header("Authorization","other").param("name","/imgs"+name)).andExpect(status().isForbidden());
        assertTrue(Files.exists(file));
        mvc.perform(delete("/upload/blog/delete").header("Authorization","owner").param("name","/imgs"+name)).andExpect(status().isOk());
        assertFalse(Files.exists(file));
        mvc.perform(delete("/upload/blog/delete").header("Authorization","owner").param("name",name)).andExpect(status().isOk());
    }
    @Test void traversalAndGetDeletionCannotRemoveFiles() throws Exception {
        Path keep=directory.resolve("keep.txt");Files.writeString(keep,"keep");
        mvc.perform(delete("/upload/blog/delete").header("Authorization","owner").param("name","../keep.txt")).andExpect(status().isBadRequest());
        mvc.perform(get("/upload/blog/delete").header("Authorization","owner").param("name","../keep.txt")).andExpect(status().isMethodNotAllowed());
        assertEquals("keep",Files.readString(keep));
    }
    @Test void htmlPayloadIsRejectedEvenWhenNamedPng() throws Exception {
        mvc.perform(multipart("/upload/blog").file(new MockMultipartFile("file","a.png","image/png","<script>alert(1)</script>".getBytes()))
                .header("Authorization","owner")).andExpect(status().isBadRequest());
    }
    @Test void missingMediaReturns404WithoutSessionLookup() throws Exception {
        mvc.perform(get("/imgs/uploads/17/missing.png")).andExpect(status().isNotFound());verifyNoInteractions(redis,hashes);
    }
    @Test void publicShopReadsDoNotAuthorizeAnonymousOrOrdinaryWrites() throws Exception {
        var shops=context.getBean(IShopService.class);when(shops.queryById(1L)).thenReturn(Result.ok());
        mvc.perform(get("/shop/1")).andExpect(status().isOk());
        for(var request:List.of(post("/shop"),put("/shop"))) {
            mvc.perform(request.contentType("application/json").content("{\"id\":1,\"name\":\"bad\"}")).andExpect(status().isUnauthorized());
        }
        mvc.perform(put("/shop").header("Authorization","other").contentType("application/json").content("{\"id\":1,\"name\":\"bad\"}")).andExpect(status().isForbidden());
        verify(shops,never()).update(any(org.javaup.entity.Shop.class));verify(shops,never()).saveShop(any());
    }
    @Test void managerCanUpdateShop() throws Exception {
        var shops=context.getBean(IShopService.class);when(shops.update(any(org.javaup.entity.Shop.class))).thenReturn(Result.ok());
        mvc.perform(put("/shop").header("Authorization","owner").contentType("application/json").content("{\"id\":1,\"name\":\"new\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
        verify(shops).update(any(org.javaup.entity.Shop.class));
    }
}

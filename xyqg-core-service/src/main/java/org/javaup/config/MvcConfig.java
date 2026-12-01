package org.javaup.config;

import jakarta.annotation.Resource;
import org.javaup.utils.LoginInterceptor;
import org.javaup.utils.RefreshTokenInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.beans.factory.annotation.Value;
import java.nio.file.Path;

/**
 * @description: 跨域配置
 * @author: 阿星不是程序员
 **/
@Configuration
public class MvcConfig implements WebMvcConfigurer {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Value("${xyqg.upload.directory:${user.dir}/.local/uploads}")
    private String uploadDirectory;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = Path.of(uploadDirectory).toAbsolutePath().normalize().resolve("uploads").toUri().toString();
        registry.addResourceHandler("/imgs/uploads/**")
                .addResourceLocations(location.endsWith("/") ? location : location + "/");
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 登录拦截器
        registry.addInterceptor(new LoginInterceptor())
                .excludePathPatterns(
                        "/shop/**",
                        "/voucher/**",
                        "/shop-type/**",
                        "/imgs/uploads/**",
                        "/blog/hot",
                        "/user/code",
                        "/user/login",
                        "/actuator/prometheus"
                ).order(1);
        // token刷新的拦截器
        registry.addInterceptor(new RefreshTokenInterceptor(stringRedisTemplate)).addPathPatterns("/**")
                // Public metadata must remain a local-only read on a Caffeine hit, even with an Authorization header.
                .excludePathPatterns("/voucher/*/detail", "/voucher/*/stock", "/voucher/list/*", "/voucher/get", "/voucher/core-mode", "/actuator/prometheus", "/imgs/uploads/**")
                .order(0);
    }
}

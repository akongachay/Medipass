package vn.medipass;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@SpringBootApplication
@EnableAsync
public class MediPassApplication {
    public static void main(String[] args) {
        SpringApplication.run(MediPassApplication.class, args);
    }

    @Bean
    WebMvcConfigurer sharePortalForwarding() {
        return new WebMvcConfigurer() {
            @Override
            public void addViewControllers(ViewControllerRegistry registry) {
                registry.addViewController("/s").setViewName("forward:/index.html");
            }
        };
    }
}

package vn.medipass;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableAsync
public class MediPassApplication {
    public static void main(String[] args) { SpringApplication.run(MediPassApplication.class, args); }
}

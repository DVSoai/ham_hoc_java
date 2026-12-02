package vn.hamhoc;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class HamHocApplication {

    public static void main(String[] args) {
        SpringApplication.run(HamHocApplication.class, args);
    }
}
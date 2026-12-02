package vn.hamhoc.common.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "hamhoc.app")
public record AppProperties(@NotBlank String minVersion) {
}
package jp.kakuu.bulkywaste.paymentstub;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("stub")
public record StubProperties(
    @NotBlank String publicBaseUrl,
    @NotBlank String webhookUrl,
    @NotBlank String webhookSecret,
    @NotNull Duration retryInitialDelay,
    @Min(1) int maxAttempts,
    @NotNull Duration refundHang) {}

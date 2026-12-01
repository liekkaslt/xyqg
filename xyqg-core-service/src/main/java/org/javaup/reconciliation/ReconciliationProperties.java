package org.javaup.reconciliation;

import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Data @Validated
@ConfigurationProperties("seckill.reconciliation")
public class ReconciliationProperties {
    private boolean enabled=true;
    @Min(1) @Max(100) private int batchSize=25;
    @Min(30) @Max(600) private int leaseSeconds=120;
}

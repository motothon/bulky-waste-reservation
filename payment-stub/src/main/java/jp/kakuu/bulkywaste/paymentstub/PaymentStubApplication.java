package jp.kakuu.bulkywaste.paymentstub;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class PaymentStubApplication {

  public static void main(String[] args) {
    SpringApplication.run(PaymentStubApplication.class, args);
  }
}

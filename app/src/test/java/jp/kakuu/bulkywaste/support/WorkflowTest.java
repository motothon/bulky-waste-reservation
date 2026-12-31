package jp.kakuu.bulkywaste.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 業務の流れの試験。本物の PostgreSQL（Testcontainers）に、差し替えた時計・決済会社・メールで動かす。
 *
 * <p>試験の前に {@link World#reset()} で申し込み・お金の記録・枠を空にする。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, WorkflowTestConfiguration.class})
public @interface WorkflowTest {}

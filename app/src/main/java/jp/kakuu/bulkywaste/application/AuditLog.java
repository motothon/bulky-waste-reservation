package jp.kakuu.bulkywaste.application;

import java.time.Clock;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** だれが・いつ・何をしたかを残す（依頼書 6 章）。業務の変更と同じトランザクションで書く。 */
@Component
public class AuditLog {

  private final JdbcClient jdbc;
  private final Clock clock;
  private final JsonMapper json;

  public AuditLog(JdbcClient jdbc, Clock clock, JsonMapper json) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.json = json;
  }

  public void record(
      Actor actor, String action, String targetType, Object targetId, Map<String, ?> detail) {
    jdbc.sql(
            """
            INSERT INTO audit_log (occurred_at, actor_type, actor_user_id, action, target_type, target_id, detail)
            VALUES (:at, :type, :user, :action, :ttype, :tid, CAST(:detail AS jsonb))
            """)
        .param("at", Db.ts(clock.instant()))
        .param("type", actor.type().name())
        .param("user", actor.userId())
        .param("action", action)
        .param("ttype", targetType)
        .param("tid", String.valueOf(targetId))
        .param("detail", json.writeValueAsString(detail))
        .update();
  }
}

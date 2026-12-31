package jp.kakuu.bulkywaste.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.postgresql.util.PSQLException;

/** DB が拒否したことを、SQLSTATE と制約名（PostgreSQL が返すもの）で確かめる。 */
final class DbRejection {

  static final String UNIQUE = "23505";
  static final String CHECK = "23514";
  static final String FOREIGN_KEY = "23503";
  static final String NOT_NULL = "23502";
  static final String PRIVILEGE = "42501";

  private DbRejection() {}

  static PSQLException rejected(Runnable action) {
    Throwable thrown = catchThrowable(action::run);
    assertThat(thrown).as("DB が拒否するはず").isNotNull();
    Throwable cause = thrown;
    while (cause != null && !(cause instanceof PSQLException)) {
      cause = cause.getCause();
    }
    assertThat(cause).as("PostgreSQL の拒否であること: " + thrown).isInstanceOf(PSQLException.class);
    return (PSQLException) cause;
  }

  static void assertRejected(String sqlState, String constraint, Runnable action) {
    PSQLException e = rejected(action);
    assertThat(e.getSQLState()).as(e.getMessage()).isEqualTo(sqlState);
    if (constraint != null) {
      assertThat(e.getServerErrorMessage().getConstraint())
          .as(e.getMessage())
          .isEqualTo(constraint);
    }
  }
}

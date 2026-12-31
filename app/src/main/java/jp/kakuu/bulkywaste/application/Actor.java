package jp.kakuu.bulkywaste.application;

/** だれが操作したか（監査ログの actor_type・actor_user_id）。 */
public record Actor(Type type, Long userId) {

  public enum Type {
    RESIDENT,
    STAFF,
    VENDOR,
    SYSTEM,
    PAYMENT_PROVIDER
  }

  public Actor {
    if ((type == Type.STAFF || type == Type.VENDOR) != (userId != null)) {
      throw new IllegalArgumentException("職員と業者の操作だけが利用者 ID を持つ: " + type);
    }
  }

  public static final Actor RESIDENT = new Actor(Type.RESIDENT, null);
  public static final Actor SYSTEM = new Actor(Type.SYSTEM, null);
  public static final Actor PAYMENT_PROVIDER = new Actor(Type.PAYMENT_PROVIDER, null);

  public static Actor staff(long userId) {
    return new Actor(Type.STAFF, userId);
  }

  public static Actor vendor(long userId) {
    return new Actor(Type.VENDOR, userId);
  }

  public boolean isStaff() {
    return type == Type.STAFF;
  }
}

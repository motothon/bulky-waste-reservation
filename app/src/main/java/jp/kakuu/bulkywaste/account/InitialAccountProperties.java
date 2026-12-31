package jp.kakuu.bulkywaste.account;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 初期アカウントの初回パスワード。リポジトリには置かず、環境変数 INITIAL_STAFF_PASSWORD / INITIAL_VENDOR_PASSWORD で渡す。 */
@ConfigurationProperties("app.initial-accounts")
public record InitialAccountProperties(String staffPassword, String vendorPassword) {}

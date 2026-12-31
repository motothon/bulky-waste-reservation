-- 申し込み・支払い・返金・決済通知・監査ログ・メール記録・日次集計。
-- 金額はすべて円の整数（integer / 集計は bigint）。負にならないよう CHECK で止める。

CREATE TABLE reservation (
    id                     bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    reception_number       text        NOT NULL UNIQUE CHECK (reception_number <> ''),
    -- 確認画面 URL のトークンそのものは持たず、SHA-256 だけを持つ（DB が漏れても URL を組み立てられない）
    access_token_hash      bytea       NOT NULL UNIQUE CHECK (octet_length(access_token_hash) = 32),
    district_id            smallint    NOT NULL,
    town_id                smallint    NOT NULL,
    collection_date        date        NOT NULL,
    -- AWAITING_PAYMENT: 支払い待ちで枠を押さえている / HOLD_EXPIRED: 30 分を過ぎ枠を空けた（遅れた入金はあり得る）
    -- CONFIRMED: 支払い済みで確定 / CANCELLED: 取り消し（住民・職員・締め切り時の自動取消）
    status                 text        NOT NULL CHECK (status IN ('AWAITING_PAYMENT', 'HOLD_EXPIRED', 'CONFIRMED', 'CANCELLED')),
    hold_expires_at        timestamptz,
    channel                text        NOT NULL CHECK (channel IN ('ONLINE', 'PHONE')),
    entered_by_user_id     bigint REFERENCES app_user (id),
    applicant_name         text        NOT NULL CHECK (applicant_name <> ''),
    address_line           text        NOT NULL CHECK (address_line <> ''),
    phone                  text        NOT NULL CHECK (phone <> ''),
    email                  text        NOT NULL CHECK (position('@' IN email) > 1),
    placement              text        NOT NULL CHECK (placement <> ''),
    created_at             timestamptz NOT NULL,
    updated_at             timestamptz NOT NULL,
    cancelled_at           timestamptz,
    collection_result      text CHECK (collection_result IN ('COLLECTED', 'NOT_PUT_OUT')),
    collection_result_at   timestamptz,
    collection_result_by   bigint REFERENCES app_user (id),
    FOREIGN KEY (town_id, district_id) REFERENCES town (id, district_id),
    FOREIGN KEY (district_id, collection_date) REFERENCES collection_slot (district_id, collection_date),
    CONSTRAINT reservation_cancelled_iff_cancelled_at CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL)),
    CONSTRAINT reservation_hold_has_expiry CHECK (status <> 'AWAITING_PAYMENT' OR hold_expires_at IS NOT NULL),
    CONSTRAINT reservation_phone_has_staff CHECK ((channel = 'PHONE') = (entered_by_user_id IS NOT NULL)),
    CONSTRAINT reservation_result_complete CHECK (
        (collection_result IS NULL) = (collection_result_at IS NULL)
        AND (collection_result IS NULL) = (collection_result_by IS NULL)),
    CONSTRAINT reservation_result_only_when_confirmed CHECK (collection_result IS NULL OR status = 'CONFIRMED')
);
CREATE INDEX reservation_slot_idx ON reservation (district_id, collection_date);
CREATE INDEX reservation_phone_idx ON reservation (phone);
CREATE INDEX reservation_status_idx ON reservation (status);

-- item_accepted は常に true。(item_id, item_accepted) の外部キーで「受け付けない品目」を DB が拒否する。
CREATE TABLE reservation_item (
    reservation_id bigint   NOT NULL REFERENCES reservation (id),
    item_id        smallint NOT NULL,
    item_accepted  boolean  NOT NULL DEFAULT true CHECK (item_accepted),
    quantity       smallint NOT NULL CHECK (quantity BETWEEN 1 AND 10),
    unit_fee_yen   integer  NOT NULL CHECK (unit_fee_yen > 0),
    PRIMARY KEY (reservation_id, item_id),
    FOREIGN KEY (item_id, item_accepted) REFERENCES item (id, accepted)
);

-- 1 回の申し込みは合わせて 10 個まで（依頼書 3.1）。行をまたぐため、コミット時に検査する制約トリガーで止める。
-- 同じ申し込みへの同時の書き込みでも数え漏れないよう、先に申し込みの行を押さえてから数える。
-- FOR UPDATE だと、品目の外部キーが取る KEY SHARE の鍵とぶつかってデッドロックになる（敵対レビューで再現）ため、
-- KEY SHARE とはぶつからず、同じ鍵どうしでは順番待ちになる FOR NO KEY UPDATE を使う。
CREATE FUNCTION reservation_item_total_within_limit() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    total integer;
BEGIN
    PERFORM 1 FROM reservation WHERE id = NEW.reservation_id FOR NO KEY UPDATE;
    SELECT coalesce(sum(quantity), 0) INTO total FROM reservation_item WHERE reservation_id = NEW.reservation_id;
    IF total > 10 THEN
        RAISE EXCEPTION '1 回の申し込みは合わせて 10 個までです (reservation_id=%, total=%)', NEW.reservation_id, total
            USING ERRCODE = 'check_violation', CONSTRAINT = 'reservation_item_total_within_limit';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER reservation_item_total_within_limit
    AFTER INSERT OR UPDATE ON reservation_item
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION reservation_item_total_within_limit();

-- 1 件の申し込みに支払いは何回あってもよいが、有効（is_current）なのは最大 1 つ（Q-4）。
CREATE TABLE payment (
    id                   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    reservation_id       bigint      NOT NULL REFERENCES reservation (id),
    provider_payment_id  text        NOT NULL UNIQUE CHECK (provider_payment_id <> ''),
    order_id             text        NOT NULL CHECK (order_id <> ''),
    amount_yen           integer     NOT NULL CHECK (amount_yen > 0),
    status               text        NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    is_current           boolean     NOT NULL,
    created_at           timestamptz NOT NULL,
    -- 決済会社の通知の occurred_at（決済会社の時刻）
    provider_occurred_at timestamptz,
    -- 市の仕組みが支払い済みを確かめた日時。会計 CSV の入金日はこちら（Q-5）
    confirmed_at         timestamptz,
    -- 返金として依頼済み（結果不明を含む）の合計。失敗が確定した分は戻す。支払額を超えられない（Q-4・別紙4の422）
    refund_reserved_yen  integer     NOT NULL DEFAULT 0,
    CONSTRAINT payment_refund_within_amount CHECK (refund_reserved_yen BETWEEN 0 AND amount_yen),
    CONSTRAINT payment_confirmed_iff_succeeded CHECK ((status = 'SUCCEEDED') = (confirmed_at IS NOT NULL))
);
CREATE UNIQUE INDEX payment_one_current_per_reservation ON payment (reservation_id) WHERE is_current;

-- 支払いの行を直接書き換えて、返金の上限をすり抜けられないようにする。
--  * 金額は変えられない
--  * 返金の合計（refund_reserved_yen）は返金のトリガーからしか変えられない（直接の UPDATE はトリガーの深さが 1）
--  * どの申し込み・どの決済の支払いかは変えられない
--  * 支払い済みは最後の状態。状態と、市が確かめた日時（会計 CSV の入金日）は変えられない
--    （決済会社の occurred_at だけは、GET で先に確かめて通知が後から届いたときのために、空のときだけ入れられる）
CREATE FUNCTION payment_guard() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.amount_yen <> OLD.amount_yen THEN
        RAISE EXCEPTION '支払いの金額は変えられません (payment_id=%)', OLD.id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'payment_amount_immutable';
    END IF;
    IF NEW.refund_reserved_yen <> OLD.refund_reserved_yen AND pg_trigger_depth() < 2 THEN
        RAISE EXCEPTION '返金の合計は返金の行からしか変えられません (payment_id=%)', OLD.id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'payment_refund_reserved_by_refunds_only';
    END IF;
    IF NEW.reservation_id <> OLD.reservation_id OR NEW.provider_payment_id <> OLD.provider_payment_id
        OR NEW.order_id <> OLD.order_id THEN
        RAISE EXCEPTION '支払いの申し込み・決済の ID は変えられません (payment_id=%)', OLD.id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'payment_identity_immutable';
    END IF;
    IF OLD.status = 'SUCCEEDED' AND (
        NEW.status <> OLD.status
        OR NEW.confirmed_at IS DISTINCT FROM OLD.confirmed_at
        OR (OLD.provider_occurred_at IS NOT NULL AND NEW.provider_occurred_at IS DISTINCT FROM OLD.provider_occurred_at)) THEN
        RAISE EXCEPTION '支払い済みの支払いの状態・確かめた日時は変えられません (payment_id=%)', OLD.id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'payment_succeeded_is_final';
    END IF;
    RETURN NEW;
END;
$$;
CREATE INDEX payment_confirmed_at_idx ON payment (confirmed_at);

CREATE TABLE refund (
    id                   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id           bigint      NOT NULL REFERENCES payment (id),
    request_id           uuid        NOT NULL UNIQUE,
    amount_yen           integer     NOT NULL CHECK (amount_yen > 0),
    -- REQUESTED: 依頼した（結果不明を含む。同じ request_id で送り直す） / SUCCEEDED: 返金済みを確かめた / FAILED: 返金されないことが確定
    status               text        NOT NULL CHECK (status IN ('REQUESTED', 'SUCCEEDED', 'FAILED')),
    reason_code          text        NOT NULL CHECK (reason_code IN
        ('CANCELLATION', 'REDUCTION', 'STAFF_DISCRETION', 'LATE_PAYMENT', 'SUPERSEDED_PAYMENT', 'AFTER_DEADLINE')),
    reason_note          text,
    requested_by_user_id bigint REFERENCES app_user (id),
    requested_at         timestamptz NOT NULL,
    provider_refund_id   text UNIQUE,
    -- 市の仕組みが返金済みを確かめた日時。会計 CSV の返金日はこちら（Q-6）
    completed_at         timestamptz,
    attempt_count        integer     NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    last_attempt_at      timestamptz,
    last_error           text,
    CONSTRAINT refund_completed_iff_succeeded CHECK ((status = 'SUCCEEDED') = (completed_at IS NOT NULL)),
    CONSTRAINT refund_succeeded_has_provider_id CHECK (status <> 'SUCCEEDED' OR provider_refund_id IS NOT NULL),
    -- 職員が締め切り後に返す場合は、だれが・理由を必ず残す（依頼書 3.4）
    CONSTRAINT refund_staff_has_actor_and_note CHECK (
        reason_code <> 'STAFF_DISCRETION' OR (requested_by_user_id IS NOT NULL AND coalesce(reason_note, '') <> ''))
);
CREATE INDEX refund_payment_idx ON refund (payment_id);
CREATE INDEX refund_completed_at_idx ON refund (completed_at);

-- 返金の合計を支払いの行に積み上げ、CHECK (refund_reserved_yen <= amount_yen) で止める。
-- 支払いの行の更新は行ロックで直列になるため、同時の返金でも上限を超えない（実験記録を参照）。
CREATE FUNCTION refund_reserve_amount() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    pay_status text;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'REQUESTED' THEN
            RAISE EXCEPTION '返金は REQUESTED で作ります' USING ERRCODE = 'check_violation', CONSTRAINT = 'refund_starts_requested';
        END IF;
        UPDATE payment SET refund_reserved_yen = refund_reserved_yen + NEW.amount_yen
        WHERE id = NEW.payment_id
        RETURNING status INTO pay_status;
        IF pay_status IS DISTINCT FROM 'SUCCEEDED' THEN
            RAISE EXCEPTION '支払い済みでない支払いは返金できません (payment_id=%)', NEW.payment_id
                USING ERRCODE = 'check_violation', CONSTRAINT = 'refund_requires_succeeded_payment';
        END IF;
        RETURN NEW;
    END IF;
    -- UPDATE
    IF NEW.payment_id <> OLD.payment_id OR NEW.amount_yen <> OLD.amount_yen OR NEW.request_id <> OLD.request_id THEN
        RAISE EXCEPTION '返金の支払い・金額・request_id は変えられません'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'refund_immutable_fields';
    END IF;
    -- 返金済みを確かめた日時（会計 CSV の返金日）と決済会社の返金 ID は、返金済みになった後は変えられない
    IF OLD.status = 'SUCCEEDED' AND (NEW.completed_at IS DISTINCT FROM OLD.completed_at
        OR NEW.provider_refund_id IS DISTINCT FROM OLD.provider_refund_id) THEN
        RAISE EXCEPTION '返金済みの返金の完了日時・返金 ID は変えられません (refund_id=%)', OLD.id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'refund_succeeded_is_final';
    END IF;
    IF OLD.status <> NEW.status THEN
        IF OLD.status <> 'REQUESTED' THEN
            RAISE EXCEPTION '終わった返金の状態は変えられません (% -> %)', OLD.status, NEW.status
                USING ERRCODE = 'check_violation', CONSTRAINT = 'refund_terminal_status';
        END IF;
        IF NEW.status = 'FAILED' THEN
            UPDATE payment SET refund_reserved_yen = refund_reserved_yen - OLD.amount_yen WHERE id = OLD.payment_id;
        END IF;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER payment_guard
    BEFORE UPDATE ON payment
    FOR EACH ROW EXECUTE FUNCTION payment_guard();

CREATE TRIGGER refund_reserve_amount
    BEFORE INSERT OR UPDATE ON refund
    FOR EACH ROW EXECUTE FUNCTION refund_reserve_amount();

-- 決済会社からの通知。event_id が主キーなので、同じ通知は 1 回しか入らない
-- （受け口は INSERT ... ON CONFLICT (event_id) DO NOTHING で、入った時だけ処理する。実験記録を参照）。
CREATE TABLE payment_event (
    event_id            text        PRIMARY KEY CHECK (event_id <> ''),
    event_type          text        NOT NULL CHECK (event_type IN ('payment.succeeded', 'payment.failed')),
    provider_payment_id text        NOT NULL,
    order_id            text        NOT NULL,
    amount_yen          integer     NOT NULL CHECK (amount_yen > 0),
    occurred_at         timestamptz NOT NULL,
    received_at         timestamptz NOT NULL,
    raw_body            text        NOT NULL
);

-- だれが・いつ・何をしたか（依頼書 6 章）。追記だけを許し、書き換え・削除は DB が拒否する。
CREATE TABLE audit_log (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at   timestamptz NOT NULL,
    actor_type    text        NOT NULL CHECK (actor_type IN ('RESIDENT', 'STAFF', 'VENDOR', 'SYSTEM', 'PAYMENT_PROVIDER')),
    actor_user_id bigint REFERENCES app_user (id),
    action        text        NOT NULL CHECK (action ~ '^[A-Z][A-Z_]*$'),
    target_type   text        NOT NULL CHECK (target_type ~ '^[A-Z][A-Z_]*$'),
    target_id     text        NOT NULL CHECK (target_id <> ''),
    detail        jsonb       NOT NULL DEFAULT '{}'::jsonb,
    CONSTRAINT audit_log_user_actor_has_user CHECK ((actor_type IN ('STAFF', 'VENDOR')) = (actor_user_id IS NOT NULL))
);
CREATE INDEX audit_log_target_idx ON audit_log (target_type, target_id);

CREATE FUNCTION reject_modification() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION '% は追記のみです（% は使えません）', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;
CREATE TRIGGER audit_log_append_only
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION reject_modification();
CREATE TRIGGER audit_log_no_truncate
    BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION reject_modification();
-- お金の記録も消させない（DELETE・TRUNCATE を拒否。状態の更新は許す）
CREATE TRIGGER payment_no_delete BEFORE DELETE ON payment FOR EACH ROW EXECUTE FUNCTION reject_modification();
CREATE TRIGGER refund_no_delete BEFORE DELETE ON refund FOR EACH ROW EXECUTE FUNCTION reject_modification();
CREATE TRIGGER payment_event_no_delete BEFORE DELETE ON payment_event FOR EACH ROW EXECUTE FUNCTION reject_modification();
CREATE TRIGGER payment_no_truncate BEFORE TRUNCATE ON payment FOR EACH STATEMENT EXECUTE FUNCTION reject_modification();
CREATE TRIGGER refund_no_truncate BEFORE TRUNCATE ON refund FOR EACH STATEMENT EXECUTE FUNCTION reject_modification();
CREATE TRIGGER payment_event_no_truncate BEFORE TRUNCATE ON payment_event FOR EACH STATEMENT EXECUTE FUNCTION reject_modification();

-- 送ったメールの記録。FAILED が残っている申し込みに、職員の一覧と詳細で「メール未送信」の印を出す（既決(1)）。
CREATE TABLE mail_message (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    reservation_id  bigint      NOT NULL REFERENCES reservation (id),
    kind            text        NOT NULL CHECK (kind IN
        ('APPLICATION_RECEIVED', 'PAYMENT_COMPLETED', 'RESERVATION_CHANGED', 'RESERVATION_CANCELLED', 'REFUND_COMPLETED')),
    to_address      text        NOT NULL CHECK (position('@' IN to_address) > 1),
    subject         text        NOT NULL,
    body            text        NOT NULL,
    status          text        NOT NULL CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    created_at      timestamptz NOT NULL,
    last_attempt_at timestamptz,
    sent_at         timestamptz,
    last_error      text,
    CONSTRAINT mail_sent_iff_sent_at CHECK ((status = 'SENT') = (sent_at IS NOT NULL)),
    CONSTRAINT mail_failed_has_error CHECK (status <> 'FAILED' OR coalesce(last_error, '') <> '')
);
CREATE INDEX mail_message_unsent_idx ON mail_message (reservation_id) WHERE status <> 'SENT';

-- 会計課へ渡す日次の集計（別紙3）。(日付, 地区) が主キーなので、作り直しは上書きになり二重にならない。
CREATE TABLE daily_settlement (
    business_date      date        NOT NULL,
    district_id        smallint    NOT NULL REFERENCES district (id),
    payment_count      integer     NOT NULL CHECK (payment_count >= 0),
    payment_amount_yen bigint      NOT NULL CHECK (payment_amount_yen >= 0),
    refund_count       integer     NOT NULL CHECK (refund_count >= 0),
    refund_amount_yen  bigint      NOT NULL CHECK (refund_amount_yen >= 0),
    net_amount_yen     bigint GENERATED ALWAYS AS (payment_amount_yen - refund_amount_yen) STORED,
    generated_at       timestamptz NOT NULL,
    PRIMARY KEY (business_date, district_id),
    CONSTRAINT settlement_payment_count_matches_amount CHECK ((payment_count = 0) = (payment_amount_yen = 0)),
    CONSTRAINT settlement_refund_count_matches_amount CHECK ((refund_count = 0) = (refund_amount_yen = 0))
);

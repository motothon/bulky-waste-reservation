-- マスタ（別紙1・別紙2）と利用者、収集の枠。
-- 方針: 業務の日時は timestamptz、収集日などの暦の日は date。DB 側で now() を既定値にしない
--       （「今」はアプリの Clock だけが決める。試験で日時を指定したときに DB の時刻が混ざらないようにする）。

CREATE TABLE vendor (
    id   smallint PRIMARY KEY,
    name text NOT NULL UNIQUE CHECK (name <> '')
);

CREATE TABLE district (
    id        smallint PRIMARY KEY,
    code      text     NOT NULL UNIQUE CHECK (code ~ '^[A-Z]+$'),
    name      text     NOT NULL UNIQUE CHECK (name <> ''),
    vendor_id smallint NOT NULL UNIQUE REFERENCES vendor (id)
);

CREATE TABLE district_collection_weekday (
    district_id     smallint NOT NULL REFERENCES district (id),
    iso_day_of_week smallint NOT NULL CHECK (iso_day_of_week BETWEEN 1 AND 7),
    PRIMARY KEY (district_id, iso_day_of_week)
);

CREATE TABLE town (
    id          smallint PRIMARY KEY,
    name        text     NOT NULL UNIQUE CHECK (name <> ''),
    district_id smallint NOT NULL REFERENCES district (id),
    UNIQUE (id, district_id)
);

CREATE TABLE holiday (
    holiday_date date PRIMARY KEY,
    name         text NOT NULL CHECK (name <> '')
);

-- 受け付けない品目（別紙2のテレビ等）も行として持ち、accepted = false・手数料なしにする。
-- (id, accepted) の一意キーは、申し込みの品目から「受け付ける品目だけ」を外部キーで参照するため。
CREATE TABLE item (
    id               smallint PRIMARY KEY,
    name             text     NOT NULL UNIQUE CHECK (name <> ''),
    accepted         boolean  NOT NULL,
    fee_yen          integer,
    rejection_reason text,
    UNIQUE (id, accepted),
    CONSTRAINT item_fee_matches_acceptance CHECK (
        (accepted AND fee_yen IS NOT NULL AND fee_yen > 0 AND rejection_reason IS NULL)
        OR (NOT accepted AND fee_yen IS NULL AND rejection_reason IS NOT NULL AND rejection_reason <> '')
    )
);

-- 職員と業者。パスワードのハッシュは起動時に環境変数から入れる（リポジトリに平文を置かない）。
CREATE TABLE app_user (
    id                   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username             text     NOT NULL UNIQUE CHECK (username ~ '^[a-z0-9-]{3,32}$'),
    display_name         text     NOT NULL CHECK (display_name <> ''),
    role                 text     NOT NULL CHECK (role IN ('STAFF', 'VENDOR')),
    vendor_id            smallint REFERENCES vendor (id),
    password_hash        text CHECK (password_hash IS NULL OR password_hash LIKE '{%}%'),
    must_change_password boolean  NOT NULL DEFAULT true,
    enabled              boolean  NOT NULL DEFAULT true,
    CONSTRAINT app_user_vendor_iff_vendor_role CHECK ((role = 'VENDOR') = (vendor_id IS NOT NULL))
);

-- 地区と収集日ごとの枠。行があること自体が「その地区のその日は収集日」を表す（予約から外部キーで参照）。
-- 件数・個数はアプリが条件付き UPDATE で増減し、上限は CHECK で必ず止める（実験記録を参照）。
CREATE TABLE collection_slot (
    district_id     smallint NOT NULL REFERENCES district (id),
    collection_date date     NOT NULL,
    reserved_count  smallint NOT NULL DEFAULT 0,
    reserved_items  smallint NOT NULL DEFAULT 0,
    PRIMARY KEY (district_id, collection_date),
    CONSTRAINT slot_count_within_capacity CHECK (reserved_count BETWEEN 0 AND 30),
    CONSTRAINT slot_items_within_capacity CHECK (reserved_items BETWEEN 0 AND 60),
    -- 最初の収集日 4/6 から最後の収集日 9/30 まで（依頼書 1 章）
    CONSTRAINT collection_slot_within_trial CHECK (collection_date BETWEEN DATE '2027-04-06' AND DATE '2027-09-30')
);

-- 枠の行は、その地区の収集曜日の日にしか作れない（別紙1）。行をまたぐので CHECK ではなくトリガーで止める。
CREATE FUNCTION collection_slot_on_district_weekday() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM district_collection_weekday
                   WHERE district_id = NEW.district_id
                     AND iso_day_of_week = extract(isodow FROM NEW.collection_date)) THEN
        RAISE EXCEPTION '% は地区 % の収集曜日ではありません', NEW.collection_date, NEW.district_id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'collection_slot_on_district_weekday';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER collection_slot_on_district_weekday
    BEFORE INSERT OR UPDATE OF district_id, collection_date ON collection_slot
    FOR EACH ROW EXECUTE FUNCTION collection_slot_on_district_weekday();

-- 別紙1（地区・町名・収集の曜日・業者・祝日）、別紙2（品目・手数料）、初期アカウント、収集の枠。

INSERT INTO vendor (id, name) VALUES
    (1, '架空清掃'),
    (2, '架空環境サービス');

INSERT INTO district (id, code, name, vendor_id) VALUES
    (1, 'EAST', '東', 1),
    (2, 'WEST', '西', 2);

-- ISO の曜日番号: 1=月 2=火 3=水 4=木 5=金
INSERT INTO district_collection_weekday (district_id, iso_day_of_week) VALUES
    (1, 2), (1, 5),
    (2, 1), (2, 4);

INSERT INTO town (id, name, district_id) VALUES
    (1, '朝日町', 1),
    (2, '泉町', 1),
    (3, '梅園町', 1),
    (4, '大手町', 1),
    (5, '川上町', 2),
    (6, '桜台', 2),
    (7, '杉並木町', 2),
    (8, '高砂町', 2);

INSERT INTO holiday (holiday_date, name) VALUES
    ('2027-04-29', '昭和の日'),
    ('2027-05-03', '憲法記念日'),
    ('2027-05-04', 'みどりの日'),
    ('2027-05-05', 'こどもの日'),
    ('2027-07-19', '海の日'),
    ('2027-08-11', '山の日'),
    ('2027-09-20', '敬老の日'),
    ('2027-09-23', '秋分の日');

INSERT INTO item (id, name, accepted, fee_yen, rejection_reason) VALUES
    (1,  'いす',                         true,  400, NULL),
    (2,  '座いす',                       true,  400, NULL),
    (3,  'ふとん',                       true,  400, NULL),
    (4,  '毛布',                         true,  400, NULL),
    (5,  '電気ストーブ',                 true,  400, NULL),
    (6,  '掃除機',                       true,  400, NULL),
    (7,  '炊飯器',                       true,  400, NULL),
    (8,  'ゴルフバッグ',                 true,  400, NULL),
    (9,  'カーペット',                   true,  800, NULL),
    (10, '自転車',                       true,  800, NULL),
    (11, 'テーブル（一番長い辺が1m未満）', true,  800, NULL),
    (12, '本棚（高さ1m未満）',           true,  800, NULL),
    (13, 'ソファ（1人用）',              true,  800, NULL),
    (14, 'テーブル（一番長い辺が1m以上）', true, 1200, NULL),
    (15, '本棚（高さ1m以上）',           true, 1200, NULL),
    (16, 'たんす',                       true, 1200, NULL),
    (17, 'ベッドの枠',                   true, 1200, NULL),
    (18, 'マットレス',                   true, 1200, NULL),
    (19, '食器棚',                       true, 2000, NULL),
    (20, 'ソファ（2人以上）',            true, 2000, NULL),
    (101, 'テレビ',   false, NULL, '法律で別の出し方が決まっているため、受け付けません'),
    (102, 'エアコン', false, NULL, '法律で別の出し方が決まっているため、受け付けません'),
    (103, '冷蔵庫',   false, NULL, '法律で別の出し方が決まっているため、受け付けません'),
    (104, '洗濯機',   false, NULL, '法律で別の出し方が決まっているため、受け付けません');

-- パスワードはここでは入れない（起動時に INITIAL_STAFF_PASSWORD / INITIAL_VENDOR_PASSWORD からハッシュを入れる）。
INSERT INTO app_user (username, display_name, role, vendor_id) VALUES
    ('staff01', '受付職員1', 'STAFF', NULL),
    ('staff02', '受付職員2', 'STAFF', NULL),
    ('staff03', '受付職員3', 'STAFF', NULL),
    ('vendor-east', '架空清掃', 'VENDOR', 1),
    ('vendor-west', '架空環境サービス', 'VENDOR', 2);

-- 試行期間の収集日（最初の収集日 4/6 から最後の収集日 9/30 まで。祝日も収集する）。
INSERT INTO collection_slot (district_id, collection_date)
SELECT w.district_id, d::date
FROM generate_series(DATE '2027-04-06', DATE '2027-09-30', INTERVAL '1 day') AS d
JOIN district_collection_weekday w ON w.iso_day_of_week = extract(isodow FROM d);

-- PR #2: 申し込みの状態遷移で使う列と、受付番号の採番。

-- 受付番号（例 27-000123）。推測されてもよい番号で、確認画面の URL には使わない。
CREATE SEQUENCE reception_number_seq START 1;

ALTER TABLE reservation
    -- RESIDENT / STAFF: 住民・職員の取り消し。DEADLINE: 締め切りの時点で未払い（Q-3）。LATE_PAYMENT: 枠を空けた後の入金で枠が無かった（Q-1）
    ADD COLUMN cancel_reason   text CHECK (cancel_reason IN ('RESIDENT', 'STAFF', 'DEADLINE', 'LATE_PAYMENT')),
    -- 職員に見てほしい印（自動の全額返金・返金の失敗・金額の食い違いなど）。理由を必ず残す
    ADD COLUMN needs_attention boolean NOT NULL DEFAULT false,
    ADD COLUMN attention_note  text,
    ADD CONSTRAINT reservation_cancel_reason_iff_cancelled CHECK ((status = 'CANCELLED') = (cancel_reason IS NOT NULL)),
    ADD CONSTRAINT reservation_attention_has_note CHECK (NOT needs_attention OR coalesce(attention_note, '') <> '');

CREATE INDEX reservation_attention_idx ON reservation (id) WHERE needs_attention;
CREATE INDEX payment_reservation_idx ON payment (reservation_id);
CREATE INDEX refund_requested_idx ON refund (id) WHERE status = 'REQUESTED';

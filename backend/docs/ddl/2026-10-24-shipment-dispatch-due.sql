-- D-349: 스마트스토어 발송기한(발송지연) — 배송 행에 발송기한과 지연 사유를 둔다.
-- dispatch_due_at: 마켓이 준 발송기한(KST 기준 시각을 그대로, timestamp without time zone). 파싱 실패·다른 마켓은 NULL.
-- dispatch_delay_reason: 마켓이 준 발송지연 사유. NULL이면 없음.
-- 소유자: goottjason (sb_shipment). 추가형·nullable·멱등. 배포보다 먼저 적용한다(운영 ddl-auto=validate — 없으면 주문 그리드 SELECT가 실패한다).
-- 운영 적용: 2026-10-24, D-349 배포 전(원장 D-349). 이 파일은 2026-11-25 운영 스키마(sbshop_ro 읽기)에서 소급 작성했다 — 운영과 같다.
-- 적용: docker exec -i projects-postgres-1 psql -U goottjason -d sbshop -v ON_ERROR_STOP=1 -1 -f - < 이 파일

ALTER TABLE sb_shipment ADD COLUMN IF NOT EXISTS dispatch_due_at TIMESTAMP(6);
ALTER TABLE sb_shipment ADD COLUMN IF NOT EXISTS dispatch_delay_reason VARCHAR(500);

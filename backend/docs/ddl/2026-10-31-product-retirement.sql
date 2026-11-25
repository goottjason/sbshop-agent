-- D-361: 상품 퇴출 도구의 진행 행 — 상품 하나에 한 행(product_id UNIQUE).
-- retirement_status: IN_PROGRESS·DONE·CANCELED. advance는 IN_PROGRESS를 last_attempt_at 오름차순(NULL 먼저)으로 고른다(ix_product_retirement_due).
-- esm_confirmed_at: 사용자가 G마켓·옥션 리스팅 부재를 확인한 시각(esm-confirm). NULL이면 카페24를 지우지 않는다.
-- last_report: 마지막 회차의 마켓별 결과(JSON 문자열).
-- 소유자: sbshop(앱 계정). 새 테이블·멱등. 배포보다 먼저 적용한다(운영 ddl-auto=validate — 첫 배포가 이 테이블 부재로 기동 실패·자동 롤백됐다).
-- 운영 적용: 2026-10-31, D-361 재배포 전(원장 D-361). 이 파일은 2026-11-25 운영 스키마(pg_dump -s, sbshop_ro 읽기)에서 소급 작성했다 — 운영과 같다.
-- 적용: docker exec -i projects-postgres-1 psql -U sbshop -d sbshop -v ON_ERROR_STOP=1 -1 -f - < 이 파일

CREATE TABLE IF NOT EXISTS sb_product_retirement (
    id BIGSERIAL PRIMARY KEY,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMP(6),
    updated_at TIMESTAMP(6),
    revision BIGINT NOT NULL DEFAULT 0,
    product_id BIGINT NOT NULL,
    retirement_status VARCHAR(20) NOT NULL,
    esm_confirmed_at TIMESTAMP(6),
    attempts INTEGER NOT NULL DEFAULT 0,
    last_attempt_at TIMESTAMP(6),
    last_report TEXT,
    CONSTRAINT sb_product_retirement_product_id_key UNIQUE (product_id)
);

CREATE INDEX IF NOT EXISTS ix_product_retirement_due ON sb_product_retirement (retirement_status, last_attempt_at);

GRANT SELECT ON TABLE sb_product_retirement TO sbshop_ro;
GRANT SELECT ON SEQUENCE sb_product_retirement_id_seq TO sbshop_ro;

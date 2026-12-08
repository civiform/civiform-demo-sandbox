-- This script initializes the builder metadata database (run by the Docker Postgres entrypoint on
-- fresh local volumes and by SandboxRepository.ensureSchemaInitialized() on every builder startup).
-- Statements below must remain idempotent.

-- ============================================================
-- Harden the metadata database: revoke PUBLIC connect
-- The metadata database holds PINs and admin emails.
-- Sandbox user credentials must not be able to connect to it.
-- Dynamic SQL is used because the database is named sandbox_builder locally
-- and civiform_sandbox on AWS RDS.
-- ============================================================
DO $$
BEGIN
  EXECUTE format('REVOKE CONNECT, TEMPORARY ON DATABASE %I FROM PUBLIC', current_database());
END $$;

-- ============================================================
-- Port allocation sequence (atomic, thread-safe)
-- Allocate ports 10000–11000 for CiviForm sandbox containers
-- ============================================================
CREATE SEQUENCE IF NOT EXISTS sandbox_port_seq
  START 10000
  INCREMENT 1
  MINVALUE 10000
  MAXVALUE 11000
  CYCLE;

-- ============================================================
-- ALB listener rule priority sequence (atomic, thread-safe)
-- Used by the Terraform runtime; Docker sandboxes have no load balancer.
-- ============================================================
-- NO CYCLE is deliberate, and differs from sandbox_port_seq above. Ports are a
-- small pool that has to be recycled. Priorities are not: wrapping would hand
-- out a number a live ALB rule already holds, and the apply would fail
-- intermittently and confusingly. 49,000 values is far beyond any plausible
-- sandbox count, so exhaustion should be a loud error rather than a collision.
CREATE SEQUENCE IF NOT EXISTS sandbox_listener_priority_seq
  START 1000
  INCREMENT 2
  MINVALUE 1000
  MAXVALUE 50000
  NO CYCLE;

-- ============================================================
-- sandbox_instances: one row per live or historical sandbox
-- ============================================================
-- Column order follows SandboxRepository.mapRow so the two stay easy to diff.
CREATE TABLE IF NOT EXISTS sandbox_instances (
  id              VARCHAR(64)   PRIMARY KEY,
  city_name       VARCHAR(255)  NOT NULL,
  -- DNS label for the sandbox hostname. Nullable: the Docker runtime addresses
  -- sandboxes by host port and never assigns one. Max 63 chars per RFC 1035.
  subdomain       VARCHAR(63),
  civiform_version VARCHAR(64)  NOT NULL DEFAULT 'latest',
  status          VARCHAR(32)   NOT NULL DEFAULT 'PROVISIONING',
  url             VARCHAR(512)  NOT NULL DEFAULT '',
  admin_email     VARCHAR(255)  NOT NULL DEFAULT '',
  pin             VARCHAR(6)    NOT NULL,
  access_token    VARCHAR(64)   NOT NULL DEFAULT '',  -- Per-sandbox cookie secret
  container_id    VARCHAR(128),          -- Docker container ID (set after launch)
  host_port       INTEGER       NOT NULL,
  database_name   VARCHAR(128)  NOT NULL, -- Per-sandbox Postgres database name
  -- AWS resource ARNs, set by the Fargate/Terraform runtime only.
  target_group_arn  VARCHAR(512),
  listener_rule_arn VARCHAR(512),
  -- Priority of this sandbox's ALB listener rule, allocated from
  -- sandbox_listener_priority_seq. Recorded so teardown and debugging can find
  -- the rule without calling AWS. Null for Docker sandboxes.
  listener_priority INTEGER,
  -- Optional per-sandbox Google Analytics wiring, surfaced in the admin UI.
  google_analytics_id  VARCHAR(64),
  google_analytics_url VARCHAR(512),
  created_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
  expires_at      TIMESTAMPTZ   NOT NULL,
  -- Set when a sandbox is torn down via the portal UI delete button.
  deleted_at      TIMESTAMPTZ,
  -- Number of failed automated destruction attempts by DestroyExpiredSandboxesJob.
  destroy_attempts   INTEGER    NOT NULL DEFAULT 0,
  -- Most recent error from automated destruction, retained for SRE debugging.
  last_destroy_error TEXT
);

-- Ensure existing databases created before scheduled teardown gain the retry columns.
ALTER TABLE sandbox_instances
  ADD COLUMN IF NOT EXISTS destroy_attempts INTEGER NOT NULL DEFAULT 0,
  ADD COLUMN IF NOT EXISTS last_destroy_error TEXT;

-- Two live sandboxes sharing a subdomain would produce conflicting load balancer
-- host-header rules, so the hostname must be unique among them. Scoped to live
-- rows so a subdomain can be reused once its sandbox is torn down, and ignoring
-- NULLs so Docker sandboxes are unaffected.
CREATE UNIQUE INDEX IF NOT EXISTS sandbox_instances_subdomain_live_idx
  ON sandbox_instances (subdomain)
  WHERE deleted_at IS NULL AND subdomain IS NOT NULL;

-- ============================================================
-- persisted_durable_jobs: CiviForm-style durable background jobs
-- ============================================================
CREATE TABLE IF NOT EXISTS persisted_durable_jobs (
  id                 BIGSERIAL     PRIMARY KEY,
  job_name           VARCHAR(128)  NOT NULL,
  job_type           VARCHAR(32)   NOT NULL,
  execution_time     TIMESTAMPTZ   NOT NULL,
  success_time       TIMESTAMPTZ,
  create_time        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
  remaining_attempts INTEGER       NOT NULL DEFAULT 3,
  error_message      TEXT
);

CREATE INDEX IF NOT EXISTS persisted_durable_jobs_ready_idx
  ON persisted_durable_jobs (job_type, execution_time)
  WHERE success_time IS NULL AND remaining_attempts > 0;

-- Migration guard: clean up any rows stuck in SEEDING before the enum value is removed.
UPDATE sandbox_instances SET status = 'FAILED' WHERE status = 'SEEDING';

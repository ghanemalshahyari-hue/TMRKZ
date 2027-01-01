-- V95: the issuing certificates an administrator trusts for the model server of «المساعد الذكي» alone (ADR-174). Public
-- certificates only; no secret. What is trusted for the directory and for Keycloak is trusted for it without being repeated here.
alter table integration_setting drop constraint integration_setting_kind_check;
alter table integration_setting add constraint integration_setting_kind_check
  check (kind in ('DIRECTORY', 'OIDC', 'ASSISTANT', 'DIRECTORY_CA', 'ASSISTANT_CA'));

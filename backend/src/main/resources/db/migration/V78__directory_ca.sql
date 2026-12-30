-- V78: the issuing certificates an administrator trusts for the enterprise directory when that directory is the
-- environment's (no section saved in «إعدادات التكامل»). Public certificates only; no secret. A saved section keeps its own list.
alter table integration_setting drop constraint integration_setting_kind_check;
alter table integration_setting add constraint integration_setting_kind_check
  check (kind in ('DIRECTORY', 'OIDC', 'ASSISTANT', 'DIRECTORY_CA'));

-- V92 (owner, 31 Dec 2026; ADR-167): what an access manager may give, chosen when they are appointed, as in the movement programme.
-- Null: every role the published policy lets this manager role give. It only ever narrows the policy, never widens it.
alter table membership add column grantable_roles text[];

-- V74 (owner, 17 Dec 2026): a permission request may be taken back by whoever sent it while it waits, as in the movement programme:
-- a state of its own, so the history never calls it refused. And a system administrator always gives the final approval of permission
-- requests (GrantSource reads it from the administrator's own grant): everyone's authorisation tuples are worked out again.
alter table request drop constraint request_status_check;
alter table request add constraint request_status_check
  check (status in ('DRAFT', 'SUBMITTED', 'RETURNED', 'REJECTED', 'APPROVED', 'CLOSED', 'CANCELLED'));

insert into authz_change(person_id, source) values (null, 'V74:administrators');

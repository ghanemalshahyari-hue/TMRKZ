-- V79 (owner, 29 Dec 2026; ADR-146): «إلحاق الوحدات». A unit recorded as being with another one, by whoever is responsible for
-- it. It moves nothing: the hierarchy, the permissions and the approval chain stay as they are. A unit may be with several
-- hosts at once, but only once with the same one. Ended, never deleted (except with the unit itself, «حذف الوحدة»).
create table unit_attachment (
  id                  uuid primary key,
  unit_id             uuid not null references organization(id),
  host_id             uuid not null references organization(id),
  include_descendants boolean not null,
  -- the last day it is in force; none: until it is ended
  ends_on             date,
  note                text,
  created_by          uuid references person(id),
  created_at          timestamptz not null default now(),
  -- when the coming end was announced
  warned_at           timestamptz,
  ended_at            timestamptz,
  -- null with an end: the period ran out, or one of the two units was stopped
  ended_by            uuid references person(id),
  end_reason          text,
  check (unit_id <> host_id),
  check (ended_at is null or end_reason is not null),
  check (ended_by is null or ended_at is not null)
);
create unique index unit_attachment_open on unit_attachment(unit_id, host_id) where ended_at is null;
create index unit_attachment_host on unit_attachment(host_id);
create index unit_attachment_ends on unit_attachment(ends_on) where ended_at is null and ends_on is not null;

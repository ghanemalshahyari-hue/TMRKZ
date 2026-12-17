-- V73 (owner, 17 Dec 2026; ADR-136): a main unit may be declared in TMRKZ. Until now only HR said so (MAIN_UNIT_ID = ID, ADR-064), so an
-- installation whose units are here but whose HR source is not connected had no main unit at all. HR keeps the last word: as soon as
-- the published HR copy states a MAIN_UNIT_ID for a unit, what was declared here for that unit no longer counts.
create table unit_main_local (
  organization_id uuid primary key references organization(id) on delete cascade,
  declared_by     uuid references person(id),
  declared_at     timestamptz not null default now(),
  reason          text not null
);

-- every place that asks «is this a main unit» reads this one answer
create view main_unit as
select o.id as organization_id, 'HR'::text as said_by
  from organization o
  join hr_unit h on h.external_id = o.source_external_id and h.is_main
   and h.snapshot_id = (select s.id from hr_snapshot s where s.status = 'PUBLISHED')
union all
select l.organization_id, 'LOCAL'::text
  from unit_main_local l join organization o on o.id = l.organization_id
 where not exists (
   select 1 from hr_unit h
    where h.external_id = o.source_external_id and (h.is_main or h.main_external_id is not null)
      and h.snapshot_id = (select s.id from hr_snapshot s where s.status = 'PUBLISHED'));

-- V91 (owner, 31 Dec 2026; ADR-163): the main unit is known from HR or from the directory; nobody goes unit by unit to say it.
-- Where HR says nothing, a unit the directory states as somebody's main unit (its number and name, read at sign-in) is a main unit.
create table unit_main_directory (
  organization_id uuid primary key references organization(id) on delete cascade,
  main_number     text,
  main_name       text,
  seen_at         timestamptz not null default now()
);
create index unit_main_directory_number on unit_main_directory(main_number) where main_number is not null;

create or replace view main_unit as
select o.id as organization_id, 'HR'::text as said_by
  from organization o
  join hr_unit h on h.external_id = o.source_external_id and h.is_main
   and h.snapshot_id = (select s.id from hr_snapshot s where s.status = 'PUBLISHED')
union all
select o.id, case when l.organization_id is not null then 'LOCAL'::text else 'DIRECTORY'::text end
  from organization o
  left join unit_main_local l on l.organization_id = o.id
  left join unit_main_directory d on d.organization_id = o.id
 where (l.organization_id is not null or d.organization_id is not null)
   and not exists (
   select 1 from hr_unit h
    where h.external_id = o.source_external_id and (h.is_main or h.main_external_id is not null)
      and h.snapshot_id = (select s.id from hr_snapshot s where s.status = 'PUBLISHED'));

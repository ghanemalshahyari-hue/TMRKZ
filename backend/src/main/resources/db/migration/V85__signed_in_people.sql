-- V85 (ADR-153): whoever signs in is seen in their own unit by its access manager, as in «تنقل»; and a person's rank before the name.
alter table person_directory_profile add column placed_org_id uuid references organization(id) on delete set null;
create index person_directory_profile_placed on person_directory_profile(placed_org_id) where placed_org_id is not null;

-- Removed from the unit by a manager after the last sign-in: not listed there until they sign in again.
create view signed_in_unit as
select d.person_id, d.placed_org_id as organization_id
  from person_directory_profile d
  join person p on p.id = d.person_id and p.status = 'ACTIVE' and not coalesce(p.bootstrap, false)
 where d.placed_org_id is not null
   and not exists (select 1 from identity_link l where l.person_id = p.id and l.method = 'PLATFORM')
   and not exists (select 1 from unit_member u where u.person_id = d.person_id and u.organization_id = d.placed_org_id and u.ended_at > d.observed_at);

-- From the source in force (ADR-152): HR's rank while HR is in force, the directory's otherwise; never written twice.
create view person_ranked as
select w.id, case when w.rank is null or w.display_name like w.rank || ' %' then w.display_name else w.rank || ' ' || w.display_name end as name
  from (select p.id, p.display_name,
               nullif(trim(case when exists (select 1 from hr_source where enabled) then coalesce(h.rank_name, d.rank) else coalesce(d.rank, h.rank_name) end), '') as rank
          from person p
          left join person_directory_profile d on d.person_id = p.id
          left join hr_person h on p.source = 'HR' and h.external_id = p.source_external_id
               and h.snapshot_id = (select s.id from hr_snapshot s where s.status = 'PUBLISHED')) w;

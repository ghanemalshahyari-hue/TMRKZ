-- V89 (ADR-159): the directory's data of people already registered is read again without waiting for their next sign-in. A row written
-- that way for someone who never signed in is their data only: it does not list them as signed in.
alter table person_directory_profile add column signed_in boolean not null default true;

create or replace view signed_in_unit as
select d.person_id, d.placed_org_id as organization_id
  from person_directory_profile d
  join person p on p.id = d.person_id and p.status = 'ACTIVE' and not coalesce(p.bootstrap, false)
 where d.placed_org_id is not null
   and d.signed_in
   and not exists (select 1 from identity_link l where l.person_id = p.id and l.method = 'PLATFORM')
   and not exists (select 1 from unit_member u where u.person_id = d.person_id and u.organization_id = d.placed_org_id and u.ended_at > d.observed_at);

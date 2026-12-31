-- One place that says the level of every unit (owner, 31 Dec 2026; ADR-162): the level HR states, else the one the administrator gave
-- the unit, else its place in the structure: one below its parent, the top being the first. The same rule as
-- OrganizationHierarchy.withLevels, which builds the approval route. Nothing is stored: a unit added or moved is read as it stands.
create view unit_level as
with recursive stated as (
  select o.id, o.parent_id, coalesce(h.level, o.level) as level
    from organization o
    left join hr_unit h on h.external_id = o.source_external_id
     and h.snapshot_id = (select s.id from hr_snapshot s where s.status = 'PUBLISHED')
), t as (
  select id, coalesce(level, 1) as level from stated where parent_id is null
  union all
  select c.id, coalesce(c.level, t.level + 1) from stated c join t on c.parent_id = t.id
)
select id as organization_id, level from t;

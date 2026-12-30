-- V83 (owner, 29 Dec 2026; ADR-148): «تقسيم المنطقة إلى أجزاء». A piece of a camp or of a deployment area given to a sub-unit, or to
-- a unit attached to the one whose land it is. The outer boundary does not change; a part is ended, not deleted (it goes only
-- with its site or its unit).
create table land_part (
  id            uuid primary key,
  site_id       uuid not null references site(id) on delete cascade,
  -- the deployment area it is cut from; none: the camp itself
  area_id       uuid references deployment_area(id) on delete cascade,
  -- the part it is cut from, when a receiver divides its own among its sub-units
  parent_id     uuid references land_part(id) on delete cascade,
  unit_id       uuid not null references organization(id) on delete cascade,
  -- whose land it is
  owner_id      uuid not null references organization(id) on delete cascade,
  geom          geometry(Polygon, 4326) not null,
  shape         text not null check (shape in ('SQUARE', 'RECT', 'CIRCLE', 'POLYGON')),
  note          text,
  -- the site registered for it, once it is somebody's official stationing
  part_site_id  uuid references site(id) on delete set null,
  request_id    uuid references restationing_request(id) on delete set null,
  created_by    uuid references person(id) on delete set null,
  created_at    timestamptz not null default now(),
  -- the attachment it rested on ended: said once, until somebody decides
  loose_since   timestamptz,
  ended_at      timestamptz,
  ended_by      uuid references person(id) on delete set null,
  end_reason    text,
  check (unit_id <> owner_id),
  check (ended_at is null or end_reason is not null)
);
create index land_part_site on land_part(site_id) where ended_at is null;
create index land_part_unit on land_part(unit_id) where ended_at is null;
create index land_part_geom on land_part using gist (geom) where ended_at is null;
-- the least distance between two parts of this camp, in metres; none: they may touch
alter table site add column part_gap_m double precision check (part_gap_m >= 0 and part_gap_m <= 5000);

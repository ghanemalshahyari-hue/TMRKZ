-- Buildings and roads recorded in open map data (ADR-157), loaded from a .landdata file in «إدارة الخرائط». Information only: no rule,
-- check or approval reads them. One dataset is in use; a newer one takes its place once it is whole.
create table land_dataset (
  no           int generated always as identity primary key,
  state        text not null check (state in ('WORKING', 'READY', 'FAILED')),
  region       text not null default '',
  source       text not null default '',
  release      text not null default '',
  licence      text not null default '',
  attribution  text not null default '',
  buildings    int not null default 0,
  roads        int not null default 0,
  -- where the data was collected: outside it nothing is known
  coverage     geometry(Geometry, 4326),
  bytes        bigint not null,
  percent      int not null default 0,
  attempts     int not null default 0,
  problem      text,
  created_by   uuid references person(id) on delete set null,
  created_at   timestamptz not null default now(),
  loaded_at    timestamptz
);

-- no foreign key: the rows of a dataset go by its number, a million at a time
create table land_building (
  dataset  int not null,
  area_m2  real not null,
  geom     geometry(Geometry, 4326) not null
);
create index land_building_geom on land_building using gist (geom);

create table land_road (
  dataset  int not null,
  -- M main, L local, S service, T track
  kind     char(1) not null check (kind in ('M', 'L', 'S', 'T')),
  name     text,
  ref      text,
  geom     geometry(LineString, 4326) not null
);
create index land_road_geom on land_road using gist (geom);

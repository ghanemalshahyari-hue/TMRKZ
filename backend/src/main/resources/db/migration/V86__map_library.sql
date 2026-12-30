-- V86 (owner, 30 Dec 2026; ADR-155): «إدارة الخرائط» as in «تنقل». Maps a system administrator uploads from the browser, checked and
-- converted on this server, then published to every map page. The files are in <storage>/map-library, never in the database.
create table map_upload (
  id           uuid primary key,
  name         text not null,
  -- [{"path","size"}] in the order of the files on disk (0, 1, 2 …); a path is a label only and never names a file on the server
  files        jsonb not null,
  total_bytes  bigint not null check (total_bytes > 0),
  -- the same person choosing the same files again continues the open upload
  signature    text not null,
  replaces     uuid,
  created_by   uuid not null references person(id) on delete cascade,
  created_at   timestamptz not null default now(),
  updated_at   timestamptz not null default now()
);
create unique index map_upload_same on map_upload(created_by, signature);

create table map_library (
  id               uuid primary key,
  -- the versions of one map share it
  family_id        uuid not null,
  version          int not null default 1,
  name             text not null check (length(name) between 1 and 120),
  state            text not null check (state in ('WORKING', 'NEEDS_PLACE', 'FAILED', 'READY', 'PUBLISHED', 'HIDDEN', 'ARCHIVED')),
  -- TILES: pictures in PMTiles; VECTOR: vector tiles in PMTiles; FEATURES: GeoJSON
  kind             text check (kind in ('TILES', 'VECTOR', 'FEATURES')),
  -- BASE: a background instead of the streets; OVERLAY: drawn over the background
  role             text not null default 'BASE' check (role in ('BASE', 'OVERLAY')),
  is_default       boolean not null default false,
  shown_first      boolean not null default false,
  labels           boolean not null default false,
  opacity          double precision not null default 1 check (opacity between 0.1 and 1),
  colour           text not null default '#8b5a2b' check (colour ~ '^#[0-9a-f]{6}$'),
  sort             int not null default 100,
  min_zoom         double precision,
  max_zoom         double precision,
  attribution      text,
  -- organisations it is shown to, with the units below them; empty: everybody
  audience         jsonb not null default '[]',
  -- [{"file","type","minZoom","maxZoom","showFrom","bounds","scale","layers","bytes"}]
  parts            jsonb not null default '[]',
  bounds           jsonb,
  bytes            bigint not null default 0,
  -- the files as uploaded [{"path","size"}]; removed from the disk when the map is published
  sources          jsonb not null default '[]',
  has_sources      boolean not null default true,
  -- what the person said about the files: {"srs","corners","margin"}
  options          jsonb not null default '{}',
  report           jsonb not null default '{}',
  problem          text,
  -- what only a person can say about the file: SRS, its coordinate system; CORNERS, its four corners
  needs            text check (needs in ('SRS', 'CORNERS')),
  progress         text,
  percent          int,
  attempts         int not null default 0,
  replaces         uuid references map_library(id) on delete set null,
  created_by       uuid references person(id) on delete set null,
  created_at       timestamptz not null default now(),
  updated_at       timestamptz not null default now(),
  published_at     timestamptz,
  check (not is_default or (state = 'PUBLISHED' and role = 'BASE'))
);
create unique index map_library_default on map_library(is_default) where is_default;
create index map_library_family on map_library(family_id);

-- V80 (owner, 29 Dec 2026; ADR-147): «قراءة الملفات». A person adds any file; its words, tables and pictures are read, the
-- places in it are proposed as rows, and the person corrects them by hand or in conversation and saves what they accept
-- through the same «تهيئة المواقع» save as a site entered by hand. The original stays as the reference of what was saved.
create table file_reading (
  id          uuid primary key,
  title       text not null,
  created_by  uuid not null references person(id),
  created_at  timestamptz not null,
  updated_at  timestamptz not null,
  -- OPEN: files are being added; READING: the server is at work; READY: the rows are for the person
  state       text not null check (state in ('OPEN', 'READING', 'READY')),
  progress    text,
  -- what the reading could not do, in words; the rows found without it are kept
  problem     text,
  -- which server and model read it (host only)
  server      text,
  model       text,
  read_rows   jsonb not null default '[]',
  next_row    int not null default 1,
  version     int not null default 1
);
create index file_reading_person on file_reading(created_by, updated_at desc);

create table file_reading_file (
  id           uuid primary key,
  reading_id   uuid not null references file_reading(id) on delete cascade,
  file_name    text not null,
  file_kind    text not null,
  size_bytes   bigint not null,
  sha256       text not null,
  storage_key  text not null,
  -- [{label, text, pictures: [storage keys]}]
  pages        jsonb not null,
  notes        jsonb not null default '[]',
  added_at     timestamptz not null,
  read_at      timestamptz
);
create index file_reading_file_reading on file_reading_file(reading_id);
create index file_reading_file_sha on file_reading_file(sha256);

create table file_reading_message (
  id          bigint generated always as identity primary key,
  reading_id  uuid not null references file_reading(id) on delete cascade,
  who         text not null check (who in ('PERSON', 'ASSISTANT')),
  body        text not null,
  -- what the program really changed, in words; and the rows before, for «تراجع»
  changes     jsonb not null default '[]',
  rows_before jsonb,
  undone_at   timestamptz,
  at          timestamptz not null
);
create index file_reading_message_reading on file_reading_message(reading_id, id);

create table site_source_file (
  site_id   uuid not null references site(id) on delete cascade,
  file_id   uuid not null references file_reading_file(id) on delete cascade,
  saved_by  uuid not null references person(id),
  saved_at  timestamptz not null,
  primary key (site_id, file_id)
);

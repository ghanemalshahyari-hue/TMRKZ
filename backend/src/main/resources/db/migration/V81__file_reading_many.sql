-- V81 (owner, 29 Dec 2026; ADR-147): all the camps at once. Many files in one reading, each with its own state and its own
-- failure; the reading goes on by itself after a restart; and a place given as a point may take a circle of a chosen size.
alter table file_reading
  add column started_at   timestamptz,
  -- metres of the circle drawn round a place that is one point; null: the point alone
  add column point_radius double precision check (point_radius between 10 and 25000);

alter table file_reading_file
  -- [{label, words, pictures}]: what the page lists, without the words themselves
  add column contents      jsonb not null default '[]',
  -- the pieces the reading takes, and how many are behind it: the progress bar
  add column steps         int not null default 1,
  add column done          int not null default 0,
  add column found         int not null default 0,
  add column reading_since timestamptz,
  add column tries         int not null default 0,
  -- why this file could not be read (in full); the others go on
  add column error         text;
update file_reading_file set done = steps where read_at is not null;

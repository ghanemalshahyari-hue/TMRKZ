-- V94 (owner, 31 Dec 2026; ADR-173): the number of a request as in the movement programme — TMRKZ-<year>-<unit number>-<serial of
-- that unit in that year> — and its parts kept apart, so that any part finds it among a hundred thousand. Numbers given before
-- this stay as they are (ت-2026/0014) and are found by their year and serial.

-- The number a unit with no number of its own is known by in its requests.
create table unit_request_number (
  organization_id uuid primary key references organization(id) on delete cascade,
  number          bigint not null unique
);

-- Arabic as people type it: one form of alef, ya and ta marbuta, no diacritics or tatweel, Latin digits, single spaces.
create function fold_ar(t text) returns text language sql immutable parallel safe as $$
  select lower(btrim(regexp_replace(translate(coalesce(t, ''),
    'أإآٱىة٠١٢٣٤٥٦٧٨٩' || chr(1600) || chr(1611) || chr(1612) || chr(1613) || chr(1614) || chr(1615) || chr(1616) || chr(1617) || chr(1618) || chr(1648),
    'اااايه0123456789'), '\s+', ' ', 'g')))
$$;

create function request_no_year(n text) returns int language sql immutable parallel safe as $$
  select substring(n from '[-](20[0-9]{2})[-/]')::int
$$;
create function request_no_unit(n text) returns text language sql immutable parallel safe as $$
  select ltrim(substring(n from '^TMRKZ-[0-9]{4}-([0-9]+)-[0-9]+$'), '0')
$$;
create function request_no_seq(n text) returns bigint language sql immutable parallel safe as $$
  select substring(n from '[-/]([0-9]{1,15})$')::bigint
$$;
-- the number without its dashes, for one typed without them
create function request_no_key(n text) returns text language sql immutable parallel safe as $$
  select upper(regexp_replace(coalesce(n, ''), '[-/_ ]', '', 'g'))
$$;
create function request_scope(c jsonb) returns uuid[] language sql immutable parallel safe as $$
  select coalesce(array(select x::uuid from jsonb_array_elements_text(case when jsonb_typeof(c->'scope') = 'array' then c->'scope' else '[]'::jsonb end) x), '{}')
$$;

alter table restationing_request
  add column number_year int    generated always as (request_no_year(number)) stored,
  add column number_unit text   generated always as (request_no_unit(number)) stored,
  add column number_seq  bigint generated always as (request_no_seq(number)) stored,
  add column number_key  text   generated always as (request_no_key(number)) stored,
  -- the units that move, and the name of the camp asked for, without reading the drawings
  add column scope_units uuid[] generated always as (request_scope(content)) stored,
  add column site_words  text   generated always as (fold_ar(content->'siteInfo'->>'name')) stored,
  add column to_site     uuid   generated always as ((content->>'existingSite')::uuid) stored;
create index restationing_request_no_idx on restationing_request(number_unit, number_seq, number_year);
create index restationing_request_seq_idx on restationing_request(number_seq);
create index restationing_request_created_idx on restationing_request(created_at desc, id);
create index restationing_request_requester_idx on restationing_request(requester_id);

alter table request
  add column number_year int    generated always as (request_no_year(number)) stored,
  add column number_seq  bigint generated always as (request_no_seq(number)) stored,
  add column number_key  text   generated always as (request_no_key(number)) stored;

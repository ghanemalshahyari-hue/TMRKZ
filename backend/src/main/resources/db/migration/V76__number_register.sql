-- V76 (owner, 28 Dec 2026; ADR-141): the official number of a request is given when it is sent, one series per kind and local
-- year, without gaps: ت-2026/0001 (stationing), ص- (permissions), م- (facilities), ب- (support reports). A draft carries a
-- serial of its own («مسودة 12») until then. Numbers given before this stay as they are.
create table number_register (
  series text not null,
  year   int  not null,
  last   int  not null check (last > 0),
  primary key (series, year)
);

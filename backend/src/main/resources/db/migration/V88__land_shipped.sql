-- The «المباني والطرق» files that came with the program (ADR-157): each is loaded once by itself; deleting the data in «إدارة الخرائط» keeps it deleted.
create table land_shipped (
  name      text primary key,
  taken_at  timestamptz not null default now()
);

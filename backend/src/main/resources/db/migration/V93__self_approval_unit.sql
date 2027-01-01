-- V93 (owner, 31 Dec 2026; ADR-171): «اعتماد مقدّم الطلب لطلبه», as in the movement programme. In a request of a unit named here,
-- the requester who holds that approver's own right approves these stages of it himself; never the final approval. No row: nobody
-- approves his own request.
create table self_approval_unit (
  organization_id     uuid primary key references organization(id) on delete cascade,
  include_descendants boolean not null default true,
  chain               boolean not null default true,
  unit_operations     boolean not null default true,
  set_by              uuid references person(id) on delete set null,
  set_at              timestamptz not null default now(),
  check (chain or unit_operations)
);

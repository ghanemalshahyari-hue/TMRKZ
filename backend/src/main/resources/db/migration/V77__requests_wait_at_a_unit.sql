-- V77 (owner, 28 Dec 2026; ADR-143): a request waits at a unit, never on a person. Whoever holds the approval at that unit when
-- they look decides it, so an approver added later receives what was already waiting. A step nobody can decide may be directed
-- to another unit by the system administrator; where it was, who directed it, when and why stay with the step.

-- 1. a stage of a stationing request directed to another unit --------------------------------------------------------
alter table restationing_stage add column directed_to uuid references organization(id) on delete set null;
alter table restationing_stage add column directed_by uuid references person(id) on delete set null;
alter table restationing_stage add column directed_at timestamptz;
alter table restationing_stage add column directed_reason text;

-- 2. a step of a facility or permission request: target_org_id is where it waits; directed_from where it was --------------
alter table task_assignment add column directed_from uuid references organization(id) on delete set null;
alter table task_assignment add column directed_by uuid references person(id) on delete set null;
alter table task_assignment add column directed_at timestamptz;
alter table task_assignment add column directed_reason text;
alter table execution_task add column directed_from uuid references organization(id) on delete set null;
alter table execution_task add column directed_by uuid references person(id) on delete set null;
alter table execution_task add column directed_at timestamptz;
alter table execution_task add column directed_reason text;
create index task_assignment_directed_idx on task_assignment(request_id) where directed_at is not null;
create index execution_task_directed_idx on execution_task(request_id) where directed_at is not null;

-- 3. open steps held by one person, or waiting for one to be chosen among several, return to the unit ------------------------
update task_assignment t set awaiting_assignment = false
 where t.status = 'OPEN' and t.awaiting_assignment and exists (select 1 from task_reassignment r
       where r.task_id = t.id and r.resolved_at is null and r.outcome = 'ROUTED_TO_ACCESS_MANAGER' and cardinality(r.holders) > 0);
update execution_task t set awaiting_assignment = false
 where t.status = 'OPEN' and t.awaiting_assignment and exists (select 1 from task_reassignment r
       where r.task_id = t.id and r.resolved_at is null and r.outcome = 'ROUTED_TO_ACCESS_MANAGER' and cardinality(r.holders) > 0);
update task_reassignment set resolved_at = now(), resolution_reason = 'بقيت المهمة لدى الجهة ولم تُسند إلى شخص'
 where resolved_at is null and outcome = 'ROUTED_TO_ACCESS_MANAGER' and cardinality(holders) > 0;
update task_assignment set assigned_person_id = null where status = 'OPEN' and assigned_person_id is not null;
update execution_task set assigned_person_id = null where status = 'OPEN' and assigned_person_id is not null;

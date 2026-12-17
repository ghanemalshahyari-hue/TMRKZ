-- V72 (ADR-136): deleting a unit or a person asks every table that can name it. The affiliations were indexed only while open
-- (valid_to is null), so each deleted unit read all of them: with a trial HR source, 1,143 units times 176,583 rows.
create index if not exists affiliation_org_all_idx on affiliation (organization_id);
create index if not exists affiliation_person_all_idx on affiliation (person_id);

-- V84 (ADR-152): the main unit's name as the directory states it, beside its number; unit_name is the person's own unit.
alter table person_directory_profile add column main_unit_name text;

-- V75 (owner, 17 Dec 2026): a permission request moved on by the final approver without waiting for its unit's reviewer
-- («تجاوز المراجعة المحلية», as in the movement programme) is recorded on its route with who and why.
alter table request_route_skip drop constraint request_route_skip_reason_code_check;
alter table request_route_skip add constraint request_route_skip_reason_code_check
  check (reason_code in ('NO_HIERARCHY_APPROVER', 'NO_ACCESS_MANAGER', 'REVIEW_BYPASSED'));

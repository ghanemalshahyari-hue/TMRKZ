// Mirrors docs/api/API_V1.md. Keep in sync with the backend contract.

export type Permission =
  | 'CLOSE'
  | 'VIEW'
  | 'VIEW_SUMMARY'
  | 'CREATE'
  | 'EDIT'
  | 'REVIEW'
  | 'APPROVE'
  | 'EXPORT'
  | 'EXECUTE'
  | 'MANAGE_FACILITIES'
  | 'MANAGE_ACCESS'
  | 'CONFIGURE'
  | 'AUDIT'
  | 'VIEW_SOURCE_IDENTIFIERS'
  | 'CORRECT_STATIONING'
  | 'MANAGE_SITE_LINKS'
  | 'CREATE_RESTATIONING'
  | 'REQUEST_SITE_REGISTRATION'
  | 'DECIDE_UNIT_OPERATIONS'
  | 'FINAL_APPROVE_STATIONING'
  | 'APPROVE_HIERARCHY'
  | 'VIEW_OPERATIONAL_POSTURE';
export type Scope = 'ALL' | 'ORGANIZATION' | 'SITE' | 'ORGANIZATION_AND_SITE';
import type { PersonFacts } from '../lib/people';

export type Ref = { id: string; name: string; code?: string };
export type Period = { start: string; end: string | null };
export type Page<T> = { items: T[]; page: number; size: number; total: number };

export type RequestStatus = 'DRAFT' | 'SUBMITTED' | 'RETURNED' | 'REJECTED' | 'APPROVED' | 'CLOSED';
export type RequestKind = 'ACCESS' | 'NEW_RESERVATION' | 'EXTENSION' | 'MODIFICATION' | 'CANCELLATION' | 'EVACUATION' | 'RELOCATION';
export type ViewLevel = 'FULL' | 'SUMMARY' | 'CONTEXT';
/** Site availability for a period: BUSY only when every requested resource is blocked; PARTIAL when some are. */
export type Availability = 'FREE' | 'PARTIAL' | 'BUSY' | 'NO_RESOURCES';
/** Calendar grid cell (day): availability, or PENDING when a request is under review and nothing blocks. */
export type GridCell = Availability | 'PENDING';
export type ResourceStateName = 'FREE' | 'BLOCKED' | 'SHARED_IN_USE';
export type Administrative = 'APPROVED' | 'PENDING' | 'NONE';

export type RuleOp = 'eq' | 'neq' | 'gt' | 'gte' | 'lt' | 'lte' | 'in' | 'empty' | 'notEmpty';
export type RuleValue = string | number | boolean | (string | number)[];
export type FactName = 'resourceCount' | 'durationDays' | 'durationHours' | 'participantCount' | 'requestType' | 'requesterLevel' | 'requesterIsMain' | 'requesterHasParent';
export type Rule =
  | { all: Rule[] }
  | { any: Rule[] }
  | { not: Rule }
  | { field: string; op: RuleOp; value?: RuleValue }
  | { fact: FactName; op: RuleOp; value?: RuleValue };

// ---------- identity ----------
export type Grant = {
  roleCode: string;
  roleName: string;
  permissions: Permission[];
  scope: Scope | 'CUSTOM';
  all?: boolean;
  summaryOnly: boolean;
  organization: Ref | null;
  site: Ref | null;
  validTo: string | null;
  viaDelegation: { id: string; delegatorName: string; validTo: string } | null;
};

export type Me = {
  /** ADR-094: PENDING — admitted from the directory before HR confirmed them; MATCHED — an HR person; NONE — local or platform */
  hrMatch?: 'PENDING' | 'MATCHED' | 'NONE';
  /** when HR last answered for this person, and whether that is older than the refresh period */
  hrFetchedAt?: string | null;
  hrStale?: boolean;
  id: string;
  username: string;
  displayName: string;
  employeeNo: string;
  /** number, rank, position and units from the source in force (ADR-152) */
  who?: PersonFacts;
  initials: string;
  primaryRole: { code: string; name: string } | null;
  primaryOrg: Ref | null;
  permissions: Permission[];
  summaryOnly: boolean;
  grants: Grant[];
  signInMethod: 'PROVIDER' | 'DIRECTORY';
  /** «لوحة الدعم» (ADR-053): the person's support seat, if any. */
  supportSeat?: 'AGENT' | 'SUPERVISOR' | null;
  /** «صلاحيات تهيئة المواقع» (ADR-089): the settings' rule lets this person set up sites. */
  siteSetup?: boolean;
  /** «البدء من جديد» (ADR-126): the system administrator may delete units and requests for good. */
  startFresh?: boolean;
  serverTime: string;
  timezone: string;
};

/** A unit in the «حذف الوحدات» picker (ADR-126): whether it may go, and why not. */
export type StartFreshUnit = {
  id: string;
  code: string;
  name: string;
  parentId: string | null;
  source: 'LOCAL' | 'HR';
  status: 'ACTIVE' | 'RETIRED';
  deletable: boolean;
  refusal: string | null;
  /** the unit and everything under it may go */
  branchDeletable: boolean;
  /** … or would, once the HR source is switched off with them (ADR-136) */
  branchDeletableWithHr: boolean;
};
export type StartFreshHrSource = { name: string | null; enabled: boolean };

/** What a request deletion removes and keeps (ADR-126). */
export type StartFreshRequests = {
  restationing: number;
  other: number;
  access: number;
  siteDeletion?: number;
  stationingKept: number;
  deploymentAreasKept: number;
  deploymentAreasDeleted: number;
  bookingsKept: number;
};

/** The outcome (or exact preview) of deleting units (ADR-126). */
export type StartFreshUnitsResult = {
  preview?: boolean;
  units: number;
  unitNames: string[];
  keptUnits?: number;
  keptSample?: { code: string; name: string; reason: string }[];
  people: { deleted: number; keptAsNames: number; keptSample: string[]; moved: number };
  requests: StartFreshRequests;
  stationing: number;
  deploymentAreas: number;
  siteLinks: number;
  sitesWithoutUnit: string[];
  grants: number;
  /** present when HR units went: the source was switched off with them */
  hr?: { name: string | null; stopped: boolean; units: number; all: boolean };
  confirm?: string;
};

export type StartFreshRequestsResult = StartFreshRequests & { preview?: boolean; confirm?: string; number?: string };

export type AuthStatus = { provider: 'OIDC'; configured: boolean; reachable: boolean; manual: boolean; /** the words on the automatic button, when the settings name them */ label?: string | null };

// ---------- organizations ----------
export type OrgNode = {
  id: string;
  code: string;
  name: string;
  parentId: string | null;
  status: string;
  children: OrgNode[];
  siteCount: number;
  memberCount: number;
};
export type Member = {
  membershipId: string;
  person: { id: string; displayName: string; employeeNo: string };
  role: { code: string; name: string; delegable?: string };
  positionTitle: string | null;
  site: Ref | null;
  validFrom: string;
  validTo: string | null;
  active: boolean;
};
export type SiteSummary = { id: string; code: string; name: string; kind: string; capacity: number | null };
export type OrgDetail = { org: Omit<OrgNode, 'children'> & { children?: OrgNode[] }; members: Member[]; sites: SiteSummary[] };
/** A directory entry. For someone outside a scoped access manager's authority only the name and organisation come back. */
export type Person = { id: string; displayName: string; employeeNo?: string; username?: string; status?: string; organization?: string };
export type Delegation = {
  id: string;
  delegator: Ref;
  delegate: Ref;
  role: { code: string; name: string };
  organization: Ref;
  validFrom: string;
  validTo: string;
  reason: string;
  revokedAt: string | null;
  active: boolean;
};
export type RoleDef = { code: string; name: string; permissions: Permission[]; scope: Scope; summaryOnly: boolean; system: boolean; grantableRoles: string[]; policyVersion: number | null };

// ---------- facilities & map ----------
export type Resource = {
  id: string;
  code: string;
  name: string;
  kind: string;
  policy: 'EXCLUSIVE' | 'SHARED';
  parentResourceId: string | null;
  handoverMinutes: number;
  capacity: number | null;
  siteId: string;
  label: string;
  childBlocking: boolean;
  sharedLimit: number | null;
};
export type Site = {
  id: string;
  code: string;
  name: string;
  kind: string;
  parentId: string | null;
  status: 'ACTIVE' | 'RETIRED';
  capacity: number | null;
  location: { lat: number; lng: number } | null;
  responsibleOrg?: Ref;
  resources: Resource[];
  view: ViewLevel;
};
export type OccupancyItem = { reservationId: string; resourceName: string; org?: Ref; period: Period; status: string };
export type GeometryType = 'Point' | 'Polygon' | 'MultiPolygon';
export type GeoJsonGeometry = { type: GeometryType; coordinates: unknown };
export type SiteDetail = Site & {
  geometry: { version: number; type: GeometryType; crs: string; source: string; validFrom: string; geojson: GeoJsonGeometry } | null;
  boundaryStatus: 'REGISTERED' | 'NOT_REGISTERED';
  geometryVersion: number | null;
  occupancy: OccupancyItem[];
  path: Ref[];
  canManage: boolean;
  /** The site's map symbol (V32, ADR-048), display only. */
  symbol?: { sidc: string; standard: '2525C' | 'APP6D' } | null;
};
export type PackageKind = 'ROADS' | 'AERIAL' | 'FACILITY_PLAN' | 'SOURCE_DATA';
export type PackageStatus = 'PENDING_REVIEW' | 'ACTIVE' | 'DISABLED' | 'REJECTED' | 'RETIRED';
export type MapPackage = {
  id: string;
  code: string;
  name: string;
  source: string;
  license: string;
  attributionHtml: string;
  coverage: { minLat: number; minLng: number; maxLat: number; maxLng: number };
  crs: string;
  version: string;
  dataDate: string;
  format: 'SVG_OVERLAY' | 'RASTER_IMAGE' | 'GEOJSON';
  role: 'overlay' | 'source';
  kind: PackageKind;
  minZoom?: number;
  maxZoom?: number;
  status: PackageStatus;
  storage: 'BUILTIN' | 'MANAGED';
  sha256?: string;
  statusReason?: string;
  contentUrl: string;
};
export type ResourceState = {
  id: string;
  code: string;
  name: string;
  label: string;
  kind: string;
  policy: 'EXCLUSIVE' | 'SHARED';
  parentResourceId?: string;
  state: ResourceStateName;
  reason?: string;
  pending?: boolean;
  handoverMinutes?: number;
};
export type MapFeature = {
  siteId: string;
  code: string;
  name: string;
  kind: string;
  parentId: string | null;
  view: ViewLevel;
  lat: number | null;
  lng: number | null;
  boundary: { version: number; type: GeometryType; geojson: GeoJsonGeometry; simplified: boolean } | null;
  boundaryStatus: 'REGISTERED' | 'NOT_REGISTERED';
  availability: Availability;
  administrative: Administrative;
  pendingCount?: number;
  responsibleOrg?: Ref;
  occupants?: Ref[];
  relations?: ('RESPONSIBLE' | 'OCCUPANT')[];
  resources: ResourceState[];
  requestsVisible: boolean;
  /** The site's map symbol (V32, ADR-048), display only. */
  symbol?: string | null;
};
export type CoverageStatus = 'FULL' | 'PARTIAL' | 'NONE' | 'NO_PACKAGE' | 'ZOOM_OUT_OF_RANGE' | 'UNKNOWN';
export type Coverage = { status: CoverageStatus; message: string | null; fraction?: number; packageId?: string; packageName?: string };
export type MapFeatures = {
  asOf: string;
  period: { start: string; end: string | null };
  dataVersion: string;
  coverage: Coverage;
  features: MapFeature[];
};
export type MapContext = {
  extent?: [number, number, number, number];
  siteCount: number;
  backgrounds: MapPackage[];
  aerialInstalled: boolean;
  canManagePackages: boolean;
  canEditBoundaries: boolean;
  canManageSites: boolean;
  canExport: boolean;
  timezone: string;
};
/** `main`: a main unit, as HR says (MAIN_UNIT_ID = ID), at whatever level it stands. */
export type OrgBranch = { id: string; code: string; name: string; parentId: string | null; childCount: number; siteCount: number; path?: Ref[]; main?: boolean };
/** «الوحدة الرئيسية» on «الوحدات» (ADR-132): what HR says of one unit, from the last synchronisation. */
/** One permission of a person in «تعديل الصلاحيات» (ADR-136); `lock`: why it may not be changed here. */
export type PersonRole = {
  id: string; roleCode: string; roleName: string; organization: Ref; scopeText: string; wholeSystem: boolean; positionTitle: string | null;
  validFrom: string; validTo: string | null; active: boolean; lock: string | null;
};
export type PersonRoles = {
  personId: string; displayName: string; employeeNo: string | null; userId: string | null; self: boolean; platform: boolean; grants: PersonRole[];
};
export type GrantChange = {
  remove?: boolean; roleCode?: string; organizationId?: string | null; includeDescendants?: boolean; positionTitle?: string | null; validTo?: string | null; reason: string;
};

/** «الوحدات الرئيسية» (ADR-136): what TMRKZ's own database holds, with or without HR. */
export type MainUnitFound = {
  id: string; name: string; code: string; number: string | null; active: boolean; main: boolean; declared: boolean; under: Ref | null; path: string; canDeclare: boolean; directory?: boolean;
};
export type MainUnitSearch = { units: number; mains: number; hr: boolean; syncedAt: string | null; found: MainUnitFound[] };

/** «إلحاق الوحدات» (ADR-146): a unit recorded as being with another one; nothing of its place in the hierarchy changes. */
export type UnitAttachment = {
  id: string;
  unit: { id: string; name: string };
  host: { id: string; name: string };
  includeDescendants: boolean;
  subUnits: number;
  since: string;
  /** The last day it is in force, `YYYY-MM-DD`; null: until it is ended. */
  endsOn: string | null;
  daysLeft: number | null;
  note: string | null;
  by: string | null;
  endedAt: string | null;
  endReason: string | null;
  endedBy: string | null;
  canChange: boolean;
};
export type UnitAttachmentsView = { canAttach: boolean; out: UnitAttachment[]; in: UnitAttachment[]; below: UnitAttachment[]; ended: UnitAttachment[] };
export type AttachmentTerms = { includeDescendants: boolean; endsOn: string | null; note: string | null };
/** `own`: in the attached unit's own chain, so not a host. */
export type AttachmentHost = { id: string; name: string; path: string | null; childCount: number; own: boolean };

export type MainUnitCardView = {
  /** declared in TMRKZ, not by HR; and whether it may be declared here (HR says nothing of it) */
  declared: boolean;
  canDeclare: boolean;
  id: string;
  name: string;
  kind: 'MAIN' | 'SUB' | 'WARN';
  title: string;
  text: string;
  /** The main unit it belongs to; null on a main unit and where none is known. */
  main: Ref | null;
  number: string | null;
  mainNumber: string | null;
  level: number | null;
  below: number;
  hrState: string;
  syncedAt: string | null;
  levels: { level: number | null; units: number }[];
  units: { id: string; name: string; level: number | null; depth: number; number: string | null; mainNumber: string | null }[];
};
export type SiteNode = {
  id: string;
  code: string;
  name: string;
  kind?: string;
  parentId: string | null;
  view: ViewLevel;
  childCount: number;
  hasMarker: boolean;
  hasBoundary: boolean;
  resourceCount: number;
  path?: Ref[];
};
/** Administrative use requests a person may start from one site (decided by the server from published types and rights). */
export type SiteRequestActionCode = 'TEMPORARY' | 'OPEN_ENDED' | 'RELOCATE';
export type SiteRequestActionType = { code: string; name: string; multiSites: boolean; ready: boolean; reason: string | null };
export type SiteRequestAction = {
  action: SiteRequestActionCode;
  label: string;
  available: boolean;
  reason: string | null;
  types: SiteRequestActionType[];
};
export type SiteRequestActions = { siteId: string; siteName: string; view: ViewLevel; resourceCount: number; canCreate: boolean; actions: SiteRequestAction[] };
export type GeometryCheck = {
  valid: boolean;
  type?: string;
  vertices: number;
  areaM2?: number;
  problems: string[];
  normalized?: GeoJsonGeometry;
  bbox?: number[];
  crs?: string;
  transform?: string;
};
export type BoundaryVersion = {
  siteId: string;
  version: number;
  type: GeometryType;
  crs: string;
  source: string;
  format: string;
  originalCrs?: string;
  transform?: string;
  reason?: string;
  createdBy?: Ref;
  createdAt: string;
  importJobId?: string;
  geojson?: GeoJsonGeometry;
  areaM2?: number;
};
export type ImportFeature = {
  index: number;
  siteCode?: string;
  label?: string;
  siteId?: string;
  siteName?: string;
  type?: string;
  vertices: number;
  areaM2?: number;
  currentVersion?: number;
  problems: string[];
  geojson?: GeoJsonGeometry;
};
export type ImportJob = {
  id: string;
  fileName: string;
  format: 'GEOJSON' | 'KML';
  declaredCrs?: string;
  fileCrs?: string;
  effectiveCrs?: string;
  axisOrder: string;
  status: 'PREVIEWED' | 'REJECTED' | 'PUBLISHED' | 'CANCELLED';
  publishable: boolean;
  fileProblems: string[];
  features: ImportFeature[];
  createdAt: string;
  decidedAt?: string;
  reason?: string;
};
export type PinnedBoundary = {
  siteId: string;
  siteCode: string;
  siteName: string;
  version: number | null;
  type: GeometryType | 'NONE';
  geojson: GeoJsonGeometry | null;
  currentVersion: number | null;
};
export type RequestBoundaries = { requestId: string; revision: number; pinned: boolean; recorded: boolean; boundaries: PinnedBoundary[] };
export type AvailabilityGrid = { days: string[]; rows: { siteId: string; cells: GridCell[] }[] };
export type AvailabilityCheck = {
  available: boolean;
  conflicts: { resourceId: string; resourceName: string }[];
  pendingRequests: number | null;
  note: string;
};

// ---------- forms & workflows ----------
export type FieldKind = 'text' | 'textarea' | 'number' | 'date' | 'select' | 'files';
export type ChangePolicy = 'DESCRIPTIVE' | 'RESTART_STAGES' | 'FULL_REAPPROVAL';
export type FormField = {
  id: string;
  label: string;
  kind: FieldKind;
  required: boolean;
  visible: boolean;
  options?: string[];
  min?: number;
  max?: number;
  minLength?: number;
  maxLength?: number;
  visibleWhen?: Rule | null;
  requiredWhen?: Rule | null;
  autofill?: 'CURRENT_USER_NAME' | 'OWNER_ORG_NAME' | null;
  changePolicy: ChangePolicy;
  affectsStages?: string[];
};
export type FormSchema = { fields: FormField[] };

export type OrgFrom = 'BY_SCOPE' | 'REQUEST_ORG' | 'RESOURCE_ORG' | 'ANY' | 'UP' | 'AT_LEVEL' | 'FIXED' | 'RESPONSIBLE' | 'PROVIDER';
/** A role at a place, found per request (ADR-041). {@code orgName} only keeps the name on screen. */
export type WfPlace = { role: string; orgFrom: OrgFrom; levelsUp?: number; level?: number; orgId?: string; orgName?: string; responsibility?: string };
export type FlowNodeType = 'start' | 'approval' | 'decision' | 'notify' | 'parallel' | 'join' | 'end_approved' | 'end_rejected';
export type FlowRecipient = ({ kind: 'REQUESTER' } | ({ kind: 'PLACE' } & WfPlace));
/**
 * One approval that climbs the hierarchy, one unit at a time. It stops at the branch's main unit, the top, the first of the
 * levels chosen (the levels are those the HR source has), after a number of approvals, or at one unit.
 */
export type FlowChain = {
  from: 'PARENT' | 'SELF';
  stop: 'MAIN_UNIT' | 'TOP' | 'LEVELS' | 'COUNT' | 'ORG';
  levels?: number[];
  count?: number;
  orgId?: string;
  orgName?: string;
  onlyLevels?: number[];
  skipEmpty: boolean;
};
export type FlowNode = {
  id: string;
  type: FlowNodeType;
  name: string;
  x: number;
  y: number;
  mode?: 'ALL' | 'ANY';
  slaDays?: number;
  assignees?: WfPlace[];
  chain?: FlowChain | null;
  final?: boolean;
  requiresSignature?: boolean;
  condition?: Rule | null;
  recipients?: FlowRecipient[];
  message?: string;
};
export type FlowWhen = 'approved' | 'rejected' | 'yes' | 'no';
export type FlowEdge = { from: string; to: string; when?: FlowWhen };
export type FlowGraph = { nodes: FlowNode[]; edges: FlowEdge[] };
export type ResponsibilityRule = { scopeOrgId: string; scopeOrgName: string; responsibleOrgId: string; responsibleOrgName: string };
export type Responsibility = { code: string; name: string; rules: ResponsibilityRule[] };
export type WfStage = {
  key: string;
  name: string;
  mode: 'ALL' | 'ANY';
  slaDays: number;
  assignees: { role: string; orgFrom: OrgFrom }[];
  condition?: Rule | null;
  final?: boolean;
  requiresSignature?: boolean;
};
export type WfExec = { key: string; name: string; role: string; orgFrom: OrgFrom; dueDays: number; evidenceRequired: boolean };
export type WorkflowDefinition = { name: string; stages: WfStage[]; execution: WfExec[]; graph?: FlowGraph | null };

export type VersionStatus = 'DRAFT' | 'PUBLISHED' | 'RETIRED';
export type VersionInfo = {
  id: string;
  version: number;
  status: VersionStatus;
  createdAt: string;
  publishedAt: string | null;
  publishedBy: string | null;
};
export type StudioItem = { id: string; requestType: Ref & { code: string; kind?: string }; published: VersionInfo | null; draft: VersionInfo | null };
export type FormVersion = VersionInfo & { formId: string; schema: FormSchema };
export type WorkflowVersion = VersionInfo & { workflowId: string; definition: WorkflowDefinition; activeRequests: number };
export type ValidationResult = { valid: boolean; errors: { path: string; message: string }[] };
export type SimulationResult = {
  valid: boolean;
  errors: { path: string; message: string }[];
  path: { key: string; name: string; runs: boolean }[];
  impact: { inFlightOnOlderVersions: number; message: string };
  route: { node: string; type: FlowNodeType; name: string; taken: FlowWhen | null; chain?: boolean; places: { role: string; orgs: string[]; anyOrg: boolean; unresolved: boolean; holders: number; skipped?: boolean }[] }[];
  outcome: 'APPROVED' | 'NO_FINAL_APPROVER' | 'REJECTED' | null;
  coverage: { node: string; name: string; role: string; total: number; unresolved: number; sample: string[] }[];
};

// ---------- requests ----------
export type RequestType = {
  code: string;
  name: string;
  kind: RequestKind;
  multiSites: boolean;
  multiOrgs: boolean;
  requiresTargetReservation: boolean;
  openEndAllowed: boolean;
  formVersion: { id: string; version: number; schema: FormSchema };
  workflowVersion: { id: string; version: number; name: string; stages: { key: string; name: string }[] } | null;
};

export type RequestListItem = {
  id: string;
  number: string;
  type: { code: string; name: string; kind: RequestKind };
  status: RequestStatus;
  subject: string;
  ownerOrg?: Ref;
  resources: { id: string; name: string; siteId: string }[];
  period: Period;
  revision: number;
  view: ViewLevel;
  updatedAt: string;
  createdByMe: boolean;
};

export type TaskState = 'PENDING' | 'OPEN' | 'APPROVED' | 'RETURNED' | 'REJECTED' | 'CLOSED_BY_POLICY' | 'CANCELLED';
export type StageView = {
  key: string;
  name: string;
  mode: 'ALL' | 'ANY';
  slaDays: number;
  state: 'PENDING' | 'ACTIVE' | 'COMPLETE' | 'SKIPPED' | 'CARRIED';
  tasks: { id: string; roleName: string; orgName: string | null; state: TaskState; decidedBy: string | null; decidedAt: string | null }[];
  /** Hierarchy units this climbing step passed for having no hierarchy approver (ADR-062): a unit skipped, not the step. */
  skipped?: SkippedUnit[];
};
/** One hierarchy unit skipped in a climbing step, as recorded when the route was resolved (its name and level then). */
export type SkippedUnit = { organizationId?: string; organizationName?: string; level?: number; order: number; reasonCode: 'NO_HIERARCHY_APPROVER'; reason: string };
export type Attachment = {
  id: string;
  fieldId: string;
  fileName: string;
  contentType: string;
  size: number;
  sha256: string;
  version: number;
  scanStatus: 'PENDING' | 'CLEAN' | 'REJECTED';
  scanDetail: string | null;
  uploadedAt: string;
};
export type ExecutionTask = {
  id: string;
  key: string;
  name: string;
  roleName: string;
  orgName: string | null;
  dueAt: string;
  status: 'OPEN' | 'DONE';
  evidenceRequired: boolean;
  completedBy: string | null;
  completedAt: string | null;
  note: string | null;
  overdue: boolean;
  canComplete: boolean;
};
export type MyTask = { taskId: string; stageKey: string; stageName: string; roleName: string; final: boolean; requiresSignature: boolean };
export type SignatureMode = 'INTERNAL_ATTESTATION' | 'PKI';

export type RequestDetail = RequestListItem & {
  version: number;
  unit: 'DAYS' | 'HOURS';
  origin: 'MAP' | 'LIST';
  participantOrgs?: Ref[];
  infoOrgs?: Ref[];
  fyi?: { person: string; unit: string; reason: string; toldAt: string; firstReadAt: string | null }[];
  values?: Record<string, unknown>;
  attachments?: Attachment[];
  targetReservation: { id: string; resourceName: string; period: Period; status: string } | null;
  formVersion: { id: string; version: number; schema?: FormSchema };
  workflowVersion: { id: string; version: number; name: string } | null;
  createdBy?: Ref;
  createdAt: string;
  submittedAt: string | null;
  lastNote: string | null;
  stages: StageView[];
  history: { event: string; actor: string; at: string; note?: string | null }[];
  approvalDocument: {
    revision: number;
    sha256: string;
    signatureMode: SignatureMode;
    signatureLabel: string;
    signerName: string;
    signerRole: string;
    signedAt: string;
    boundaryVersions?: { siteCode: string; version: number | null; type: string }[];
    signatures?: SignatureEvidence[];
  } | null;
  reservations: { id: string; resourceName: string; period: Period; status: string }[];
  executionTasks: ExecutionTask[];
  actions: { canEditDraft: boolean; canSubmit: boolean; canClose: boolean; myTasks: MyTask[] };
};

export type DraftInput = {
  typeCode?: string;
  origin?: 'MAP' | 'LIST';
  ownerOrgId?: string;
  resourceIds?: string[];
  participantOrgIds?: string[];
  infoOrgIds?: string[];
  subject?: string;
  unit?: 'DAYS' | 'HOURS';
  period?: Period;
  values?: Record<string, unknown>;
  targetReservationId?: string | null;
};

export type TaskItem = {
  id: string;
  requestId: string;
  requestNumber: string;
  requestType: string;
  stageKey: string;
  stageName: string;
  roleName: string;
  orgName: string | null;
  createdAt: string;
  dueAt: string;
  overdue: boolean;
  final: boolean;
  requiresSignature: boolean;
};
export type ApprovalDocument = {
  revision: number;
  sha256: string;
  signatureMode: SignatureMode;
  signatureLabel: string;
  lines: { label: string; value: string }[];
};
/** REFER sends a request onward for study (non-final stages); APPROVE at the final stage approves it. */
export type DecisionKind = 'APPROVE' | 'REFER' | 'RETURN' | 'REJECT';
export type CommunicationChannel = 'IN_APP' | 'INTERNAL_MAIL' | 'OFFICIAL_LETTER' | 'HAND_DELIVERY' | 'OTHER';
/** A recorded communication of a decision (append-only). */
export type Communication = {
  id: string;
  revision: number;
  outcome: 'APPROVED' | 'REJECTED' | 'RETURNED' | 'CLOSED';
  recipientKind: 'ORGANIZATION' | 'PERSON' | 'OTHER';
  recipientOrg?: Ref;
  recipientPerson?: Ref;
  recipientText?: string;
  channel: CommunicationChannel;
  reference?: string;
  documentRevision?: number;
  documentSha256?: string;
  communicatedAt: string;
  recordedBy: string;
  recordedAt: string;
  note?: string;
};
/** The proposal of a relocation request: who moves, from which site, to which location drawn on the map. */
export type Relocation = {
  organization: Ref;
  includeDescendants: boolean;
  fromSite: Ref;
  proposedName: string;
  geometry: GeoJsonGeometry;
  areaM2?: number;
  centroid: [number, number];
  completedAt?: string;
  action?: PlacementAction;
  stationLevel?: StationLevel | null;
  temporary?: boolean;
  temporaryEnd?: string;
  targetSite?: Ref;
  includedOrgs?: Ref[];
  distanceM?: number;
  checkStatus?: PlacementCheck['status'];
  ruleName?: string;
};

// ---------- stationing proposal on the map (ADR-025) ----------
export type PlacementAction = 'RELOCATE' | 'WORK_AREA';
export type StationLevel = 'MAIN' | 'BRANCH';
export type PlacementRule = {
  id: string;
  name: string;
  action: PlacementAction;
  stationLevel?: StationLevel;
  organization?: Ref;
  includeDescendants: boolean;
  minM: number;
  maxM?: number;
  measure: 'CENTER' | 'EDGE';
  active: boolean;
  version: number;
  updatedAt?: string;
};
export type PlacementConflict = {
  siteId?: string;
  label: string;
  kind: 'OCCUPIED' | 'LIMIT' | 'SHARED' | 'FREE';
  blocking: boolean;
  until?: string;
  occupants?: Ref[];
  message: string;
};
export type PlacementCheck = {
  ok: boolean;
  status: 'OK' | 'OUT_OF_RANGE' | 'OCCUPIED';
  range: 'IN_RANGE' | 'TOO_CLOSE' | 'TOO_FAR' | 'NO_RULE';
  distanceM: number;
  measure: 'CENTER' | 'EDGE';
  rule?: PlacementRule;
  from: [number, number];
  point: [number, number];
  targetSite?: Ref;
  conflicts: PlacementConflict[];
  messages: string[];
  otherProposals?: number;
  note: string;
};
export type PlacementUnit = { id: string; code: string; name: string; parentId: string | null; depth: number; atSite: boolean; otherSites?: Ref[] };
export type RevisionComparison = {
  fromRevision: number;
  toRevision: number;
  reason: string | null;
  changes: { field: string; label: string; before: string | null; after: string | null }[];
};
export type ReasonCode = 'INCOMPLETE_DATA' | 'PERIOD_CONFLICT' | 'WRONG_FACILITY' | 'MISSING_ATTACHMENT' | 'OTHER';
export type DecisionInput = {
  decision: DecisionKind;
  note?: string;
  reasonCode?: ReasonCode;
  expectedRevision: number;
  signature?: { confirm: boolean };
  signingJobId?: string;
};

export type SignatureEvidence = {
  kind: 'PERSON' | 'SEAL';
  subject: string;
  issuer: string;
  serial: string;
  notBefore: string;
  notAfter: string;
  signingTime: string;
  indication: string;
  subIndication: string | null;
};
export type SigningJob = {
  id: string;
  status: 'PENDING' | 'SIGNED' | 'FAILED' | 'PUBLISHED' | 'UNPUBLISHED';
  revision: number;
  documentSha256: string;
  provider: string;
  signerName: string;
  failureCode: string | null;
  failureMessage: string | null;
  signedAt: string | null;
  signatures: SignatureEvidence[];
};
export type ApprovalVerification = {
  revision: number;
  sha256: string;
  signatureMode: SignatureMode;
  verifiable: boolean;
  message?: string;
  validatedAt?: string;
  passed?: boolean;
  signatures?: { role: string; subject: string; issuer: string; signingTime: string; indication: string; subIndication: string | null; passed: boolean; reason: string | null }[];
};

// ---------- reservations & execution ----------
export type ReservationItem = {
  id: string;
  resource: { id: string; name: string; siteId: string };
  org?: Ref;
  period: Period;
  status: 'ACTIVE' | 'CANCELLED' | 'RELEASED';
  requestId: string | null;
  requestNumber: string | null;
  source: 'APPROVAL' | 'SEED_IMPORT';
};
export type MyExecutionTask = ExecutionTask & { requestId: string; requestNumber: string };

// ---------- policies, integrations, system ----------
export type Settings = {
  multiSites: boolean;
  multiOrgs: boolean;
  signatureRequired: boolean;
  signatureMode: SignatureMode;
  defaultUnit: 'DAYS' | 'HOURS';
  attachmentMaxBytes: number;
  allowedAttachmentTypes: string[];
  timezone: string;
  /** Approved unit symbol standard and edition (APP6-D, APP6-E, 2525-D, 2525-E); null until decided. */
  unitSymbolStandard?: string | null;
};
/** Informational unit identity symbol of an organisation (local metadata, ADR-021). */
export type UnitSymbol = {
  sidc: string;
  standard: 'APP6' | '2525';
  edition: 'D' | 'E';
  description: string;
  source: 'CATALOG' | 'MANUAL';
  catalogCode?: string;
  version: number;
  updatedAt: string;
};
export type UnitSymbolLookup = { standard: string | null; symbols: Record<string, UnitSymbol | null> };
export type PolicyVersion = { id: string; version: number; settings: Settings; publishedAt: string | null; publishedBy: string | null };
export type PolicyDraft = { id: string; version: number; status: 'DRAFT'; errors: { path?: string; message: string }[] };
export type Integration = {
  code: string;
  name: string;
  status: 'NOT_CONNECTED' | 'FILE_IMPORT' | 'BUILT_IN';
  description: string;
  lastRun: { id: string; status: string; startedAt: string; stats: Record<string, unknown> } | null;
};
export type OrgImportPreview = {
  runId: string;
  valid: boolean;
  errors: { row: number; code: string; message: string }[];
  summary: { create: number; update: number; unchanged: number };
};
export type SystemInfo = {
  version: string;
  timezone: string;
  serverTime: string;
  database: string;
  outboxPending: number;
  mapPackages: number;
};

export type SystemManagement = {
  schemaVersion: number | null;
  organizations: number;
  people: number;
  requests: number;
  sites: number;
  backupCount: number;
  backupsPath?: string;
  tlsConfigured: boolean;
  tlsPath?: string;
  tlsSubject?: string;
  tlsIssuer?: string;
  tlsExpiry?: string;
  tlsNotBefore?: string;
  tlsSAN?: string[];
  tlsError?: string;
  embeddingAllowedOrigins: string[];
  version: string;
  serverTime: string;
  database: string;
  mapPackages: number;
};

// ---------- audit, reports, exports, notifications ----------
export type AuditEvent = {
  id: string;
  at: string;
  actor: { name: string; role: string; org: string } | null;
  action: string;
  actionLabel: string;
  entityType: string;
  entityId: string;
  entityLabel: string;
  detail: string;
  reason: string | null;
};
export type Kpis = {
  definitions: Record<string, string>;
  reviewTime: { count: number; avgHours: number; p50Hours: number; p95Hours: number; byStage: { stageName: string; count: number; avgHours: number }[] };
  returnReasons: { code: string; label: string; count: number }[];
  occupancy: { resourceId: string; resourceName: string; reservedHours: number; totalHours: number; ratio: number }[];
  overdueExecution: { count: number; items: { id: string; name: string; requestNumber: string; dueAt: string }[] };
  overdueReview: { count: number };
};
export type ExportJob = { id: string; status: string; rowCount: number; createdAt: string };
export type Notification = {
  id: string;
  kind: string;
  title: string;
  body: string;
  requestId: string | null;
  /** A page of its own, e.g. #support/<id> (V35). */
  link?: string | null;
  createdAt: string;
  readAt: string | null;
};

export type ApiErrorBody = { code: string; message: string; details?: Record<string, unknown>; traceId?: string };

// ---- HR source (read-only mirror of the HR views) -------------------------------------------------------------

export type HrRun = {
  id: string;
  trigger: 'SCHEDULED' | 'MANUAL';
  status: 'RUNNING' | 'SUCCEEDED' | 'REJECTED' | 'FAILED' | 'SKIPPED';
  startedAt: string;
  finishedAt: string | null;
  requestedBy: string | null;
  errorCode: string | null;
  errorMessage: string | null;
  overrideReason: string | null;
  counts: Record<string, unknown>;
  issues: number;
};
export type HrStatus = {
  keyConfigured: boolean;
  configured: boolean;
  enabled: boolean;
  sourceName: string | null;
  intervalSeconds: number;
  running: boolean;
  mappingVersion: number | null;
  lastSuccessAt: string | null;
  dataAgeMinutes: number | null;
  maxAgeHours: number;
  stale: boolean;
  published: { units: number; people: number; activeUnits: number; activePeople: number; publishedAt: string } | null;
  lastRun: HrRun | null;
  nextRunAt: string | null;
  /** ADR-094: the source's own schedule, people on demand, the directory toggle, and the counts the screen states */
  autoSync?: boolean;
  syncIntervalHours?: number;
  peopleSync?: boolean;
  directorySignInSuffices?: boolean;
  unitsImported?: number;
  peopleFetched?: number;
  peopleRefreshedLastDay?: number;
  pendingHrMatches?: number;
  syncDue?: boolean;
  /** «تحديث بيانات الشخص بعد» in hours; 0 = never automatically */
  personRefreshHours?: number;
  /** the source as last seen: its connection test, its units preview, against the local counts; the last attempt and change */
  sourceConnection?: { ok: boolean; at: string } | null;
  lastPreview?: HrUnitsPreview | null;
  lastPreviewAt?: string | null;
  localMainUnits?: number;
  lastAttemptAt?: string | null;
  lastChanges?: { added: number; changed: number; deactivated: number; at: string | null } | null;
};
/** «معاينة الوحدات» (ADR-094): what an import would bring, read without writing. */
export type HrUnitsPreview = {
  ok: boolean;
  at?: string;
  mappingVersion?: number;
  sourceVersion?: string;
  failure?: string;
  message?: string;
  units?: number;
  activeUnits?: number;
  mainUnits?: number;
  roots?: number;
  withoutLevel?: number;
  levels?: { level: number; units: number }[];
  people?: number;
  problems?: { missingKey: number; duplicateKey: number; parentMissing: number; mainUnitMissing: number };
  problemCount?: number;
  samples?: { code: string; externalId: string | null; message: string }[];
  elapsedMs: number;
};
/** ADR-094: whether the installation holds any data yet; an empty one shows nothing in the middle of its screens. */
export type SystemState = {
  units: number;
  sites: number;
  stationed: number;
  requests: number;
  people: number;
  unitsImported: boolean;
  empty: boolean;
};
export type HrSource = {
  keyConfigured: boolean;
  exists: boolean;
  id?: string;
  name?: string;
  enabled?: boolean;
  hostOrUrl?: string;
  port?: number;
  serverName?: string;
  nameType?: 'service_name' | 'sid';
  username?: string;
  passwordSet?: boolean;
  unitView?: string;
  personView?: string;
  connectTimeoutS?: number;
  callTimeoutMs?: number;
  dropPercent?: number;
  dropMinimum?: number;
  maxAgeHours?: number;
  autoSync?: boolean;
  syncIntervalHours?: number;
  peopleSync?: boolean;
  directorySignInSuffices?: boolean;
  lastConnectionOk?: boolean | null;
  lastConnectionAt?: string | null;
  settingsReadable?: boolean;
  settingsError?: string;
  personRefreshHours?: number;
};
export type HrSourceInput = {
  name: string;
  enabled: boolean;
  hostOrUrl: string;
  port: number;
  serverName: string;
  nameType: 'service_name' | 'sid';
  username: string;
  password?: string;
  unitView: string;
  personView: string;
  connectTimeoutS: number;
  callTimeoutMs: number;
  dropPercent: number;
  dropMinimum: number;
  maxAgeHours: number;
  autoSync?: boolean;
  syncIntervalHours?: number;
  peopleSync?: boolean;
  directorySignInSuffices?: boolean;
  /** hours before a person's HR record is refreshed on the next need; 0 = never automatically */
  personRefreshHours?: number;
};
export type HrEntity = 'UNIT' | 'PERSON';
export type HrCanonical = { entity: HrEntity; field: string; required: boolean; label: string };
export type HrField = { entity: HrEntity; field: string; column: string; transform: string; alternates?: string[]; enabled: boolean };
export type HrRule = { column: string; operator: 'EQUALS' | 'IN' | 'NOT_EQUALS'; values: string[] };
export type HrMappingVersion = {
  id: string;
  version: number;
  status: 'DRAFT' | 'PUBLISHED' | 'SUPERSEDED';
  fields: HrField[];
  activeRules: Partial<Record<HrEntity, HrRule>>;
  discoveredColumns: Partial<Record<HrEntity, string[]>> | null;
  discoveredAt: string | null;
  publishedAt: string | null;
  problems?: string[];
};
/** «إعدادات التكامل» (ADR-092): one section as the server returns it — what is saved (no secret), what .env holds, what is in force. */
export type IntegrationView = {
  keyConfigured: boolean;
  source: 'SAVED' | 'ENV' | 'NONE';
  saved: Record<string, unknown> | null;
  env: Record<string, unknown>;
  effective: Record<string, unknown>;
  updatedAt?: string | null;
  updatedBy?: string | null;
  secretError?: string;
  error?: string;
};
/** The live state of the integration sections (ADR-094): يعمل / غير متصل / غير مهيأ. */
export type IntegrationStatus = { directory: { state: 'UP' | 'DOWN' | 'NOT_CONFIGURED'; message: string; url?: string }; oidc: { state: 'UP' | 'DOWN' | 'NOT_CONFIGURED'; message: string; issuer?: string }; checkedAt: string };
export type DirectoryTestResult = { ok: boolean; step: string; message: string; dn?: string | null; displayName?: string | null; url: string; direct: boolean; elapsedMs: number };
export type DirectoryInspectAttr = { name: string; values: string[]; binary: boolean };
export type DirectoryInspectResult = { ok: boolean; step: string; message: string; dn?: string | null; displayName?: string | null; attributes: DirectoryInspectAttr[]; url: string; elapsedMs: number };
type PlacementMatch = { id: string; name: string; by: 'NUMBER' | 'NAME' | 'NEAR' };
/** Where the directory's unit values lead (ADR-164): `line` is the unit the person is placed in, then each one above it. */
export type DirectoryPlacement = { main: PlacementMatch | null; unit: PlacementMatch | null; placed: string | null; line: { id: string; name: string; main: boolean }[] };
export type DirectoryRefreshResult = { total: number; updated: number; withoutRank: number; withoutPosition: number; skippedCount: number; left: number;
  skipped: { name: string; login: string; reason: 'NOT_FOUND' | 'AMBIGUOUS' | 'OTHER_ENTRY' | 'UNREADABLE' }[] };
export type DirectoryConnectResult = { ok: boolean; message: string; personId?: string | null; displayName?: string | null; employeeNumber?: string | null; username?: string | null; unitName?: string | null; matchedBy: 'ID' | 'NAME' | 'AMBIGUOUS' | 'NONE' };
export type OidcTestResult = { ok: boolean; step: string; message: string; issuer: string | null; statedIssuer?: string | null; keys?: number | null; redirectUri: string | null; elapsedMs: number };
/** ADR-056 + ADR-092 (owner, 20 Nov 2026): the AI model of «المساعد الذكي» as it comes from the settings endpoint. */
export type AssistantView = {
  keyConfigured: boolean;
  source: 'SAVED' | 'ENV' | 'NONE';
  saved: { enabled: boolean; baseUrl: string; model: string; timeoutSeconds: number; apiKeySet: boolean; readFiles?: boolean } | null;
  env: { enabled: boolean; baseUrl: string; model: string; apiKeySet: boolean; timeoutSeconds: number };
  effective: { enabled: boolean; baseUrl: string | null; model: string | null; apiKeySet: boolean; timeoutSeconds: number };
  updatedAt?: string | null;
  updatedBy?: string | null;
  secretError?: string;
  error?: string;
};
export type AssistantForm = { enabled: boolean; baseUrl: string; model: string; apiKey?: string; timeoutSeconds: number; readFiles?: boolean };
export type AssistantTestResult = { ok: boolean; step: string; message: string; status?: number; url: string; elapsedMs: number; knownModel?: boolean;
  /** the name the server gives the model that answered; the names it has when the one typed is not there (ADR-176) */
  model?: string | null; models?: string[] };

export type HrTestResult = { ok: boolean; databaseVersion?: string; unitColumns?: number; personColumns?: number; failure?: string; message?: string; elapsedMs: number };

export type IdentityIssue = {
  id: string;
  displayName: string | null;
  reason: 'NO_KEY' | 'NO_MATCH' | 'AMBIGUOUS' | 'INACTIVE' | 'STALE_SOURCE' | 'ALREADY_LINKED' | 'SOURCE_UNAVAILABLE' | 'DIRECTORY_CONFLICT';
  attempts: number;
  lastSeenAt: string;
  claimedKey?: string;
  subject?: string;
};

/** An open task waiting for an access manager's choice (after a departure, or no holder independent of the requester). */
export type TaskRouting = {
  id: string;
  requestNumber: string;
  taskName: string;
  roleCode: string;
  organization: string | null;
  reason: string;
  createdAt: string;
};

// ---- permissions studio (ADR-018) ----------------------------------------------------------------------------------
export type PolicyRole = {
  code: string;
  name: string;
  permissions: Permission[];
  scope: Scope;
  summaryOnly: boolean;
  system: boolean;
  grantableRoles: string[];
  sortOrder: number;
};
export type AccessPolicyVersion = {
  id: string;
  version: number;
  status: 'DRAFT' | 'PUBLISHED' | 'SUPERSEDED' | 'DISCARDED';
  note: string | null;
  createdBy: Ref | null;
  createdAt: string;
  publishedBy: Ref | null;
  publishedAt: string | null;
  restoredFromVersion: number | null;
  basedOnVersion: number | null;
  fgaModelId: string | null;
  roles: PolicyRole[];
};
export type PolicyProblem = { level: 'ERROR' | 'WARNING'; role: string; message: string };
export type RoleImpact = {
  code: string;
  name: string;
  change: 'ADDED' | 'CHANGED' | 'UNCHANGED';
  added: Permission[];
  removed: Permission[];
  scopeFrom: Scope | null;
  scopeTo: Scope;
  summaryFrom: boolean | null;
  summaryTo: boolean;
  grantableAdded: string[];
  grantableRemoved: string[];
  memberships: number;
  delegations: number;
  seats: number;
  persons: number;
};
export type PolicyImpact = { draftVersion: number; publishedVersion: number; roles: RoleImpact[]; problems: PolicyProblem[]; publishable: boolean };
export type GrantTargetKind = 'ORGANIZATION' | 'SITE' | 'RESOURCE';
export type GrantTargetView = { kind: GrantTargetKind; id: string; name: string; includeDescendants: boolean; levels: number[] };
export type GrantView = {
  id: string;
  person: { id: string; displayName: string; employeeNo: string };
  role: { code: string; name: string };
  organization: Ref;
  positionTitle: string | null;
  scopeMode: 'ROLE' | 'CUSTOM';
  all: boolean;
  combine: 'AND' | 'OR';
  targets: GrantTargetView[];
  scopeText: string;
  validFrom: string;
  validTo: string | null;
  active: boolean;
  grantedBy: Ref | null;
  endedReason: string | null;
  rights?: string[] | null;
  delegated?: boolean;
  /** the roles an access manager may give (ADR-167); null or absent: all the policy allows */
  gives?: string[] | null;
};
export type GrantScopeInput = {
  mode: 'ROLE' | 'CUSTOM';
  all?: boolean;
  combine?: 'AND' | 'OR';
  targets?: { kind: GrantTargetKind; id: string; includeDescendants: boolean; levels?: number[] }[];
};
export type ExplainReason = { role: string; organization: string; scope: string; validTo: string | null; via: string | null };
export type ExplainVerdict = { allowed: boolean; reasons: ExplainReason[] };
export type ExplainAction = { action: Permission; published: ExplainVerdict; draft: ExplainVerdict | null; openfga: boolean | null; changed: boolean };
export type AccessExplain = {
  person: { id: string; displayName: string; employeeNo: string; status: string };
  target: { organization: Ref | null; site: Ref | null; resource: Ref | null; meaning: string };
  draftVersion: number | null;
  openfgaAvailable: boolean;
  actions: ExplainAction[];
};
export type AuthzStatus = {
  configured: boolean;
  reachable: boolean;
  storeId: string | null;
  modelId: string | null;
  modelHash: string | null;
  appliedSeq: number;
  latestSeq: number;
  pendingChanges: number;
  tuples: number;
  lastSuccessAt: string | null;
  lastDurationMs: number | null;
  lastError: string | null;
  lastErrorAt: string | null;
  rebuiltTuples?: number;
  rebuildMs?: number;
};


// ---- Stationing V3 re-stationing requests (ADR-033) ----------------------------------------------------------------

export type GeoPolygon = { type: 'Polygon'; coordinates: number[][][] };
export type GeoMultiPolygon = { type: 'MultiPolygon'; coordinates: number[][][][] };
/** The proposed site: one Polygon, or one MultiPolygon when a site of several parts is copied whole (owner, 4 Nov 2026). */
export type SiteGeometry = GeoPolygon | GeoMultiPolygon;
export type RestationingState =
  | 'DRAFT'
  | 'UNDER_REVIEW'
  | 'RETURNED_FOR_CHANGES'
  | 'PAUSED_HIERARCHY_CHANGED'
  | 'REJECTED'
  | 'APPROVED_NOT_ACTIVATED'
  | 'CANCELLATION_PENDING'
  | 'CANCELLED_BEFORE_ACTIVATION'
  | 'ACTIVATED_PERMANENT'
  | 'TEMPORARY_SCHEDULED'
  | 'START_HELD_PENDING_CANCELLATION'
  | 'ACTIVE_TEMPORARY'
  | 'TEMPORARY_RETURNED'
  | 'TEMPORARY_CANCELLED_BEFORE_START'
  | 'TEMPORARY_WINDOW_EXPIRED_WITHOUT_START'
  | 'EXTENSION_ACTIVATED'
  | 'LAPSED_NOT_ACTIVATED'
  | 'MIGRATION_REQUIRED';
/** A lifecycle action (ADR-034): asked by one human, decided by another holding its own right. */
export type RestationingAction = {
  id: string;
  kind: 'PRE_ACTIVATION_CANCELLATION' | 'BEFORE_START_CANCELLATION' | 'EARLY_RETURN';
  state: 'REQUESTED' | 'APPROVED' | 'REJECTED' | 'NO_LONGER_ACTIONABLE' | 'SUPERSEDED';
  reason: string;
  requestedAt: string;
  requestedBy: string;
  decidedAt: string | null;
  decidedBy: string | null;
  decisionReason: string | null;
  heldAt: string | null;
  closedAt: string | null;
  closeReason: string | null;
};
export type RestationingContent = {
  kind: 'PERMANENT' | 'TEMPORARY';
  start?: string | null;
  end?: string | null;
  scope: string[];
  occupants?: Record<string, 'EXCLUDED' | 'INCLUDED' | 'SEPARATE'>;
  site: { geometry: SiteGeometry; copiedFrom?: string | null; shape?: 'COPY' | 'EDITED' | 'DRAWN' | null } | null;
  primary: GeoPolygon | null;
  alternative: GeoPolygon | null;
  exceptions?: Record<string, string>;
  reason: string;
  /** The registered site of an initial stationing. */
  existingSite?: string | null;
  /** The register fields of a site asked to be registered. */
  siteInfo?: { name: string; code: string; parentId?: string | null; kind: string; notes?: string | null } | null;
};
export type RestationingStage = {
  key: string;
  /** EXCEPTION: a distance-exception stage of a request sent before ADR-078 (history only; none is created now). */
  kind: 'HIERARCHY' | 'CROSS_BRANCH' | 'EXCEPTION' | 'UNIT_OPERATIONS' | 'FINAL';
  label: string;
  unit: Ref | null;
  /** The unit's level in the HR hierarchy (owner, 29 Nov 2026). */
  unitLevel?: number | null;
  satisfies: string[];
  final: boolean;
  /** SKIPPED: a hierarchy level with no approver, own or inherited, passed and recorded (ADR-062) — never an approval. */
  mark: 'APPROVED' | 'CARRIED' | 'SKIPPED' | null;
  /** Decided by the requester, in a unit where that is allowed (ADR-171). */
  ownRequest?: boolean;
  skipReason?: string;
  current: boolean;
  decidedBy: (Ref & PersonFacts) | null;
  decidedAt: string | null;
  /** The place that decides it (owner, 29 Nov 2026): its unit, where it was decided, or the units whose holders decide it now. */
  places?: { id: string | null; name: string; level: number | null }[];
  /** Directed to another unit by the system administrator (ADR-143): `places` names that unit. */
  directed?: { unit: string; reason: string | null; at: string | null };
};
/** A unit the actor may request a re-stationing for (`GET /restationing-requests/units`), depth-ordered. */
export type RestationingUnit = { id: string; code: string; name: string; parentId: string | null; depth: number };
export type RestationingListItem = {
  purpose?: string;
  id: string;
  number: string;
  state: RestationingState;
  kind: 'PERMANENT' | 'TEMPORARY' | 'EXTENSION';
  requestingUnit: Ref;
  requester: Ref & PersonFacts;
  units: number;
  updatedAt: string;
  currentStage?: string;
  currentStageUnit?: string | null;
  /** UNIT_OPERATIONS, FINAL, HIERARCHY…, or REQUESTER when it is back with its requester for changes. */
  currentStageKind?: string;
  /** This person's turn: to decide it, or to correct it when it was returned to them. */
  myTurn?: boolean;
  /** Sent to this person «للعلم». */
  fyi?: boolean;
  /** Since when it stands where it stands, and the places that decide its current stage (ADR-139). */
  since?: string;
  createdAt?: string;
  waitingAt?: string[];
  /** The table's columns (ADR-172): the main unit, where the units stood, and the site asked for when it has a name. */
  mainUnit?: string;
  from?: string[];
  to?: string | null;
  /** This person may cancel it now, at once. */
  cancellable?: boolean;
  stageNo?: number;
  stageCount?: number;
  /** A cancellation or an early return waits for this person's decision. */
  pendingAction?: boolean;
  rejected?: { by: string | null; stage: string | null; reason: string | null; at: string };
  /** The areas the final approval refused while the rest was activated. */
  partsRefused?: PartRefused[];
  /** Rejected, and this person may ask for it again without building it anew. */
  resend?: boolean;
  mine: boolean;
  /** A deployment area beyond the policy's range (within its exception margin): flagged on every stage, the final approver decides it (ADR-078). */
  exceedsPolicy?: boolean;
};
/** One page of «متابعة الطلبات» as the server found, counted and ordered it (ADR-173). */
export type RequestBoardRow = { source: 'stationing'; request: RestationingListItem } | { source: 'facility'; request: RequestListItem; toDecide: boolean };
export type RequestBoardCounts = Record<'all' | 'needs' | 'running' | 'approved' | 'rejected' | 'cancelled' | 'drafts', number>;
export type RequestBoardPage = { items: RequestBoardRow[]; page: number; size: number; total: number; counts: RequestBoardCounts };
export type RequestBoardChoices = { types: string[]; states: { source: 's' | 'f'; state: string }[]; units: { id: string; count: number }[] };
/** One deployment leg beyond the policy's range as last submitted (ADR-078): the final approver decides it with the request. */
export type RestationingExcess = { leg: string; label: string; distanceM: number; allowedMaxM: number; excessM: number; reason: string | null };
export type RestationingRevision = {
  n: number;
  submittedAt: string;
  submittedBy: string;
  changed: string[];
  reason: string | null;
  invalidated: { stage: string; label: string }[];
  carried: string[];
  routeNo: number;
  policyVersion: number;
};
export type PartRefused = { part: 'SITE' | 'PRIMARY' | 'ALTERNATIVE'; label: string; by: string | null; stage: string | null; reason: string | null; at: string };
export type PartState = 'APPROVED' | 'REOPENED' | 'CHANGES_REQUESTED' | 'EDITED' | 'PENDING' | 'REJECTED';
export type RequestPart = {
  part: 'SITE' | 'PRIMARY' | 'ALTERNATIVE';
  label: string;
  current: PartState;
  last?: { state: PartState; stageLabel: string; byName: string; at: string; note: string | null };
};
export type RestationingRequest = {
  id: string;
  /** Counts its saves: an editor holding an older one does not write over it (ADR-141). */
  version?: number;
  number: string;
  state: RestationingState;
  /** INITIAL_STATIONING: a request made before ADR-078, read only (initial stationing is set up in «تهيئة المواقع» now). */
  purpose?: 'RESTATIONING' | 'INITIAL_STATIONING' | 'DEPLOYMENT_AREAS' | 'SITE_REGISTRATION';
  /** The registered site an initial stationing asks for. */
  targetSite?: { id: string; name: string; geometry: { type: string; coordinates: unknown } | null } | null;
  fyi?: { required: boolean; doneAt: string | null; doneBy: string | null; note: string | null; units: string[]; active?: { id: string; name: string }[] };
  /** This person reads this one request because their unit was chosen for information, and holds nothing else on it. */
  readOnlyFyi?: boolean;
  /** Legs beyond the policy's range in the last submitted revision (empty when none): «يتجاوز المسموح», decided by the final approver (ADR-078). */
  exceedsPolicy?: RestationingExcess[];
  requestingUnit: Ref;
  requester: Ref & PersonFacts;
  content: RestationingContent;
  units: Ref[];
  currentSites: { unit: string; site: Ref; geometry: { type: string; coordinates: unknown } | null }[];
  policyVersion: number | null;
  routeNo: number;
  route: RestationingStage[];
  previousRoutes: { routeNo: number; stages: RestationingStage[] }[];
  /** ADR-117: the deployment areas an approver corrected himself during review. */
  approverEdits?: { part: 'primary' | 'alternative'; stage: string | null; by: string; role: string | null; unit: string | null; areaBeforeM2: number | null; areaAfterM2: number | null; note: string | null; stagesReopened?: string[]; at: string }[];
  /** «سجل الإجراءات»: every action on the request in order, from the audit log (owner, 29 Nov 2026). */
  actionLog?: { at: string; actor: string | null; role: string | null; unit: string | null; stage?: string | null; action: string; reason: string | null }[];
  revisions: RestationingRevision[];
  returned: { byName: string; stageLabel: string; reason: string; at: string; parts?: string[] } | null;
  /** «الاعتماد الجزئي» (ADR-090): each part, what the current stage decided on it, and the latest decision of any stage. */
  parts?: RequestPart[];
  partsRefused?: PartRefused[];
  rejected?: { by: string | null; stage: string | null; reason: string | null; at: string } | null;
  /** The request made again from this rejected one; and, on that one, the rejected request it came from (ADR-139). */
  resentAs?: { id: string; number: string } | null;
  copiedFrom?: { id: string; number: string } | null;
  paused: { at: string; reason: string; from: string } | null;
  finalApprover: Ref | null;
  activation?: { by: Ref; at: string; site: Ref };
  requestKind?: 'PERMANENT' | 'TEMPORARY' | 'EXTENSION';
  parent?: { id: string; number: string } | null;
  effectiveEnd?: string;
  extensions?: { id: string; number: string; state: RestationingState; end: string; lapseReason: string | null }[];
  actions?: RestationingAction[];
  can: {
    edit: boolean;
    submit: boolean;
    decide: boolean;
    decideAs?: string | null;
    /** The approver may correct an area himself: stages inside the unit only (owner, 29 Nov 2026). */
    editAreas?: boolean;
    /** «تعديل وإعادة الإرسال» of a rejected request (ADR-139) */
    resend?: boolean;
    /** «حذف المسودة»: a draft never sent, by whoever may edit it (ADR-125) */
    deleteDraft?: boolean;
    /** «حذف الطلب» for good in any state: the system administrator (ADR-126) */
    purge?: boolean;
    fyi?: boolean;
    activate: boolean;
    askCancellation?: boolean;
    askStartCancellation?: boolean;
    askEarlyReturn?: boolean;
    askExtension?: boolean;
    decideAction?: string | null;
  };
};
export type RestationingLeg = {
  leg: 'primary' | 'alternative';
  label: string;
  /** ADR-116: an area above its maximum that the policy lets through, for the final approver; else null */
  areaWarning?: string | null;
  /** the area's own size and its policy limits (owner, 29 Nov 2026) */
  areaM2?: number | null;
  minAreaM2?: number | null;
  maxAreaM2?: number | null;
  status: 'NOT_PLACED' | 'OK' | 'NEEDS_EXCEPTION' | 'OUT_OF_RANGE' | 'TERRAIN_TIE_UNRESOLVED';
  distanceM: number | null;
  baseMinM: number;
  baseMaxM: number;
  effectiveMinM: number;
  effectiveMaxM: number;
  exceptionMaxM: number | null;
  method: string;
  conflicts: string[];
  terrain?: {
    controllingClass: string;
    controllingLabel: string;
    shares: { code: string; label: string; cells: number; areaM2: number; percent: number }[];
    tie: boolean;
    tied: string[];
    resolved: boolean;
    priority: string[];
    allowanceM: number;
    dataset: string;
    surfaceModel: string;
  };
};
/**
 * The server's terrain analysis of a polygon (`POST /stationing/terrain/assess`): the slope classes' shares inside it,
 * the governing class and its allowance, and both deployment legs' ranges under the policy version. Mean and largest
 * slope are descriptive only.
 */
export type TerrainRange = { baseMinM: number; baseMaxM: number; effectiveMinM: number; effectiveMaxM: number; terrainApplies: boolean };
export type TerrainAssessment = {
  datasetCode: string;
  datasetVersion: string;
  surfaceModel: string;
  method: string;
  policyVersion: number | null;
  shares: { code: string; label: string; cells: number; areaM2: number; percent: number }[];
  coveredCells: number;
  estimatedCells: number;
  controllingClass: string;
  controllingLabel: string;
  tie: boolean;
  tied: string[];
  resolved: boolean;
  allowanceM: number;
  primary: TerrainRange;
  alternative: TerrainRange;
  meanSlopePct?: number;
  maxSlopePct?: number;
};
export type RestationingChecks = {
  ok: boolean;
  problems: string[];
  policyVersion: number | null;
  siteAreaM2?: number | null;
  maxFootprintAreaM2?: number;
  siteConflicts?: string[];
  legs?: RestationingLeg[];
  otherBranch?: { unit: string; name: string; siteName: string; decisionRequired: boolean; decision: string | null }[];
  route?: { key: string; kind: string; label: string; unit: Ref | null; satisfies: string[]; final: boolean }[];
  /** A leg beyond the range within the exception margin: the request is flagged and the final approver decides it (ADR-078). */
  needsDistanceException?: boolean;
  /** The proposed site's area beyond the policy's maximum: flagged, the final approver decides or returns it (ADR-087). */
  areaOverMax?: boolean;
  /** Other units' ground near each part, edge to edge (ADR-149); {@code unit} only for who may see that unit. */
  near?: { part: string; label: string; name: string; distanceM: number; level: 'OK' | 'WARN' | 'BLOCK'; unit?: string | null }[];
};

/** One authoritative stationing of a unit at a site (`GET /stationing/current`); a site link is a different record. */
export type StationingRecord = {
  id: string;
  orgId: string;
  orgCode: string;
  orgName: string;
  siteId: string;
  siteCode: string;
  siteName: string;
  kind: 'PERMANENT' | 'TEMPORARY';
  validFrom: string;
  validTo: string | null;
  plannedEnd: string | null;
  origin: string;
  requestId: string | null;
  reference: string | null;
  /** Not sent today: when the server adds the site's boundary or marker, the map draws a site it otherwise cannot. */
  siteGeometry?: GeoJsonGeometry | null;
  siteLocation?: { lat: number; lng: number } | null;
};
/** A unit's association with a site (`GET /site-links`): never an occupancy or a stationing. */
export type SiteLinkRecord = { id: string; siteId: string; siteName: string; orgId: string; orgName: string; validFrom: string; validTo: string | null; source: string; reason: string | null };

// ---- Stationing V3 policy studio (ADR-031, ADR-033) ------------------------------------------------------------------

export type StationingFact = 'SCOPE' | 'CLASSIFICATION' | 'DURATION' | 'SITE' | 'DEPLOYMENT' | 'AVAILABILITY';
export type SlopeClassValue = { code: string; label: string; fromPct: number; toPct: number | null };
export type RoutingLevelValue = { level: number; approves: boolean; label: string; finalStage: boolean; dependsOn: StationingFact[] };
/** What ground that is not flat adds to a maximum: an amount (metres, or m² for the footprint) or a percentage of it. */
export type TerrainExtra = { kind: 'ABSOLUTE' | 'PERCENT'; value: number };
export type Separation = { blockM?: number | null; warnM?: number | null };
export type StationingPolicyValues = {
  maxFootprintAreaM2: number;
  deploymentRequirement: 'REQUIRED' | 'OPTIONAL' | null;
  /** Each leg's distance range, terrain, and (ADR-088) the area's own limits — null or absent: none. */
  primary: { minM: number; maxM: number; terrainApplies: boolean; terrainExtra?: TerrainExtra | null; minAreaM2?: number | null; maxAreaM2?: number | null };
  alternative: { minM: number; maxM: number; terrainApplies: boolean; terrainExtra?: TerrainExtra | null; minAreaM2?: number | null; maxAreaM2?: number | null };
  /** The footprint's maximum on ground that is not flat. Null or absent: none. */
  footprintTerrainExtra?: TerrainExtra | null;
  terrainSlopeClassification: { datasetCode: string; datasetVersion: string; classes: SlopeClassValue[] };
  terrainAllowancesM: Record<string, number>;
  terrainClassPriority: string[];
  terrainAppliesTo: 'MAX_ONLY';
  exception: { allowed: boolean; maxExtraM: number };
  crossBranch: { allowed: boolean; authorities: ('OTHER_UNIT' | 'OTHER_UNIT_PARENT' | 'SITE_RESPONSIBLE')[]; independent: boolean };
  /** `toMain` (ADR-163): every unit up to the last one below the main unit approves; the levels are not read. */
  routing: { startAt: 'SELF' | 'PARENT'; levels: RoutingLevelValue[]; toMain?: boolean | null };
  /**
   * The initial footprint of a deployment area placed by a single map click (owner decision, 5 Nov 2026). Null or
   * absent: not configured (every version published before it). CIRCLE is drawn as a regular 16-vertex polygon of that area.
   */
  deploymentAreaDefault?: { shape: 'SQUARE' | 'CIRCLE'; areaM2: number } | null;
  /** The slope colours inside a shape on the map, display only (ADR-039). Null or absent: the initial limits. */
  slopeDisplay?: { greenBelowPct: number; redFromPct: number } | null;
  /** The stages after the hierarchy (ADR-045): who holds them is a grant, never a value here. Null or absent: none. */
  approvalStages?: { unitOperations: boolean; finalByPermission: boolean; fyiBeforeActivation: boolean } | null;
  /** ADR-116: a deployment area larger than its maximum — WARN (sent with a warning, the final approver decides), LIMIT (the same up to tolerancePct above, refused beyond); null: refused above the maximum. */
  areaOverMax?: { mode: 'WARN' | 'LIMIT'; tolerancePct?: number | null } | null;
  /** ADR-149 «مسافة الأمان», edge to edge: nearer than blockM is not sent; from there to warnM the final approver decides. */
  separation?: Separation | null;
};
export type StationingPolicyVersion = {
  id: string;
  version: number;
  previousVersion: number | null;
  values: StationingPolicyValues;
  effectiveFrom: string;
  reason: string;
  reference: string | null;
  createdByName: string | null;
  createdAt: string;
};
export type StationingPolicyOverview = { inForce: StationingPolicyVersion | null; scheduled: StationingPolicyVersion[]; initialSlopeClasses: SlopeClassValue[] };
export type PolicyChange = { key: string; previous: unknown; current: unknown };
export type HierarchyLevel = { level: number; units: number; examples: string[] };
export type TerrainDatasetView = { id: string; code: string; version: string; surfaceModel: string; encoding: string; loadedAt: string };

// «مركز ترحيل قاعدة البيانات» (ADR-094 «Migration Center»): an older TMRKZ database brought into the current one
export type DbMigrationState = 'PREVIEWED' | 'VALIDATED' | 'MIGRATED' | 'FAILED';
export type DbMigrationSourceType = 'CONNECTION' | 'DUMP';
export type DbMigrationConnectInput = {
  type: DbMigrationSourceType;
  host?: string;
  port?: number;
  database?: string;
  username?: string;
  /** write-only: never returned */
  password?: string;
  schema?: string;
  /** a dump file's name in the inbox folder */
  file?: string;
};
export type DbMigrationSource = { type: DbMigrationSourceType; host: string; port: number; database: string; username: string; schema: string; file: string | null };
export type DbMigrationConflictColumn = { column: string; current: string | null; source: string | null };
export type DbMigrationConflict = { key: string; columns: DbMigrationConflictColumn[] };
export type DbMigrationCategoryCode =
  | 'ORGANISATIONS' | 'SITES' | 'PEOPLE' | 'GRANTS' | 'STATIONING' | 'DEPLOYMENT_AREAS' | 'REQUESTS' | 'APPROVALS' | 'ATTACHMENTS' | 'SUPPORT' | 'OTHER' | 'UNSUPPORTED';
export type DbMigrationCategory = { code: DbMigrationCategoryCode; label: string; tables: number; newRows: number; identical: number; conflicts: number; changed: number; unsupported: number };
export type DbMigrationTable = {
  table: string;
  category: DbMigrationCategoryCode;
  primaryKey: string;
  sourceRows: number;
  currentRows: number;
  newRows: number;
  conflicts: number;
  identical: number;
  conflictSamples: string[];
  conflictDetails: DbMigrationConflict[];
  conflictDetailsTruncated: boolean;
  sharedColumns: string[];
  secretColumns: string[];
  sourceOnlyColumns: string[];
  currentOnlyColumns: string[];
  dependsOn: string[];
};
export type DbMigrationFingerprint = Record<string, { rows: number; maxKey: string | null; stampColumn: string | null; maxStamp: string | null }>;
export type DbMigrationPreview = {
  sourceType: DbMigrationSourceType;
  sourceVersion: number;
  currentVersion: number;
  currentSchema: string;
  categories: DbMigrationCategory[];
  tables: DbMigrationTable[];
  excluded: { table: string; category: DbMigrationCategoryCode; reason: string }[];
  sourceOnlyTables: string[];
  fingerprint: DbMigrationFingerprint;
  dump?: DbMigrationDumpInfo;
};
export type DbMigrationDecision = 'KEEP' | 'TAKE_SOURCE';
export type DbMigrationTableDecision = { confirmed?: boolean; records?: Record<string, DbMigrationDecision> };
export type DbMigrationDecisions = Record<string, DbMigrationTableDecision>;
export type DbMigrationSelectionInput = { tables: string[]; decisions: DbMigrationDecisions };
export type DbMigrationPlanStep = { table: string; category: DbMigrationCategoryCode; newRows: number; conflicts: number; takeSource: number; dependsOn: string[] };
export type DbMigrationWarning = { table: string; references: string; newRows: number; message: string };
export type DbMigrationSelection = {
  tables: string[];
  categories: DbMigrationCategoryCode[];
  decisions: Record<string, { confirmed: boolean; records: Record<string, DbMigrationDecision>; takeSource: number; keep: number }>;
  takeSource: number;
  plan: DbMigrationPlanStep[];
  warnings: DbMigrationWarning[];
};
export type DbMigrationBackup = {
  found: boolean;
  dir: string | null;
  createdAt: string | null;
  schemaVersion: number | null;
  verified: boolean;
  verifiedAt: string | null;
  current: boolean;
  maxAgeHours: number;
  problem: string | null;
  confirmedByAdministrator?: boolean;
};
export type DbMigrationReportTable = { table: string; category: DbMigrationCategoryCode; sourceRows: number; inserted: number; updated: number; skipped: number; conflicts: number; identical: number; conflictSamples: string[] };
export type DbMigrationReport = {
  ok: boolean;
  error?: string | null;
  fingerprintChanged?: boolean;
  startedAt?: string;
  finishedAt?: string;
  backup?: DbMigrationBackup;
  tables?: DbMigrationReportTable[];
};
export type DbMigration = {
  id: string;
  state: DbMigrationState;
  source: DbMigrationSource;
  sourceType: DbMigrationSourceType;
  sourceVersion: number | null;
  currentVersion: number | null;
  createdAt: string;
  createdBy: string | null;
  finishedAt: string | null;
  preview: DbMigrationPreview | null;
  selection: DbMigrationSelection | null;
  report: DbMigrationReport | null;
  backup: DbMigrationBackup;
};
export type DbMigrationListItem = {
  id: string;
  state: DbMigrationState;
  sourceType: DbMigrationSourceType;
  host: string;
  database: string;
  schema: string;
  file: string | null;
  sourceVersion: number | null;
  currentVersion: number | null;
  createdAt: string;
  createdBy: string | null;
  finishedAt: string | null;
};
export type DbMigrationDumpInfo = { file: string; size: number; sha256: string; pgdmp: boolean };
export type DbMigrationInbox = { folder: string; maxUploadBytes: number; files: DbMigrationDumpInfo[] };

/** «إدارة الطلبات» (20 Nov and 28 Dec 2026; ADR-143): the shapes read by the system-administrator page and the home widget. */
export type RequestHealthSummary = {
  scannedAt: string | null;
  open: number;
  healthy: number;
  waitingRequester: number;
  warning: number;
  stuck: number;
  outboxPending: number;
  outboxFailed: number;
  peopleWithoutLocalUnit: number;
};
export type RequestFamily = 'STATIONING' | 'FACILITY' | 'ACCESS';
export type RequestHealthRow = {
  id: string;
  number: string;
  family: RequestFamily;
  title: string;
  state: string;
  kind: string;
  /** The unit(s) the open step waits at; null when it waits for its requester or for nobody. */
  waitingAt: string | null;
  directed: boolean;
  requestingUnit: string;
  updatedAt: string;
  health: 'HEALTHY' | 'WAITING_REQUESTER' | 'WARNING' | 'STUCK';
  reasonCode: string | null;
  reasonText: string | null;
};
/** An open step: the unit it waits at (never a person), who can decide it there now, and why nobody can. */
export type RequestStep = {
  id: string;
  name: string;
  capacity: string;
  unit: { id: string; name: string } | null;
  directed: boolean;
  home: { id: string; name: string } | null;
  since: string | null;
  people: string[];
  problem: string | null;
  problemText: string | null;
};
export type StepDirection = { unit: { id: string; name: string }; capacity: string; people: string[]; ok: boolean; message: string | null };
export type RequestHealthDiagnosis = {
  id: string;
  number: string;
  family: RequestFamily;
  title: string;
  state: string;
  kind: string;
  steps: RequestStep[];
  directable: boolean;
  requestingUnit: string | null;
  createdAt: string;
  updatedAt: string;
  lastDecidedAt: string | null;
  sinceLastHours: number;
  routeNo: number;
  stages: { position: number; stageKey: string; label: string; permission: string | null; final: boolean; decided: boolean; mark: string | null; decidedAt: string | null }[];
  health: 'HEALTHY' | 'WAITING_REQUESTER' | 'WARNING' | 'STUCK';
  reason: { code: string; message: string };
  repairs: { code: string; label: string; endpoint: string; why: string }[];
  outboxFailed: { eventId: string; eventType: string; state: string; attempts: number; lastError: string | null; availableAt: string | null; createdAt: string | null }[];
  outboxPending: { eventId: string; eventType: string; state: string; attempts: number; lastError: string | null; availableAt: string | null; createdAt: string | null }[];
};

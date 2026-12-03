/** Shapes returned by the orchestrator API; see orchestrator-api/specs/orchestrator-api.yaml. */

export type Scenario = 'greenfield' | 'brownfield' | 'ambiguous';

export type RunState = 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'STOPPED' | 'ERROR';

export type NodeStateName =
  | 'PENDING'
  | 'READY'
  | 'RUNNING'
  | 'AWAITING_APPROVAL'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'RETRYING'
  | 'ROLLED_BACK'
  | 'STALE'
  | 'SKIPPED'
  | 'CANCELLED';

export interface RunSummary {
  id: string;
  scenario: Scenario;
  state: RunState;
  reason: string;
  startedAt: string;
  finishedAt: string | null;
  waitingOnPerson: boolean;
}

export interface NodeView {
  id: string;
  description: string;
  dependsOn: string[];
  highImpact: boolean;
  state: NodeStateName;
}

export interface ProposedArtifact {
  name: string;
  content: string;
}

export interface Approval {
  nodeId: string;
  requestedBy: string;
  requestedAt: string;
  planSummary: string;
  proposed: ProposedArtifact[];
}

export interface Question {
  id: string;
  text: string;
  context: string;
  options: string[];
}

export interface QuestionSet {
  nodeId: string;
  askedBy: string;
  requestedAt: string;
  questions: Question[];
}

export interface LatencyStats {
  count: number;
  mean: string;
  p95: string;
  max: string;
}

export interface Metrics {
  runsStarted: number;
  runsSucceeded: number;
  runsFailed: number;
  runsStopped: number;
  successRate: number;
  nodeExecutions: number;
  retries: number;
  retryRate: number;
  rollbacks: number;
  rollbackRate: number;
  fallbacksUsed: number;
  approvalsGranted: number;
  approvalsRejected: number;
  approvalsEscalated: number;
  safeStops: number;
  mttr: string | null;
  recoveries: number;
  endToEndLatency: LatencyStats;
  activeLatency: LatencyStats;
  approvalWait: string;
}

export interface RunDetail extends RunSummary {
  nodes: NodeView[];
  approvals: Approval[];
  questions: QuestionSet[];
  auditEntries: number;
  auditChainValid: boolean | null;
  metrics: Metrics | null;
}

export interface AuditEntry {
  seq: number;
  timestamp: string;
  type: string;
  nodeId: string | null;
  actor: string;
  data: Record<string, string>;
  hash: string;
}

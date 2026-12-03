import { ComponentFixture } from '@angular/core/testing';
import { Approval, Metrics, NodeView, QuestionSet, RunDetail } from './models';

export function node(id: string, dependsOn: string[] = [], state: NodeView['state'] = 'PENDING', highImpact = false): NodeView {
  return { id, description: `Does ${id}`, dependsOn, highImpact, state };
}

export const metrics: Metrics = {
  runsStarted: 2,
  runsSucceeded: 1,
  runsFailed: 0,
  runsStopped: 1,
  successRate: 0.5,
  nodeExecutions: 20,
  retries: 1,
  retryRate: 0.05,
  rollbacks: 0,
  rollbackRate: 0,
  fallbacksUsed: 0,
  approvalsGranted: 4,
  approvalsRejected: 1,
  approvalsEscalated: 2,
  safeStops: 1,
  mttr: 'PT12.5S',
  recoveries: 1,
  endToEndLatency: { count: 2, mean: 'PT1M5S', p95: 'PT1M30S', max: 'PT1M30S' },
  activeLatency: { count: 2, mean: 'PT50S', p95: 'PT1M', max: 'PT1M' },
  approvalWait: 'PT15S',
};

export const approval: Approval = {
  nodeId: 'design',
  requestedBy: 'architect',
  requestedAt: '2026-10-25T10:00:00Z',
  planSummary: '',
  proposed: [{ name: 'change-design', content: 'Add a step-up challenge for risky sign-ins.' }],
};

export const questions: QuestionSet = {
  nodeId: 'clarify',
  askedBy: 'clarifier',
  requestedAt: '2026-10-25T10:00:00Z',
  questions: [
    { id: 'threat', text: 'Which threat matters most?', context: 'It sets the scope.', options: [] },
    { id: 'friction', text: 'How much friction is acceptable?', context: '', options: ['always', 'risky only'] },
  ],
};

export function runDetail(overrides: Partial<RunDetail> = {}): RunDetail {
  return {
    id: 'brownfield-20261025-100000-ab12',
    scenario: 'brownfield',
    state: 'RUNNING',
    reason: '',
    startedAt: '2026-10-25T10:00:00Z',
    finishedAt: null,
    waitingOnPerson: false,
    nodes: [node('intake', [], 'SUCCEEDED'), node('design', ['intake'], 'AWAITING_APPROVAL', true), node('build', ['design'])],
    approvals: [],
    questions: [],
    auditEntries: 3,
    auditChainValid: null,
    metrics: null,
    ...overrides,
  };
}

/** Re-renders and checks the condition until it holds; the pages refresh from timers, so tests wait on what they can see. */
export async function waitFor<T>(fixture: ComponentFixture<unknown>, probe: () => T | null | undefined | false, what: string): Promise<T> {
  const deadline = Date.now() + 4000;
  while (Date.now() < deadline) {
    fixture.detectChanges();
    const found = probe();
    if (found) {
      return found;
    }
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
  throw new Error(`Timed out waiting for ${what}`);
}

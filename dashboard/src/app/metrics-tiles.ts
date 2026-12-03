import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { formatDuration, formatPercent } from './format';
import { Metrics } from './models';

/** The reliability figures the orchestrator derives from its audit log. */
@Component({
  selector: 'app-metrics-tiles',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <dl class="tiles">
      @for (tile of tiles(); track tile.label) {
        <div class="tile">
          <dt>{{ tile.label }}</dt>
          <dd>{{ tile.value }}</dd>
        </div>
      }
    </dl>
  `,
})
export class MetricsTiles {
  readonly metrics = input.required<Metrics>();

  protected readonly tiles = computed(() => {
    const m = this.metrics();
    return [
      { label: 'Success rate', value: m.runsStarted === 0 ? '–' : formatPercent(m.successRate) },
      { label: 'Runs (ok / failed / stopped)', value: `${m.runsSucceeded} / ${m.runsFailed} / ${m.runsStopped}` },
      { label: 'Retries', value: String(m.retries) },
      { label: 'Rollbacks', value: String(m.rollbacks) },
      { label: 'Mean time to recover', value: formatDuration(m.mttr) },
      { label: 'End-to-end latency (mean)', value: formatDuration(m.endToEndLatency.mean) },
      { label: 'Approval waits, added up', value: formatDuration(m.approvalWait) },
      { label: 'Approvals (yes / no)', value: `${m.approvalsGranted} / ${m.approvalsRejected}` },
    ];
  });
}

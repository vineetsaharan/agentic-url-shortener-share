import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { DatePipe } from '@angular/common';
import { AuditEntry } from './models';

/** The audit trail as it grows: who did what, in order. Can be narrowed to one step. */
@Component({
  selector: 'app-timeline',
  imports: [DatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (shown().length === 0) {
      <p class="muted">No entries yet.</p>
    } @else {
      <ol class="timeline" aria-label="Audit trail, newest first">
        @for (entry of shown(); track entry.seq) {
          <li>
            <span class="time">{{ entry.timestamp | date: 'HH:mm:ss' }}</span>
            <span class="type">{{ entry.type }}</span>
            @if (entry.nodeId) {
              <span class="node-tag">{{ entry.nodeId }}</span>
            }
            <span class="actor">by {{ entry.actor }}</span>
            @if (summary(entry); as text) {
              <span class="muted">{{ text }}</span>
            }
          </li>
        }
      </ol>
    }
  `,
})
export class Timeline {
  readonly entries = input.required<AuditEntry[]>();
  readonly node = input<string | null>(null);

  protected readonly shown = computed(() => {
    const filter = this.node();
    const list = filter ? this.entries().filter((e) => e.nodeId === filter) : this.entries();
    return [...list].reverse();
  });

  protected summary(entry: AuditEntry): string {
    const values = Object.entries(entry.data)
      .filter(([key]) => key !== 'outputs')
      .map(([key, value]) => `${key}: ${value.length > 120 ? value.slice(0, 117) + '…' : value}`);
    return values.join(' · ');
  }
}
